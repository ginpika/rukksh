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
        var props = new ContextProps();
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
        assertEquals("固定系统指令", msgs.get(0).path("content").asText());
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

    private void addCompletedTurn(Long sceneId) {
        long user = messages.insert(SESSION, "user", "问题", null, null, null, null, null);
        long assistant = messages.insert(SESSION, "assistant", "回答", null, null, null, null, null);
        long turn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, user, null, sceneId);
        turns.complete(turn, assistant);
    }
}
