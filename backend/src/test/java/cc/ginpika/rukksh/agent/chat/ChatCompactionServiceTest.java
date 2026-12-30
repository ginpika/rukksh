package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.TestSqliteDb;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.ChatHistoryProvider;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 验证单聊结构化压缩：推进 Epoch、保持 Prefix-Stable 顺序、按 Scene 隔离、回退时自动失效。 */
class ChatCompactionServiceTest {

    private static final String SESSION = "compact-chat";
    private final ObjectMapper om = new ObjectMapper();
    private final org.springframework.jdbc.datasource.SingleConnectionDataSource ds = TestSqliteDb.dataSource();
    private final JdbcTemplate jdbc = new JdbcTemplate(ds);
    private HubSessionStore sessions;
    private ChatMessageStore messages;
    private TurnStore turns;
    private ChatScenes scenes;
    private ChatCompactionService compaction;
    private ChatContextService contextService;
    private OpenAiChatClient llm;
    private ContextProps props;

    @BeforeEach
    void setup() {
        sessions = new HubSessionStore(jdbc);
        sessions.insert(SESSION, "压缩测试");
        sessions.setMemoryOff(SESSION, true);
        messages = new ChatMessageStore(jdbc);
        turns = new TurnStore(jdbc);
        scenes = new ChatScenes(jdbc, new ChatLiveStore(), mock(SessionEventBus.class));
        llm = mock(OpenAiChatClient.class);
        var settings = mock(SettingsService.class);
        var target = new ModelTarget("http://fixture", "key", "model");
        when(settings.resolveChat(any())).thenReturn(new SettingsService.ResolvedModel("m", target, 32_768, 4096));
        when(settings.resolveChatModel(any())).thenReturn(target);
        when(settings.chatContextWindow(any())).thenReturn(32_768);
        props = new ContextProps();
        props.setDeferredTools(false);
        props.setReserveOutputTokens(512);
        var compactor = new ContextCompactor(llm);
        compaction = new ChatCompactionService(jdbc, om, sessions, messages, turns, scenes, compactor, settings, props);

        var prompts = mock(AgentPromptService.class);
        when(prompts.builtinSystem(any())).thenReturn("固定系统指令");
        var history = new ChatHistoryProvider(messages, turns, new ChatLiveStore(), om, props);
        var sources = new ChatContextSources(jdbc, om);
        compaction.setSources(sources);
        contextService = new ChatContextService(sessions, messages, om, settings, prompts,
                new ToolRegistry(List.of(), om), mock(ProjectStore.class),
                new ContextBuilder(om, List.of(history)), props, history, sources, turns, scenes);
        contextService.setCompaction(compaction);
    }

    @AfterEach
    void close() {
        compaction.shutdown();
        ds.destroy();
    }

    @Test
    void compactSkipsOldTurnsPlacesHandoffBeforeRecentHistoryAndInvalidatesOnRewind() {
        for (int i = 1; i <= 5; i++) {
            long u = messages.insert(SESSION, "user", "第" + i + "轮问题：关键决定D" + i, null, null, null, null, null);
            long a = messages.insert(SESSION, "assistant", "第" + i + "轮回答：结论A" + i, null, null, null, null, null);
            long t = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, u, null, null);
            turns.complete(t, a);
        }
        when(llm.chat(any(), anyList(), anyString())).thenReturn(
                new OpenAiChatClient.Completion(
                        "## 当前目标与约束\n推进压缩验证\n## 已确认事实与决定\n- D1/D2/D3 已完成",
                        null, null));

        var cp = compaction.compact(SESSION, 2);
        assertNotNull(cp);
        assertEquals(6, cp.compactedCount());
        assertTrue(cp.summary().contains("D1/D2/D3"));

        // 装配第 6 轮：第 1~3 轮被跳过，压缩交接摘要在最近历史之前，且原始转录完好无损
        long u6 = messages.insert(SESSION, "user", "第6轮继续", null, null, null, null, null);
        long t6 = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, u6, null, null);
        var row = sessions.findById(SESSION).orElseThrow();
        ContextPlan plan = contextService.plannedRequestBody(row,
                new ModelTarget("http://fixture", "key", "model"), null, 32_768, u6, t6);
        var fitted = plan.fit(plan.body());
        ArrayNode msgs = (ArrayNode) fitted.body().path("messages");

        assertEquals("system", msgs.get(0).path("role").asText());
        assertTrue(msgs.get(0).path("content").asText().startsWith("固定系统指令"));
        // 压缩摘要紧跟静态 system（在未压缩历史第4、5轮之前），确保同 Epoch 内前缀恒定
        assertTrue(msgs.get(1).path("content").asText().contains("D1/D2/D3"));
        String all = msgs.toString();
        assertFalse(all.contains("第1轮问题"));
        assertFalse(all.contains("第3轮回答"));
        assertTrue(all.contains("第4轮问题"));
        assertTrue(all.contains("第5轮回答"));
        assertTrue(all.contains("第6轮继续"));
        assertEquals(11, messages.listBySession(SESSION).size());

        // 回退使压缩快照失效
        sessions.invalidateContextStage(SESSION);
        assertNull(compaction.load(SESSION, null));
    }

    @Test
    void sceneCompactionIsIsolatedFromOrdinaryChat() {
        var scene = scenes.start(SESSION, "调试", "你是调试专家", null);
        for (int i = 1; i <= 4; i++) {
            long u = messages.insert(SESSION, "user", "场景问题" + i, null, null, null, null, null);
            long a = messages.insert(SESSION, "assistant", "场景回答" + i, null, null, null, null, null);
            long t = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, u, null, scene.id());
            turns.complete(t, a);
        }
        when(llm.chat(any(), anyList(), anyString())).thenReturn(
                new OpenAiChatClient.Completion("场景压缩摘要", null, null));

        var cp = compaction.compact(SESSION, 1);
        assertNotNull(cp);
        assertNotNull(compaction.load(SESSION, scene.id()));
        assertNull(compaction.load(SESSION, null));
    }

    @Test
    void rewindAndRebindingInvalidateAnInFlightCompactionEvenWithoutAnExistingStage() {
        addCompletedTurn(null);
        addCompletedTurn(null);
        when(llm.chat(any(), anyList(), anyString())).thenAnswer(invocation -> {
            sessions.invalidateContextStage(SESSION);
            return new OpenAiChatClient.Completion("已撤回的旧摘要", null, null);
        });
        assertNull(compaction.compact(SESSION, 1));
        assertNull(compaction.load(SESSION, null));

        when(llm.chat(any(), anyList(), anyString())).thenAnswer(invocation -> {
            sessions.setProject(SESSION, "other-project");
            sessions.setProject(SESSION, null);
            return new OpenAiChatClient.Completion("旧绑定的摘要", null, null);
        });
        assertNull(compaction.compact(SESSION, 1));
        assertNull(compaction.load(SESSION, null));
    }

    @Test
    void endingAnOrdinaryTaskStartsAContextWithNoPreviousMainlineSummary() {
        addCompletedTurn(null);
        addCompletedTurn(null);
        when(llm.chat(any(), anyList(), anyString())).thenReturn(
                new OpenAiChatClient.Completion("旧普通段的摘要", null, null));
        assertNotNull(compaction.compact(SESSION, 1));
        var scene = scenes.start(SESSION, "临时工作", null, null);
        addCompletedTurn(scene.id());
        scenes.end(SESSION, scene.id());
        assertNull(compaction.load(SESSION, null));
        assertNull(compaction.compact(SESSION, 1));
    }

    @Test
    void sceneCompactionKeepsOnlyInterjectionsOfTheSelectedTurns() {
        var scene = scenes.start(SESSION, "调试", null, null);
        String key = ChatMessageStore.STEER_TURN_PREFIX + "selected";
        long user = messages.insert(SESSION, "user", "初始问题", null, null, null, null, key);
        messages.insert(SESSION, "user", "场景插话", null, null, null, ChatMessageStore.KIND_STEER, key);
        messages.insert(SESSION, "assistant", "插话回复", null, null, null, ChatMessageStore.KIND_STEER_REPLY, key);
        messages.insert(SESSION, "user", "无关插话", null, null, null, ChatMessageStore.KIND_STEER,
                ChatMessageStore.STEER_TURN_PREFIX + "other");
        long reply = messages.insert(SESSION, "assistant", "结论", null, null, null, null, key);
        long turn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, user, null, scene.id());
        turns.complete(turn, reply);
        addCompletedTurn(scene.id());
        when(llm.chat(any(), anyList(), anyString())).thenAnswer(call -> {
            List<OpenAiChatClient.ChatMessage> prompt = call.getArgument(1);
            assertTrue(prompt.getLast().content().contains("场景插话"));
            assertTrue(prompt.getLast().content().contains("插话回复"));
            assertFalse(prompt.getLast().content().contains("无关插话"));
            return new OpenAiChatClient.Completion("场景交接", null, null);
        });
        var result = compaction.compact(SESSION, 1);
        assertEquals(4, result.compactedCount());
        assertEquals(reply, result.cutoffMessageId());
    }

    @Test
    void bothRebindingPathsEndTheActiveSceneAndAllowAnother() {
        var first = scenes.start(SESSION, "项目场景", null, null);
        sessions.setProject(SESSION, null);
        assertEquals(first.id(), scenes.active(SESSION).id(), "同一绑定不应关闭场景");
        sessions.setProject(SESSION, "project-b");
        assertEquals("ended", scenes.find(SESSION, first.id()).status());
        assertNull(scenes.state(SESSION).active());

        var second = scenes.start(SESSION, "Agent 场景", null, null);
        sessions.updateConfig(SESSION, null, null, "agent-b", null, null, null, null);
        assertEquals("ended", scenes.find(SESSION, second.id()).status());
        assertNull(scenes.activeSceneId(SESSION));
        assertNotNull(scenes.fork(SESSION, "新场景", null, null, 0));
    }

    @Test
    void autoCompactIsPerSessionAndPartialUpdatesDoNotResetIt() {
        sessions.insert("other", "other");
        var service = new ChatSessionService(sessions, messages, new ChatLiveStore(), null, om, turns,
                null, null, null, null);
        assertTrue(sessions.findById(SESSION).orElseThrow().autoCompact());
        var settings = service.updateConfig(SESSION, new cc.ginpika.rukksh.agent.chat.dto.ChatDtos.ConfigRequest(
                null, null, null, null, null, null, null, false));
        assertFalse(settings.autoCompact());
        service.updateConfig(SESSION, new cc.ginpika.rukksh.agent.chat.dto.ChatDtos.ConfigRequest(
                null, null, null, true, null, null, null, null));
        assertFalse(service.list().stream().filter(s -> SESSION.equals(s.id())).findFirst().orElseThrow().autoCompact());
        assertTrue(sessions.findById("other").orElseThrow().autoCompact());
        long id = addTurn("问题", "回答");
        var branch = service.branch(SESSION, id);
        assertFalse(sessions.findById(branch.id()).orElseThrow().autoCompact());
    }

    @Test
    void disabledSessionStillAllowsExplicitCompactionAndKeepsItsSummary() throws Exception {
        for (int i = 0; i < 8; i++) addTurn("问题", "答".repeat(500));
        sessions.updateConfig(SESSION, null, null, null, null, null, null, null, false);
        runAuto(4100, 5000);
        verifyNoInteractions(llm);
        when(llm.chat(any(), anyList(), anyString())).thenReturn(answer("手动整理"));
        var cp = compaction.compact(SESSION, 2);
        assertNotNull(cp);
        assertEquals(12, cp.compactedCount());
        assertNull(compaction.compact(SESSION, 2));
        assertEquals(cp, compaction.load(SESSION, null));
        assertTrue(contextService.rawContext(SESSION).toString().contains("手动整理"));
    }

    @Test
    void changingPreferenceInFlightPreventsLateWriteForMainAndScene() throws Exception {
        for (int i = 0; i < 8; i++) addTurn("问题", "答".repeat(500));
        when(llm.chat(any(), anyList(), anyString())).thenAnswer(call -> {
            sessions.updateConfig(SESSION, null, null, null, null, null, null, null, false);
            return answer("迟到的摘要");
        });
        runAuto(4100, 5000);
        assertNull(compaction.load(SESSION, null));
        sessions.updateConfig(SESSION, null, null, null, null, null, null, null, true);
        var scene = scenes.start(SESSION, "独立任务", null, null);
        for (int i = 0; i < 8; i++) addTurn("任务", "答".repeat(500));
        runAuto(4100, 5000);
        assertNull(compaction.load(SESSION, scene.id()));
        verify(llm, times(2)).chat(any(), anyList(), anyString());
    }

    @Test
    void noFixed48kLimitAndLiveToolBodiesDoNotIncreaseReplayPressure() {
        assertEquals(650_000L, props.compactThreshold(1_000_000));
        addTurn("第一轮", "答".repeat(55_000));
        long u = messages.insert(SESSION, "user", "本轮", null, null, null, null, null);
        long turn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, u, null, null);
        var plan = contextService.plannedRequestBody(sessions.findById(SESSION).orElseThrow(),
                new ModelTarget("http://fixture", "key", "model"), null, 1_048_576, u, turn);
        var before = plan.replayBudget("结论");
        plan.body().withArray("messages").addObject().put("role", "tool").put("content", "工".repeat(700_000));
        assertEquals(before, plan.replayBudget("结论"));
        assertTrue(before.historyTokens() > 48000);
        assertTrue(before.historyTokens() < props.compactThreshold(before.availableTokens()));
        compaction.compactIfNeeded(SESSION, before);
        assertFalse(compaction.running(SESSION));
        verifyNoInteractions(llm);
    }

    @Test
    void automaticRetainsRecentTurnsAndPreviewSeparatesReportedInput() throws Exception {
        long last = 0;
        for (int i = 0; i < 20; i++) last = addTurn("目标" + i, "答".repeat(500));
        messages.updateContext(last, ChatTraceCodec.writeCalls(om, List.of(
                new cc.ginpika.rukksh.agent.chat.dto.ChatDtos.LlmCall(0, "{}", "{\"usage\":{\"prompt_tokens\":12345}}", true))));
        when(llm.chat(any(), anyList(), anyString())).thenReturn(answer("目标与约束"));
        runAuto(10_400, 16_000);
        var usage = contextService.contextUsage(SESSION, null);
        assertEquals(28, usage.compactedMessages());
        assertEquals(6, usage.retainedTurns());
        assertEquals(12345L, usage.lastInputTokens());
        assertFalse(usage.compacting());
        assertEquals(40, messages.listBySession(SESSION).size());
    }

    @Test
    void automaticRejectsNegativeSavings() throws Exception {
        for (int i = 0; i < 6; i++) addTurn("问", "答".repeat(260));
        when(llm.chat(any(), anyList(), anyString())).thenReturn(answer("膨".repeat(1100)));
        runAuto(1650, 2400);
        verify(llm).chat(any(), anyList(), anyString());
        assertNull(compaction.load(SESSION, null));
    }

    @Test
    void coversEveryBatchIncludingOversizedUserTailBeforeCommitting() {
        addTurn("首轮目标" + "文".repeat(60_000) + "末尾约束", "最早结论");
        for (int i = 0; i < 20; i++) addTurn("问题编号-" + i + "。", "答".repeat(1500));
        List<String> prompts = new java.util.ArrayList<>();
        when(llm.chat(any(), anyList(), anyString())).thenAnswer(call -> {
            List<OpenAiChatClient.ChatMessage> ms = call.getArgument(1);
            String prompt = ms.getLast().content();
            if (!prompts.isEmpty()) assertTrue(prompt.contains("累计阶段" + prompts.size()));
            prompts.add(prompt);
            return answer("累计阶段" + prompts.size());
        });
        var cp = compaction.compact(SESSION, 2);
        assertTrue(prompts.size() >= 3);
        assertTrue(prompts.getFirst().contains("首轮目标"));
        var joined = String.join("", prompts);
        assertTrue(joined.contains("末尾约束"));
        for (int i = 0; i < 18; i++) assertTrue(joined.contains("问题编号-" + i + "。"));
        assertFalse(joined.contains("问题编号-18。"));
        assertEquals(38, cp.compactedCount());
        assertEquals("累计阶段" + prompts.size(), cp.summary());
    }

    @Test
    void failedSecondBatchDoesNotReplaceExistingCheckpoint() {
        addTurn("目标", "结论");
        addTurn("问", "答");
        when(llm.chat(any(), anyList(), anyString())).thenReturn(answer("第一版约束"), answer("中间态"))
                .thenThrow(new IllegalStateException("模型异常"));
        var original = compaction.compact(SESSION, 1);
        addTurn("文".repeat(50_000), "尾部更正");
        addTurn("保留", "原文");
        assertNull(compaction.compact(SESSION, 1));
        assertEquals(original, compaction.load(SESSION, null));
        verify(llm, times(3)).chat(any(), anyList(), anyString());
    }

    private void runAuto(long tokens, long available) throws InterruptedException {
        compaction.compactIfNeeded(SESSION, new ContextPlan.ReplayBudget(tokens, available, 0,
                scenes.activeSceneId(SESSION), sessions.contextScopeRevision(SESSION)));
        long limit = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (compaction.running(SESSION) && System.nanoTime() < limit) Thread.sleep(5);
        assertFalse(compaction.running(SESSION));
    }

    private OpenAiChatClient.Completion answer(String content) {
        return new OpenAiChatClient.Completion(content, null, null);
    }

    private long addTurn(String text, String reply) {
        long user = messages.insert(SESSION, "user", text, null, null, null, null, null);
        long assistant = messages.insert(SESSION, "assistant", reply, null, null, null, null, null);
        long turn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, user, null, scenes.activeSceneId(SESSION));
        turns.complete(turn, assistant);
        return assistant;
    }

    private void addCompletedTurn(Long sceneId) {
        long user = messages.insert(SESSION, "user", "问题", null, null, null, null, null);
        long assistant = messages.insert(SESSION, "assistant", "回答", null, null, null, null, null);
        long turn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, user, null, sceneId);
        turns.complete(turn, assistant);
    }
}
