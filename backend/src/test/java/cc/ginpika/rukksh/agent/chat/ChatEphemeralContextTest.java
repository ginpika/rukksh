package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore.HubRow;
import cc.ginpika.rukksh.agent.chat.turn.ChatHistoryProvider;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.agent.runtime.ExecStore;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionStore;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus;
import cc.ginpika.rukksh.ai.computer.terminal.TerminalService;
import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.ToolValidator;
import cc.ginpika.rukksh.ai.core.tool.terminal.RunCommandTool;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** P1 scenarios through the real single-chat runner and SQLite stores with a scripted model. */
class ChatEphemeralContextTest {
    private static final String SESSION = "chat";
    private static final String ACTOR = "alice";
    private static final int WINDOW = 4096;

    private final ObjectMapper om = new ObjectMapper();
    private final ContextProps props = new ContextProps();
    private final OpenAiChatClient client = mock(OpenAiChatClient.class);
    private final TerminalService terminal = mock(TerminalService.class);
    private final ChatTurnCompletion completion = mock(ChatTurnCompletion.class);
    private final SingleConnectionDataSource data = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(data);
    private ChatMessageStore messages;
    private ChatContextManifests manifests;
    private ChatContextService context;
    private ChatTurnRunner runner;

    @BeforeEach
    void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(data);
        var sessions = new HubSessionStore(jdbc);
        sessions.insert(SESSION, "P1 fixture");
        sessions.setMemoryOff(SESSION, true);
        messages = new ChatMessageStore(jdbc);
        var turns = new TurnStore(jdbc);
        var settings = mock(SettingsService.class);
        when(settings.resolveChatModel(null)).thenReturn(new ModelTarget("http://fixture", "key", "model"));
        when(settings.chatContextWindow(null)).thenReturn(WINDOW);
        when(settings.resolveChat("large")).thenReturn(new SettingsService.ResolvedModel("large",
                new ModelTarget("http://fixture", "key", "large-model"), WINDOW * 2, null));
        var prompts = mock(AgentPromptService.class);
        when(prompts.builtinSystem(null)).thenReturn("保留对话已确认的约定。");
        var projects = mock(ProjectStore.class);
        var tools = new ToolRegistry(List.of(new RunCommandTool(), new ClientEnvironmentTool(), new SpeakTool(), new ExpressTool()), om);
        props.setReserveOutputTokens(512);
        props.setCompressHistory(false);
        var history = new ChatHistoryProvider(messages, turns, new ChatLiveStore(), om, props);
        var sources = new ChatContextSources(jdbc, om);
        context = new ChatContextService(sessions, messages, om, settings, prompts, tools, projects,
                new ContextBuilder(om, List.of(history)), props, history, sources, turns,
                new ChatScenes(jdbc, new ChatLiveStore(), mock(SessionEventBus.class)));
        var dispatcher = new ChatToolDispatcher(om, new ToolValidator(tools, om),
                null, null, null, terminal, null, null);
        var recorder = new ToolExecutionRecorder(new ToolExecutionStore(jdbc), mock(RuntimeEventBus.class));
        runner = new ChatTurnRunner(new AgentRuntime(client), recorder, settings, sessions, messages, om, tools,
                mock(SubagentToolPort.class), mock(MemoryWriter.class), projects, new ChatTaskRunner(new TaskStore(jdbc)),
                turns, mock(SessionTodoService.class), context, dispatcher, completion, new ChatLiveStore());
        manifests = new ChatContextManifests(sessions, turns);
        runner.setContextPilot(sources, manifests);
    }

    @AfterEach
    void close() {
        data.destroy();
    }

    @Test
    void contextUsageCountsOnlyFittedMessagesAndHonorsTheComposerModelWithoutSending() {
        append("user", "不再回放的旧历史".repeat(2000));
        append("assistant", "旧回答");
        append("user", "查看当前上下文");
        append("assistant", "保留这句");
        var usage = context.contextUsage(SESSION, null);
        var preview = context.rawContext(SESSION);
        assertFalse(preview.body().toString().contains("不再回放的旧历史"));
        assertTrue(preview.body().toString().contains("保留这句"));
        assertEquals(WINDOW, usage.windowTokens());
        assertTrue(usage.systemTokens() > 0 && usage.dialogueTokens() > 0 && usage.toolTokens() > 0);
        assertTrue(usage.overheadTokens() >= 0 && usage.reservedOutputTokens() > 0 && usage.safetyTokens() > 0);
        assertEquals(ContextPlan.estimateRequest(preview.body()), usage.systemTokens() + usage.dialogueTokens()
                + usage.contextTokens() + usage.toolTokens() + usage.overheadTokens());
        assertEquals(WINDOW * 2, context.contextUsage(SESSION, "large").windowTokens());
        verifyNoInteractions(client);
    }

    @Test
    void keepsRecentNarrativeAgreementAndRestoresLegacyReplayWhenDisabled() {
        String oldText = "旧过程\n" + "镇上的守卫一遍遍巡过石桥。\n".repeat(1000);
        append("user", "继续旅程");
        long oldReplyId = append("assistant", oldText);
        append("user", "已撤回的支线");
        long withdrawn = append("assistant", "不可自动回放的旧结论");
        jdbc.update("INSERT INTO memory_retracted_source(ref, retracted_at) VALUES(?, 1)",
                "chat_message:" + withdrawn);
        append("user", "约定后续只用代号青灯。");
        append("assistant", "确认使用代号青灯。");
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            String replay = body.path("messages").toString();
            assertFalse(replay.contains("旧过程"));
            assertFalse(replay.contains("已撤回的支线"));
            assertFalse(replay.contains("不可自动回放的旧结论"));
            assertTrue(replay.contains("确认使用代号青灯"));
            assertTrue(replay.contains("发出约定的信号"));
            return answer("青灯");
        });
        assertEquals("青灯", chat("发出约定的信号"));
        var outbound = manifests.recent(SESSION, ACTOR, null, 10);
        assertEquals(1, outbound.size());
        var selection = outbound.getFirst().selection();
        assertTrue(selection.omitted().stream().flatMap(entry -> entry.refs().stream())
                .anyMatch(ref -> ref.value().equals("message:" + oldReplyId)));
        assertEquals(oldText, messages.listBySession(SESSION).get(1).content());
    }

    @Test
    void archivesOversizeLiveToolResultAndReadsExactEvidenceInTheSameTurn() {
        verifyEvidence(2000, "");
    }

    @Test
    void keepsOriginalMiddleBeyondSharedLoopCap() {
        verifyEvidence(8000, "end of log\n".repeat(12000));
    }

    private void verifyEvidence(int lines, String tail) {
        String log = "INFO health probe ok\n".repeat(lines);
        String evidence = "ERROR root cause 🧩 missing tls certificate";
        when(terminal.run(any(JsonNode.class), eq(TerminalService.SOURCE_CHAT)))
                .thenReturn(new ToolResult(RunCommandTool.NAME, "{}", log + evidence + tail, false));
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            assertTrue(body.path("tools").toString().contains(ChatContextSources.TOOL_NAME));
            return toolCall("logs", RunCommandTool.NAME,
                    om.createObjectNode().put("target", "fixture").put("command", "cat service.log"));
        }).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            String preview = toolResult(body, "logs");
            assertFalse(preview.contains(evidence));
            assertTrue(preview.length() < log.length());
            var ref = Pattern.compile("artifact:[1-9][0-9]*").matcher(preview);
            assertTrue(ref.find(), "the reduced live tool result must include its readable artifact reference");
            return toolCall("read", ChatContextSources.TOOL_NAME, om.createObjectNode().put("action", "read")
                    .put("source", ref.group()).put("offset", log.length()).put("length", evidence.codePointCount(0, evidence.length())));
        }).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            String exact = om.readTree(toolResult(body, "read")).path("content").asText();
            assertEquals(evidence, exact);
            return answer(exact);
        });

        assertEquals(evidence, chat("根据服务日志找出启动失败的根因"));
        assertEquals(log + evidence + tail, jdbc.queryForObject(
                "SELECT content FROM task_artifact WHERE kind = 'tool_result'", String.class));
        var outbound = manifests.recent(SESSION, ACTOR, null, 10);
        assertEquals(List.of(2, 1, 0), outbound.stream().map(ChatContextManifests.Manifest::round).toList());
        assertEquals(1, outbound.stream().map(ChatContextManifests.Manifest::executionId).distinct().count());
        assertTrue(outbound.get(1).selection().selected().stream().flatMap(entry -> entry.refs().stream())
                .anyMatch(ref -> ref.value().startsWith("artifact:")));
        verify(terminal).run(any(JsonNode.class), eq(TerminalService.SOURCE_CHAT));
    }

    @Test
    void fitsDelegatedSummaryAndPagesArchivedTailWithoutPromotingReplyToMemory() {
        String hiddenTail = "保存在报告原文末尾的根因";
        String prefix = "逐步检查日志\n".repeat(1000);
        String reportText = prefix + hiddenTail;
        long input = append("user", "调查故障");
        var taskStore = new TaskStore(jdbc);
        long parent = new ChatTaskRunner(taskStore).begin(SESSION, AgentDirectory.BUILTIN_ID, "parent", "调查故障");
        var turns = new TurnStore(jdbc);
        long parentTurn = turns.begin(SESSION, TurnTrigger.Source.USER_INPUT, input, parent);
        long child = taskStore.beginExec(ExecStore.KIND_AGENT, null, null, parent, SESSION,
                AgentDirectory.BUILTIN_ID, "日志分析", """
                {"_rukksh_context":{"parent_task_id":%d,"turn_id":%d,"project_id":null,"refs":[]}}
                """.formatted(parent, parentTurn), null);
        long report = messages.insert(SESSION, "assistant", reportText, null, null, null,
                ChatMessageStore.KIND_SUBAGENT, """
                {"title":"日志分析","summary":"检查完成","status":"done","execId":%d,"contextScoped":true}
                """.formatted(child));
        turns.record(SESSION, TurnTrigger.Source.SUBAGENT_REPORT, report);
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            String replay = body.path("messages").toString();
            assertTrue(replay.contains("检查完成"));
            assertTrue(replay.contains("message:" + report));
            assertFalse(replay.contains("逐步检查日志"));
            assertFalse(replay.contains(hiddenTail));
            return toolCall("report", ChatContextSources.TOOL_NAME,
                    om.createObjectNode().put("action", "read").put("source", "message:" + report)
                            .put("offset", prefix.length()));
        }).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            assertEquals(hiddenTail, om.readTree(toolResult(body, "report")).path("content").asText());
            return answer("已定位故障");
        }).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            String replay = body.path("messages").toString();
            assertFalse(replay.contains("检查完成"));
            assertFalse(replay.contains(hiddenTail));
            return answer("继续");
        });

        assertEquals("已定位故障", chat("核对调查报告尾部"));
        assertEquals(reportText, messages.listBySession(SESSION).stream()
                .filter(row -> row.id() == report).findFirst().orElseThrow().content());
        assertFalse(messages.listBySession(SESSION).getLast().toolRounds().contains(hiddenTail));
        verify(completion).complete(any(), any(), any(), anyLong(), anyLong(), eq("核对调查报告尾部"),
                eq("已定位故障"), eq(false));
        jdbc.update("INSERT INTO memory_retracted_source(ref, retracted_at) VALUES(?, 1)", "task:" + child);
        assertEquals("继续", chat("继续检查"));
    }

    @Test
    void alternateExecutionStillUsesItsOwnRequestBodyWithPilotEnabled() {
        var execution = mock(ChatExecution.class);
        var row = new HubRow("table", null, "multi-agent", null, null, "peer", null,
                true, false, 0, false, false, 0L, 0L);
        when(execution.resolveOrCreate("table")).thenReturn(row);
        var assembled = om.createObjectNode().put("model", "model");
        assembled.putArray("messages").addObject().put("role", "user").put("content", "圆桌议题");
        when(execution.requestBody(eq(row), any(), isNull(), eq(WINDOW))).thenReturn(assembled);
        when(client.chatRaw(any(), same(assembled), any(), any(), any())).thenReturn(answer("圆桌答复"));
        when(client.chatRaw(any(), same(assembled), any(), any())).thenReturn(answer("圆桌答复"));

        assertEquals("圆桌答复", runner.chatStream(execution, "table", "议题", null, null, new ChatStream() {}).message());
        verify(client, never()).chatRaw(any(), any(), any(), any(), any(), any());
    }

    @Test
    void supplementCancelsTheInFlightRequestAndBothInputReferencesAppearInTheNextManifest() {
        String initial = "先复核发布计划";
        String supplement = "补充检查回退步骤";
        var stream = new ChatStream() {
            long initialId;
            long supplementId;
            final List<Integer> resets = new ArrayList<>();

            @Override public boolean steerable() { return true; }
            @Override public String actorId() { return ACTOR; }
            @Override public void meta(String sessionId, long messageId) { initialId = messageId; }
            @Override public void steer(long messageId, String text) { supplementId = messageId; }
            @Override public void reset(int round) { resets.add(round); }
        };
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            recordOutbound(inv.getArgument(1), inv.getArgument(5));
            OpenAiChatClient.CallControl control = inv.getArgument(4);
            assertEquals(runner.steer(SESSION, stream.initialId, supplement, ACTOR), stream.supplementId);
            assertTrue(control.cancelled());
            throw new OpenAiChatClient.ChatFailure(0, "fixture cancelled after send", null);
        }).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            String replay = body.path("messages").toString();
            assertEquals(2, replay.split(initial, -1).length);
            assertEquals(2, replay.split(supplement, -1).length);
            return answer("已复核发布和回退步骤");
        });

        assertEquals("已复核发布和回退步骤", runner.chatStream(SESSION, initial, null, null, stream).message());
        assertEquals(List.of(0), stream.resets);
        var outbound = manifests.recent(SESSION, ACTOR, null, 10);
        assertEquals(List.of(1, 0), outbound.stream().map(ChatContextManifests.Manifest::round).toList());
        List<String> selectedRefs = outbound.getFirst().selection().selected().stream()
                .flatMap(entry -> entry.refs().stream()).map(ref -> ref.value()).toList();
        assertTrue(selectedRefs.containsAll(List.of("message:" + stream.initialId, "message:" + stream.supplementId)));
    }

    private long append(String role, String text) {
        return messages.insert(SESSION, role, text, null, null, null, null, null);
    }

    @Test
    void clientDetailsReachOnlyTheRequestedTurnAndStayOutOfReplayAndToolAudit() {
        String ip = "203.0.113.77";
        var snapshot = new ClientEnvironmentTool.Snapshot(om.createObjectNode().put("ip", ip).toString());
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            int n = calls.getAndIncrement();
            assertEquals(n == 1, body.toString().contains(ip));
            if (n == 0 || n == 2) {
                assertTrue(body.path("tools").toString().contains(ClientEnvironmentTool.NAME));
                return toolCall("env" + n, ClientEnvironmentTool.NAME, om.createObjectNode().put("userId", "other"));
            }
            assertEquals(n == 1 ? snapshot.json() : ClientEnvironmentTool.Snapshot.EMPTY.json(),
                    toolResult(body, "env" + (n - 1)));
            return answer("已读取");
        });
        var request = new ChatDtos.ChatRequest(SESSION, "设备", null, null);
        assertEquals("已读取", runner.chatFromClient(request, request.input(), ACTOR, null, List.of(), snapshot).message());
        assertEquals("已读取", chat("另一次访问"));
        assertEquals(4, calls.get());
        assertFalse(jdbc.queryForList("select tool_rounds, trace, context from chat_message").toString().contains(ip));
        assertEquals(2, jdbc.queryForObject("select count(*) from tool_execution where result = ?", Integer.class,
                ClientEnvironmentTool.REDACTED));
        assertFalse(ChatContextSources.preservesToolResult(ClientEnvironmentTool.NAME));
    }

    @Test
    void speakPublishesInOrderWithoutSteeringOrEndingTheToolBatch() throws Exception {
        props.setDeferredTools(true);
        var store = new ChatLiveStore();
        var events = new ArrayList<String>();
        var stream = new ChatStream() {
            ChatLiveStore.Run run;
            @Override public boolean steerable() { return true; }
            @Override public String actorId() { return ACTOR; }
            @Override public void meta(String session, long id) { run = store.start(session, id, "查一下"); }
            @Override public void round(int round) { store.round(run, round); }
            @Override public void expression(String agentId, String expression) {
                assertEquals("builtin", agentId);
                events.add(expression);
            }
            @Override public void progress(long id, String text) {
                assertEquals(id, messages.listBySession(SESSION).getLast().id());
                events.add(text);
                store.interim(run, new ChatDtos.InterimReply(id, text, "progress"));
            }
        };
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            assertTrue(ToolRegistry.exposed(body, "speak"));
            assertTrue(body.path("messages").toString().contains("自主调用 speak"));
            assertTrue(ToolRegistry.exposed(body, "express"));
            var response = toolCall("a", "speak", om.createObjectNode().put("text", "先看日志")
                    .put("expression", "curious"));
            var batch = (com.fasterxml.jackson.databind.node.ArrayNode) response.message().path("tool_calls");
            batch.add(toolCall("face", "express", om.createObjectNode().put("expression", "happy")).message().path("tool_calls").get(0));
            batch.add(toolCall("b", ClientEnvironmentTool.NAME, om.createObjectNode().put("purpose", "排查设备连接问题"))
                    .message().path("tool_calls").get(0));
            batch.add(toolCall("c", "speak", om.createObjectNode().put("text", "接着核对配置")).message().path("tool_calls").get(0));
            return response;
        }).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            recordOutbound(body, inv.getArgument(5));
            assertEquals(List.of("先看日志", "curious", "happy", "接着核对配置"), events);
            assertTrue(toolResult(body, "face").contains("表情已展示"));
            assertEquals(2, store.snapshot(SESSION).interims().size());
            assertTrue(toolResult(body, "a").contains("已发送"));
            assertTrue(toolResult(body, "c").contains("已发送"));
            assertFalse(toolResult(body, "b").contains("尚未执行"));
            return answer("配置正确");
        });
        assertEquals("配置正确", runner.chatStream(SESSION, "查一下", null, null, stream).message());
        var rows = messages.listBySession(SESSION);
        assertEquals(4, rows.size());
        assertEquals("progress", rows.get(1).kind());
        var trace = ChatTraceCodec.readTrace(om, rows.getLast().trace());
        assertEquals("done", trace.getFirst().outcome());
        assertEquals("排查设备连接问题", trace.get(1).purpose());
        assertFalse(trace.get(1).args().contains("purpose"));
        assertNotNull(trace.get(1).startedAtMs());
        assertNotNull(trace.get(1).durationMs());
        assertNull(trace.get(1).result());
        assertFalse(rows.getLast().toolRounds().contains("express"));
        assertFalse(rows.getLast().toolRounds().contains("curious"));
        assertFalse(rows.getLast().toolRounds().contains("happy"));
        assertTrue(rows.getLast().toolRounds().contains("先看日志"));
        assertEquals(rows.getFirst().meta(), rows.get(2).meta());
        assertEquals(rows.getLast().id(), jdbc.queryForObject("SELECT reply_message_id FROM chat_turn", Long.class));
        assertEquals(1, new ChatHistoryProvider(messages, new TurnStore(jdbc), new ChatLiveStore(), om, props)
                .turns(SESSION).size());
    }

    @Test
    void stoppingAfterProgressKeepsOnlyTheDeliveredMessage() {
        var stream = new ChatStream() {
            long trigger;
            @Override public boolean steerable() { return true; }
            @Override public String actorId() { return ACTOR; }
            @Override public void meta(String session, long id) { trigger = id; }
            @Override public void progress(long id, String text) {
                assertEquals("确认了第一项", text);
                assertTrue(runner.requestStop(SESSION, trigger, ACTOR));
            }
        };
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            recordOutbound(inv.getArgument(1), inv.getArgument(5));
            var response = toolCall("a", "speak", om.createObjectNode().put("text", "确认了第一项"));
            ((com.fasterxml.jackson.databind.node.ArrayNode) response.message().path("tool_calls"))
                    .add(toolCall("b", "speak", om.createObjectNode().put("text", "继续下一项")).message().path("tool_calls").get(0));
            return response;
        });
        assertThrows(ChatStream.ChatCancelledException.class,
                () -> runner.chatStream(SESSION, "逐项确认", null, null, stream));
        var rows = messages.listBySession(SESSION);
        assertEquals(2, rows.size());
        assertEquals("progress", rows.getLast().kind());
        assertTrue(new TurnStore(jdbc).messageExecutions(SESSION).get(stream.trigger).stopped());
        assertNull(jdbc.queryForObject("SELECT reply_message_id FROM chat_turn", Long.class));
    }

    @Test
    void speakIsForegroundOnlyAndCannotAddressAnotherSession() {
        var tools = new ToolRegistry(List.of(new SpeakTool(), new ExpressTool()), om);
        var chat = cc.ginpika.rukksh.ai.core.tool.ToolSurface.CHAT;
        assertTrue(tools.readOnlyToolsOf(chat).isEmpty());
        assertTrue(tools.toolsOf(List.of("speak", "express"), chat).isEmpty());
        assertFalse(tools.isParallelizable("speak"));
        assertFalse(tools.isParallelizable("express"));
        for (String name : List.of("speak", "express")) {
            for (ObjectNode args : List.of(om.createObjectNode().put("expression", "wink"),
                    om.createObjectNode().putNull("expression"),
                    om.createObjectNode().put("expression", "happy").put("peerId", "other"))) {
                if ("speak".equals(name)) args.put("text", "进展");
                assertEquals(ToolResult.Status.FAILED, SpeakTool.send(om,
                        toolCall("invalid", name, args).message().path("tool_calls").get(0),
                        (text, face) -> fail("unexpected delivery")).status());
            }
        }
        var call = toolCall("a", "speak", om.createObjectNode().put("text", "进展").put("sessionId", "other"));
        assertEquals(ToolResult.Status.FAILED, SpeakTool.send(om, call.message().path("tool_calls").get(0),
                (text, face) -> fail("unexpected delivery")).status());
    }

    @Test
    void speakRejectsPurposeAndToolPurposeValidatesAndStripsBusinessArgs() {
        var speakWithPurpose = toolCall("s", "speak",
                om.createObjectNode().put("text", "进展").put("purpose", "检查目录")).message().path("tool_calls").get(0);
        assertEquals(ToolResult.Status.FAILED, SpeakTool.send(om, speakWithPurpose,
                (text, face) -> fail("unexpected delivery")).status());

        for (String purpose : List.of(" ", "命令\n参数", "长".repeat(49))) {
            assertNull(cc.ginpika.rukksh.ai.core.tool.ToolPurpose.sanitize(purpose));
        }
        assertEquals("检查本地工作目录", cc.ginpika.rukksh.ai.core.tool.ToolPurpose.sanitize("  检查本地工作目录  "));
        assertTrue(cc.ginpika.rukksh.ai.core.tool.ToolPurpose.isContinuation("继续"));
        assertTrue(cc.ginpika.rukksh.ai.core.tool.ToolPurpose.isContinuation("继续。"));
        assertTrue(cc.ginpika.rukksh.ai.core.tool.ToolPurpose.isContinuation("Continue"));

        var schemas = om.createArrayNode();
        schemas.add(new RunCommandTool().schema(om));
        schemas.add(new SpeakTool().schema(om));
        schemas.add(new ExpressTool().schema(om));
        cc.ginpika.rukksh.ai.core.tool.ToolPurpose.attach(schemas);
        assertTrue(schemas.get(0).path("function").path("parameters").path("properties").has("purpose"));
        assertFalse(schemas.get(1).path("function").path("parameters").path("properties").has("purpose"));
        assertFalse(schemas.get(2).path("function").path("parameters").path("properties").has("purpose"));

        var cmdCall = toolCall("r", "run_command",
                om.createObjectNode().put("target", "local").put("command", "cd /tmp && ls").put("purpose", "检查目录"))
                .message().path("tool_calls").get(0);
        assertEquals("检查目录", cc.ginpika.rukksh.ai.core.tool.ToolPurpose.extract(cmdCall));
        var stripped = cc.ginpika.rukksh.ai.core.tool.ToolPurpose.strip(cmdCall);
        assertFalse(stripped.path("function").path("arguments").asText().contains("purpose"));
        assertTrue(stripped.path("function").path("arguments").asText().contains("cd /tmp && ls"));
    }

    @Test
    void malformedProgressDoesNotGenerateAMessage() {
        when(client.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            recordOutbound(inv.getArgument(1), inv.getArgument(5));
            return toolCall("a", "speak", om.createObjectNode().put("text", "  "));
        }).thenAnswer(inv -> {
            recordOutbound(inv.getArgument(1), inv.getArgument(5));
            assertTrue(toolResult(inv.getArgument(1), "a").contains("failed"));
            return answer("完成");
        });
        assertEquals("完成", chat("核对"));
        assertEquals(2, messages.listBySession(SESSION).size());
        assertEquals("failed", ChatTraceCodec.readTrace(om, messages.listBySession(SESSION).getLast().trace()).getFirst().outcome());
    }

    private String chat(String input) {
        return runner.chat(SESSION, input, null, null, null, ACTOR).message();
    }

    private static void recordOutbound(ObjectNode body, OpenAiChatClient.SubmissionListener listener) {
        assertNotNull(listener);
        assertTrue(ContextPlan.estimateRequest(body) + 512 + 1024 <= WINDOW);
        listener.submitted(body, body.toString().getBytes(StandardCharsets.UTF_8).length);
    }

    private OpenAiChatClient.RawResult answer(String content) {
        return new OpenAiChatClient.RawResult(om.createObjectNode().put("content", content), "fixture", "stop");
    }

    private OpenAiChatClient.RawResult toolCall(String id, String name, ObjectNode args) {
        var message = om.createObjectNode();
        message.putArray("tool_calls").addObject().put("id", id).put("type", "function")
                .putObject("function").put("name", name).put("arguments", args.toString());
        return new OpenAiChatClient.RawResult(message, "fixture", "tool_calls");
    }

    private static String toolResult(ObjectNode body, String id) {
        return StreamSupport.stream(body.path("messages").spliterator(), false)
                .filter(message -> id.equals(message.path("tool_call_id").asText()))
                .findFirst().orElseThrow().path("content").asText();
    }
}
