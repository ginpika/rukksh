package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.ChatHistoryProvider;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.context.ContextProvider;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** 验证 /api/sessions/{id}/raw-context 返回与 Prefix-Stable 架构对齐的语义分段及 legacy 回退切片。 */
class ChatRawContextSegmentsTest {
    private static final String SESSION = "debug-session";

    private final ObjectMapper om = new ObjectMapper();
    private final SingleConnectionDataSource data = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(data);
    private HubSessionStore sessions;
    private ChatMessageStore messages;
    private TurnStore turns;
    private ChatScenes scenes;
    private ChatContextService context;

    @BeforeEach
    void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(data);
        sessions = new HubSessionStore(jdbc);
        sessions.insert(SESSION, "调试会话");
        messages = new ChatMessageStore(jdbc);
        turns = new TurnStore(jdbc);
        var settings = mock(SettingsService.class);
        when(settings.resolveChat(null)).thenReturn(new SettingsService.ResolvedModel("default",
                new ModelTarget("http://fixture", "key", "test-model"), 16_384, null));
        when(settings.resolveChatModel(null)).thenReturn(new ModelTarget("http://fixture", "key", "test-model"));
        when(settings.chatContextWindow(null)).thenReturn(16_384);
        var prompts = mock(AgentPromptService.class);
        when(prompts.builtinSystem(null)).thenReturn("系统基础提示词");
        var projects = mock(ProjectStore.class);
        var tools = new ToolRegistry(List.of(), om);
        var props = new ContextProps();
        props.setReserveOutputTokens(512);
        props.setCompressHistory(false);
        var history = new ChatHistoryProvider(messages, turns, new ChatLiveStore(), om, props);
        var sources = new ChatContextSources(jdbc, om);
        scenes = new ChatScenes(jdbc, new ChatLiveStore(), mock(SessionEventBus.class));
        ContextProvider memoryStub = new ContextProvider() {
            @Override public boolean dynamicTail() { return true; }
            @Override public String systemSuffix(ContextRequest req) { return "相关记忆条目"; }
            @Override public List<ContextFragment> fragments(ContextRequest req) {
                return List.of(
                        ContextFragment.reminder(ContextFragment.Layer.TASK, "memory_directives",
                                ContextFragment.Trust.AUTHORITATIVE_STATE, "用户全局规则"),
                        ContextFragment.reminder(ContextFragment.Layer.EVIDENCE, "memory",
                                ContextFragment.Trust.DATA, "相关记忆条目"));
            }
        };
        ContextProvider evolutionStub = new ContextProvider() {
            @Override public boolean dynamicTail() { return true; }
            @Override public String systemSuffix(ContextRequest req) { return "演化经验条目"; }
            @Override public List<ContextFragment> fragments(ContextRequest req) {
                return List.of(ContextFragment.reminder(ContextFragment.Layer.EVIDENCE, "cognitive_evolution",
                        ContextFragment.Trust.DATA, "演化经验条目"));
            }
        };
        context = new ChatContextService(sessions, messages, om, settings, prompts, tools, projects,
                new ContextBuilder(om, List.of(history, memoryStub, evolutionStub)),
                props, history, sources, turns, scenes);
        var compaction = new ChatCompactionService(jdbc, om, sessions, messages, turns, scenes,
                mock(ContextCompactor.class), settings, props);
        context.setCompaction(compaction);
    }

    @AfterEach
    void close() {
        data.destroy();
    }

    @Test
    void rawContextEmitsPrefixStableSegmentsCoveringSystemContinuationTurnsAndMergedReminders() {
        var scene = scenes.start(SESSION, "排查任务", "临时排查角色", "不得跳过断言");
        long oldUser = append(SESSION, "user", "早期提问");
        long oldReply = append(SESSION, "assistant", "早期回答");
        recordTurn(SESSION, oldUser, oldReply, scene.id());
        // 写入该任务段的压缩检查点，跳过早期轮次并注入 context_continuation
        jdbc.update("UPDATE chat_scene SET stage = ? WHERE id = ?",
                "{\"cutoffMessageId\":" + oldReply + ",\"summary\":\"早期排查已完成\",\"compactedCount\":2,\"updatedAt\":1}",
                scene.id());

        long recentUser = append(SESSION, "user", "查看最新状态");
        long recentReply = append(SESSION, "assistant", "当前一切正常");
        recordTurn(SESSION, recentUser, recentReply, scene.id());

        ChatDtos.RawContext raw = context.rawContext(SESSION);
        var wireMessages = raw.body().path("messages");
        assertEquals(5, wireMessages.size());
        assertEquals(1, raw.turns().size());
        assertEquals(new ChatDtos.TurnSpan(2, 4, "USER_INPUT", recentReply), raw.turns().getFirst());

        assertEquals(List.of(
                new ChatDtos.ContextSegment(0, 1, "system", List.of("system_base", "scene_role"), null),
                new ChatDtos.ContextSegment(1, 2, "continuation", List.of(ContextPlan.CONTINUATION_SOURCE), null),
                new ChatDtos.ContextSegment(2, 4, "turn", List.of("USER_INPUT"), recentReply),
                new ChatDtos.ContextSegment(4, 5, "reminder",
                        List.of("memory_directives", "memory", "cognitive_evolution"), null)
        ), raw.segments());
        assertEquals("system", wireMessages.get(0).path("role").asText());
        assertTrue(wireMessages.get(1).path("content").asText().contains("source=\"context_continuation\""));
        assertEquals("查看最新状态", wireMessages.get(2).path("content").asText());
        assertEquals("当前一切正常", wireMessages.get(3).path("content").asText());
        assertTrue(wireMessages.get(4).path("content").asText().contains("source=\"memory_directives\""));
        assertTrue(wireMessages.get(4).path("content").asText().contains("source=\"cognitive_evolution\""));
    }

    @Test
    void emptySessionEmitsSystemAndReminderSegmentsWithZeroTurns() {
        ChatDtos.RawContext raw = context.rawContext(SESSION);
        assertEquals(2, raw.body().path("messages").size());
        assertTrue(raw.turns().isEmpty());
        assertEquals(List.of(
                new ChatDtos.ContextSegment(0, 1, "system", List.of("system_base"), null),
                new ChatDtos.ContextSegment(1, 2, "reminder",
                        List.of("memory_directives", "memory", "cognitive_evolution"), null)
        ), raw.segments());
    }

    @Test
    void legacyFallbackAlignsTurnSpansAndDynamicReminderWithoutOffByOne() {
        String legacy = "legacy-session";
        jdbc.update("INSERT INTO hub_session(id, title, mode, created_at, updated_at) VALUES(?, ?, 'legacy', 1, 1)",
                legacy, "旧模式");
        long u1 = append(legacy, "user", "第一轮问题");
        long a1 = append(legacy, "assistant", "第一轮回答");
        recordTurn(legacy, u1, a1, null);

        ChatDtos.RawContext raw = context.rawContext(legacy);
        var wireMessages = raw.body().path("messages");
        assertEquals(4, wireMessages.size());
        assertEquals(List.of(new ChatDtos.TurnSpan(1, 3, "USER_INPUT", a1)), raw.turns());
        assertEquals("第一轮问题", wireMessages.get(1).path("content").asText());
        assertEquals("第一轮回答", wireMessages.get(2).path("content").asText());
        assertEquals(List.of(
                new ChatDtos.ContextSegment(0, 1, "system", List.of("system_base"), null),
                new ChatDtos.ContextSegment(1, 3, "turn", List.of("USER_INPUT"), a1),
                new ChatDtos.ContextSegment(3, 4, "reminder", List.of("dynamic_context"), null)
        ), raw.segments());

        // 若末尾是未回复的 user 消息，buildScoped 会把动态提醒插在它前面
        long u2 = append(legacy, "user", "追问一句");
        turns.begin(legacy, TurnTrigger.Source.USER_INPUT, u2, null, null);
        ChatDtos.RawContext pending = context.rawContext(legacy);
        var pendingMsgs = pending.body().path("messages");
        assertEquals(5, pendingMsgs.size());
        assertEquals(List.of(
                new ChatDtos.TurnSpan(1, 3, "USER_INPUT", a1),
                new ChatDtos.TurnSpan(4, 5, "USER_INPUT", null)
        ), pending.turns());
        assertEquals(List.of(
                new ChatDtos.ContextSegment(0, 1, "system", List.of("system_base"), null),
                new ChatDtos.ContextSegment(1, 3, "turn", List.of("USER_INPUT"), a1),
                new ChatDtos.ContextSegment(3, 4, "reminder", List.of("dynamic_context"), null),
                new ChatDtos.ContextSegment(4, 5, "turn", List.of("USER_INPUT"), null)
        ), pending.segments());
        assertEquals("追问一句", pendingMsgs.get(4).path("content").asText());
    }

    private void recordTurn(String sessionId, long userId, long replyId, Long sceneId) {
        long turnId = turns.begin(sessionId, TurnTrigger.Source.USER_INPUT, userId, null, sceneId);
        turns.complete(turnId, replyId);
    }

    private long append(String sessionId, String role, String content) {
        return messages.insert(sessionId, role, content, null, null, null, null, null);
    }
}
