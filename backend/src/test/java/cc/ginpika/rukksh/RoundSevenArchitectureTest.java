package cc.ginpika.rukksh;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.agent.chat.ChatContextSources;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextFragment.Layer;
import cc.ginpika.rukksh.agent.context.ContextFragment.Ref;
import cc.ginpika.rukksh.agent.context.ContextFragment.Trust;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.context.ContextProvider;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.context.EvolutionContextProvider;
import cc.ginpika.rukksh.agent.heartbeat.HeartbeatContextBuilder;
import cc.ginpika.rukksh.agent.member.AgentAnchorService;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionStore;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.core.tool.memory.ReflectLearnTool;
import cc.ginpika.rukksh.ai.knowledge.store.ChunkStore;
import cc.ginpika.rukksh.ai.knowledge.store.GraphStore;
import cc.ginpika.rukksh.ai.llm.AnthropicMessagesRequest;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryEditService;
import cc.ginpika.rukksh.ai.memory.MemoryEvidence;
import cc.ginpika.rukksh.ai.memory.MemoryExtractor;
import cc.ginpika.rukksh.ai.memory.MemoryHealthService;
import cc.ginpika.rukksh.ai.memory.MemoryItemEmbeddingWriter;
import cc.ginpika.rukksh.ai.memory.MemoryTime;
import cc.ginpika.rukksh.ai.memory.MemoryToolExecutor;
import cc.ginpika.rukksh.ai.memory.MemoryVocabulary;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.ai.memory.UserProfileService;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.recall.MemoryRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryEventEmbeddingStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryEventStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryHandoffStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemEmbeddingStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.ai.runtime.CalibratedTokenEstimator;
import cc.ginpika.rukksh.ai.runtime.ContextWindowManager;
import cc.ginpika.rukksh.ai.runtime.ToolBatchExecutor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelApiFormat;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.persistence.migration.SchemaColumnPatches;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import org.sqlite.SQLiteDataSource;

/**
 * Round 7 架构回归与演进验收测试：覆盖 Context Engine v4、Memory Engine v8 与硅基生命自我演化闭环。
 */
class RoundSevenArchitectureTest {

    private final ObjectMapper om = new ObjectMapper();

    private static final class DbFixture implements AutoCloseable {
        final org.springframework.jdbc.datasource.SingleConnectionDataSource ds;
        final JdbcTemplate jdbc;

        private DbFixture() {
            ds = TestSqliteDb.dataSource();
            jdbc = new JdbcTemplate(ds);
            new SchemaColumnPatches(jdbc).apply();
        }

        @Override
        public void close() {
            ds.destroy();
        }
    }

    // ==================== Pillar 1: Context Engine v4 ====================

    @Test
    void contextPlanMicroCompactsStaleLiveToolsBeforeDroppingHistoryAndEvidence() {
        ContextFragment sys = ContextFragment.system(Layer.INSTRUCTION, "system_base", Trust.INSTRUCTION, "rules");
        ContextFragment hist = new ContextFragment(Layer.WORK, "history/USER_INPUT", Trust.TRANSCRIPT,
                List.of(new Ref("user", "message:1")),
                List.of(om.createObjectNode().put("role", "user").put("content", "关键历史背景约定")));
        ContextFragment mem = ContextFragment.reminder(Layer.EVIDENCE, "memory", Trust.DATA, "本轮关键记忆证据");
        ContextFragment current = new ContextFragment(Layer.TASK, "history/USER_INPUT", Trust.TRANSCRIPT,
                List.of(new Ref("user", "message:2")),
                List.of(om.createObjectNode().put("role", "user").put("content", "继续分析")));

        ObjectNode body = om.createObjectNode().put("model", "fixture");
        var plan = ContextPlan.delegated(body, List.of(sys, hist, mem, current),
                new ContextPlan.Scope("s1", "builtin", null), 4200, 1000);
        ArrayNode msgs = (ArrayNode) plan.body().path("messages");

        // Round 0 stale verbose tool exchange
        ObjectNode a0 = msgs.addObject().put("role", "assistant");
        a0.putArray("tool_calls").addObject().put("id", "tc-old")
                .putObject("function").put("name", "read_file").put("arguments", "{\"path\":\"a.java\"}");
        msgs.addObject().put("role", "tool").put("tool_call_id", "tc-old")
                .put("content", "OLD_FILE_LINE\n".repeat(450));

        // Round 1 latest tool exchange
        ObjectNode a1 = msgs.addObject().put("role", "assistant");
        a1.putArray("tool_calls").addObject().put("id", "tc-new")
                .putObject("function").put("name", "search_text").put("arguments", "{\"q\":\"bug\"}");
        msgs.addObject().put("role", "tool").put("tool_call_id", "tc-new")
                .put("content", "LATEST_MATCH_RESULT");

        var fitted = plan.fit(plan.body(), (node, toolName) -> "artifact:77", java.util.Map.of());
        String wire = fitted.body().toString();
        assertTrue(wire.contains("关键历史背景约定"), "微压缩陈旧在途工具后应保住历史对话");
        assertTrue(wire.contains("本轮关键记忆证据"), "微压缩陈旧在途工具后应保住本轮记忆证据");
        assertTrue(wire.contains("tc-old") && wire.contains("artifact:77"),
                "旧工具调用与归档指针应保留（不拆散 tool_calls/tool_call_id）");
        assertTrue(wire.contains("LATEST_MATCH_RESULT"), "最新一轮工具结果保持完整");
        assertTrue(fitted.selection().selected().stream()
                .anyMatch(e -> e.reasons().contains("micro_compacted_tool_result")));
    }

    @Test
    void groupPlanClipsOversizedLatestToolEvenWithoutArchiveStore() {
        var target = new ModelTarget("https://api.openai.com/v1", "k", "gpt-4o");
        ContextFragment sys = ContextFragment.system(Layer.INSTRUCTION, "group_system", Trust.INSTRUCTION, "group");
        ContextFragment input = new ContextFragment(Layer.TASK, "group_input", Trust.TRANSCRIPT,
                List.of(), List.of(om.createObjectNode().put("role", "user").put("content", "请查日志")));
        ObjectNode body = om.createObjectNode().put("model", "gpt-4o");
        var plan = ContextPlan.group(body, List.of(sys, input),
                new ContextPlan.Scope("g1", "a1", null), 4200, 1000, target);
        ArrayNode msgs = (ArrayNode) plan.body().path("messages");
        ObjectNode a0 = msgs.addObject().put("role", "assistant");
        a0.putArray("tool_calls").addObject().put("id", "tc-1")
                .putObject("function").put("name", "run_command").put("arguments", "{}");
        msgs.addObject().put("role", "tool").put("tool_call_id", "tc-1")
                .put("content", "LOG_LINE ".repeat(1500));

        // 群聊不提供 task_artifact archive（回调返回 null），仍须安全截断而非抛 400
        var fitted = assertDoesNotThrow(() -> plan.fit(plan.body()));
        String wire = fitted.body().toString();
        assertTrue(wire.contains("tc-1") && wire.contains("工具输出超出剩余预算已截断"));
    }

    @Test
    void readContextSourceSupportsPatternGrepAndLineRanges() throws Exception {
        try (var db = new DbFixture()) {
            long now = System.currentTimeMillis();
            db.jdbc.update("INSERT INTO hub_session(id, title, mode, agent_id, created_at, updated_at) VALUES('s-grep','t','ai','builtin',?,?)", now, now);
            db.jdbc.update("INSERT INTO chat_message(id, session_id, role, content, created_at) VALUES(10,'s-grep','user','hello',?)", now);
            db.jdbc.update("INSERT INTO task(id, kind, status, session_id, agent_id, created_at, updated_at) VALUES(20,'session','running','s-grep','builtin',?,?)", now, now);
            db.jdbc.update("INSERT INTO chat_turn(id, session_id, trigger_message_id, trigger_source, task_id, created_at, updated_at) VALUES(30,'s-grep',10,'USER_INPUT',20,?,?)", now, now);

            var sources = new ChatContextSources(db.jdbc, om);
            String payload = "line one info\nline two ERROR: timeout on db\nline three ok\nline four error: retry failed";
            String ref = sources.archiveToolResult("s-grep", "builtin", null, 20L, "run_command", payload);
            assertNotNull(ref);

            ObjectNode grepCall = om.createObjectNode();
            grepCall.putObject("function").put("name", ChatContextSources.TOOL_NAME)
                    .put("arguments", om.writeValueAsString(java.util.Map.of(
                            "action", "read", "source", ref, "pattern", "error")));
            JsonNode grepResp = om.readTree(sources.run("s-grep", "builtin", null, grepCall));
            assertEquals("ok", grepResp.path("status").asText());
            assertEquals(2, grepResp.path("matched_lines").asInt());
            assertTrue(grepResp.path("content").asText().contains("L2: line two ERROR: timeout on db"));
            assertTrue(grepResp.path("content").asText().contains("L4: line four error: retry failed"));

            ObjectNode lineCall = om.createObjectNode();
            lineCall.putObject("function").put("name", ChatContextSources.TOOL_NAME)
                    .put("arguments", om.writeValueAsString(java.util.Map.of(
                            "action", "read", "source", ref, "start_line", 2, "end_line", 3)));
            JsonNode lineResp = om.readTree(sources.run("s-grep", "builtin", null, lineCall));
            assertEquals("ok", lineResp.path("status").asText());
            assertEquals(2, lineResp.path("start_line").asInt());
            assertEquals(3, lineResp.path("end_line").asInt());
            assertEquals(4, lineResp.path("next_start_line").asInt());
            assertTrue(lineResp.path("content").asText().contains("L2:") && lineResp.path("content").asText().contains("L3:"));
        }
    }

    @Test
    void anthropicBreakpointThreeStaysAnchoredOnHistoricalAssistantAcrossLiveToolRounds() {
        var anthropic = new ModelTarget("https://api.anthropic.com/v1", "k", "claude-sonnet-4-6",
                ModelApiFormat.ANTHROPIC_MESSAGES, 8192);
        ObjectNode req = om.createObjectNode().put("model", "claude-sonnet-4-6");
        ArrayNode msgs = req.putArray("messages");
        msgs.addObject().put("role", "system").put("content", "static system");
        msgs.addObject().put("role", "user").put("content", "第一轮问题");
        msgs.addObject().put("role", "assistant").put("content", "第一轮历史结论");
        msgs.addObject().put("role", "user").put("content", "第二轮任务");
        ObjectNode liveCall = msgs.addObject().put("role", "assistant").put("content", "查一下");
        liveCall.putArray("tool_calls").addObject().put("id", "tc-live")
                .putObject("function").put("name", "inspect").put("arguments", "{}");
        msgs.addObject().put("role", "tool").put("tool_call_id", "tc-live").put("content", "tool output");

        ObjectNode wire = AnthropicMessagesRequest.body(req, anthropic);
        ArrayNode outMsgs = (ArrayNode) wire.path("messages");
        // index 1 是历史 assistant("第一轮历史结论")，必须在工具轮中持续锚定 BP#3，而不是漂移到 liveCall(index 3)
        assertTrue(outMsgs.get(1).path("content").get(0).has("cache_control"),
                "Breakpoint #3 应稳定锚定在历史 assistant 边界上");
        assertFalse(outMsgs.get(3).path("content").get(outMsgs.get(3).path("content").size() - 1).has("cache_control"),
                "活跃工具轮的 assistant 不应抢走历史缓存断点");
        assertTrue(outMsgs.get(outMsgs.size() - 1).path("content").get(0).has("cache_control"),
                "Breakpoint #4 应在尾部最新消息上");
    }

    @Test
    void calibratedEstimatorBucketsByProtocolAndIgnoresAnthropicNativeContentAndImages() {
        CalibratedTokenEstimator.resetForTest();
        try {
            CalibratedTokenEstimator.observe("anthropic", "claude-sonnet", "anthropic:tools", 1000, 1500);
            CalibratedTokenEstimator.observe("anthropic", "claude-sonnet", "openai", 1000, 800);
            assertTrue(CalibratedTokenEstimator.ratio("anthropic", "claude-sonnet", "anthropic:tools") > 1.3d);
            assertTrue(CalibratedTokenEstimator.ratio("anthropic", "claude-sonnet", "openai") < 0.9d);

            ObjectNode msg = om.createObjectNode().put("role", "assistant").put("content", "ok");
            long baseline = CalibratedTokenEstimator.estimateRaw(msg);
            ObjectNode nativeContent = msg.putObject("_anthropic_content");
            nativeContent.put("model", "claude-sonnet");
            nativeContent.putArray("content").addObject()
                    .put("type", "thinking").put("thinking", "重复思考".repeat(500))
                    .put("signature", "SIG".repeat(1000));
            assertEquals(baseline, CalibratedTokenEstimator.estimateRaw(msg),
                    "_anthropic_content 与 signature 不应造成 2-3x 虚高 token 估算");

            ObjectNode vision = om.createObjectNode();
            vision.putArray("content").addObject().put("type", "image")
                    .putObject("source").put("type", "base64").put("data", "abc");
            assertTrue(CalibratedTokenEstimator.containsImage(vision));
        } finally {
            CalibratedTokenEstimator.resetForTest();
        }
    }

    @Test
    void windowGuardBreaksNonConvergentCompactionLoopAndPreservesMultipleReminders() {
        ObjectNode body = om.createObjectNode().put("model", "m");
        ArrayNode msgs = body.putArray("messages");
        msgs.addObject().put("role", "system").put("content", "sys");
        msgs.addObject().put("role", "user").put("content", "<context-reminder source=\"memory\" trust=\"data\">M1</context-reminder>");
        msgs.addObject().put("role", "user").put("content", "<context-reminder source=\"evolution\" trust=\"data\">E1</context-reminder>");
        msgs.addObject().put("role", "user").put("content", "主目标：重构任务");
        for (int i = 0; i < 12; i++) {
            msgs.addObject().put("role", i % 2 == 0 ? "assistant" : "user").put("content", "超长轮次内容".repeat(250));
        }
        var guard = new ContextWindowManager.WindowGuard();
        var first = guard.admit(om, body, 3500, 1000, null, null);
        assertTrue(first.compacted());
        String prefix = msgs.get(1).path("content").asText();
        assertTrue(prefix.contains("M1") && prefix.contains("E1"), "多条 <context-reminder> 不得被互相覆盖丢失");

        // 模拟压缩后依然无法收敛：连续触发达到熔断阈值后不再重复压缩，直接返回 overflow=true
        msgs.addObject().put("role", "assistant").put("content", "大段输出".repeat(900));
        msgs.addObject().put("role", "user").put("content", "继续".repeat(900));
        guard.admit(om, body, 3500, 1000, null, null);
        var tripped = guard.admit(om, body, 3500, 1000, null, null);
        assertFalse(tripped.compacted(), "连续不收敛压缩触发熔断器，停止无意义重复压缩");
        assertTrue(tripped.overflow());
    }

    @Test
    void toolBatchExecutorPartitionsMixedBatchesIntoConcurrentReadsAndSerialWriteBarrier() {
        List<JsonNode> calls = new ArrayList<>();
        for (String name : List.of("read_a", "read_b", "write_c", "read_d")) {
            ObjectNode c = om.createObjectNode();
            c.putObject("function").put("name", name);
            calls.add(c);
        }
        CountDownLatch twoReadsOverlap = new CountDownLatch(2);
        List<String> order = new CopyOnWriteArrayList<>();
        AtomicInteger concurrentProof = new AtomicInteger();

        List<String> results = ToolBatchExecutor.run(calls, name -> name.startsWith("read_"), call -> {
            String name = call.path("function").path("name").asText();
            if ("read_a".equals(name) || "read_b".equals(name)) {
                twoReadsOverlap.countDown();
                try {
                    if (twoReadsOverlap.await(2, TimeUnit.SECONDS)) {
                        concurrentProof.incrementAndGet();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            order.add(name);
            return "ok:" + name;
        });

        assertEquals(List.of("ok:read_a", "ok:read_b", "ok:write_c", "ok:read_d"), results);
        assertEquals(2, concurrentProof.get(), "混合批中的连续只读前缀必须并行执行");
        assertEquals("write_c", order.get(2), "写工具必须作为串行屏障在只读段之后执行");
        assertEquals("read_d", order.get(3), "屏障之后的只读工具在写完成后执行");
    }

    @Test
    void heartbeatContextBuilderKeepsTriggerPromptAndPersonaWhenMemoryInjects() {
        ContextProvider fakeMemory = new ContextProvider() {
            @Override public boolean dynamicTail() { return true; }
            @Override public String systemSuffix(ContextRequest req) {
                return "<rukksh-memory>已知用户偏好简洁回复</rukksh-memory>";
            }
        };
        var builder = new ContextBuilder(om, List.of(fakeMemory));
        var hbBuilder = new HeartbeatContextBuilder(builder);
        var prompts = mock(AgentPromptService.class);
        when(prompts.builtinSystem(null)).thenReturn("你是 Rukksh，拥有独立思考与自我迭代能力的个人伙伴。");
        ReflectionTestUtils.setField(hbBuilder, "agentPrompts", prompts);

        var built = hbBuilder.build("心跳职责说明", AgentDirectory.BUILTIN_ID);
        String sys = built.messages().get(0).path("content").asText();
        assertTrue(sys.contains("你是 Rukksh"), "心跳主会话应注入 Agent 自身核心人格");
        assertTrue(sys.contains("心跳职责说明"));
        assertTrue(built.json().contains("开始本轮心跳巡检"),
                "开启记忆注入时绝不能把 <context-reminder> 误当成对话触发词而吞掉心跳巡检指令");
    }

    // ==================== Pillar 2: Memory Engine v8 ====================

    @Test
    void memoryExtractorDoesNotDropHighCosineNumericUpdateAndResolvesPreferenceConflict() throws Exception {
        try (var db = new DbFixture()) {
            var graph = new MemoryGraphStore(db.jdbc);
            var revisions = new MemoryRevisionStore(db.jdbc);
            var items = new MemoryItemStore(db.jdbc, revisions, graph);
            var vectors = new MemoryItemEmbeddingStore(db.jdbc);
            var candidates = new MemoryCandidateStore(db.jdbc);
            var revocations = new MemoryRevocationStore(db.jdbc);
            var retractions = new MemoryRetractionStore(db.jdbc, items, candidates);
            ReflectionTestUtils.setField(retractions, "graph", graph);
            var embWriter = mock(MemoryItemEmbeddingWriter.class);
            var profiles = new UserProfileService(candidates, revocations, items, embWriter);

            var settings = mock(SettingsService.class);
            when(settings.chatModel()).thenReturn(new ModelTarget("local", "k", "stub"));
            var embClient = mock(EmbeddingClient.class);
            when(embClient.configured()).thenReturn(true);
            when(embClient.model()).thenReturn("stub-emb");
            // 故意让新旧向量余弦高达 0.999（过去 >=0.92 会静默 NOOP 吞掉端口更正！）
            when(embClient.embed(anyString())).thenReturn(Optional.of(new float[]{1f, 0.01f}));

            var llm = mock(OpenAiChatClient.class);
            var scope = MemoryExec.chat("builtin", "proj-1", "s1", null, "t1", MemoryIdentity.REAL);

            long oldPortId = MemoryScopeCtx.run(scope, () -> items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "proj-1", "s1", null, "builtin"),
                    new MemoryItemStore.Governance("builtin", "inferred", "explicit", "normal", MemoryIdentity.REAL),
                    "fact", "服务端口", "服务端口是 8080", 0.9, "auto", null, "[]"));
            vectors.save(oldPortId, "stub-emb", new float[]{1f, 0f});

            long oldPrefId = profiles.learnPreference(scope, "编辑器", "偏好使用 Vim",
                    MemoryEvidence.userQuote(
                            MemoryEvidence.userInput(1L, "我平时用 Vim", System.currentTimeMillis()), "我平时用 Vim"),
                    null);

            when(llm.chat(any(), anyList(), eq("memory-extract"))).thenReturn(
                    new OpenAiChatClient.Completion("""
                            [
                              {"scope":"fact","title":"服务端口","body":"服务端口是 8081","confidence":0.95,"evidence_quote":"服务端口改成 8081 了"},
                              {"scope":"profile","title":"编辑器","body":"不要用 Vim，改用 VSCode","confidence":0.95,"evidence_quote":"不要用 Vim，改用 VSCode"}
                            ]
                            """, null, null));
            when(llm.chat(any(), anyList(), eq("memory-consolidate"))).thenAnswer(inv -> {
                List<OpenAiChatClient.ChatMessage> msgs = inv.getArgument(1);
                String u = msgs.get(1).content();
                long tid = u.contains("8081") ? oldPortId : oldPrefId;
                return new OpenAiChatClient.Completion(
                        "{\"action\":\"SUPERSEDE\",\"target_id\":" + tid + ",\"merged_body\":null}", null, null);
            });

            var extractor = new MemoryExtractor(new MemoryProps(), settings, llm, om, items, embWriter,
                    profiles, revocations, retractions);
            extractor.setSemanticMatcher(vectors, embClient);

            long now = System.currentTimeMillis();
            String refs = MemoryEvidence.userInput(2L, "服务端口改成 8081 了，另外不要用 Vim，改用 VSCode", now);
            assertTrue(extractor.extractConversationAsync(scope, "服务端口改成 8081 了，另外不要用 Vim，改用 VSCode",
                    false, refs).join());

            assertEquals("superseded", items.findById(oldPortId).orElseThrow().status(),
                    "高余弦（0.999）的数值更正不得被快速 NOOP 吞掉，必须进入裁决取代旧事实");
            assertEquals("active", items.findById(oldPrefId).orElseThrow().status(),
                    "项目中的局部决定不能改写全局用户画像");
            assertTrue(items.visible(scope,null,20).stream().anyMatch(it -> "L2".equals(it.layer()) && it.body().contains("VSCode")));
            assertFalse(items.visible(MemoryExec.chat("builtin","proj-1","other",null,false),null,20)
                    .stream().anyMatch(it -> it.body().contains("VSCode")));

            // 验证 manual USER 画像受保护：个人模式下 Agent 也不得改写人工画像
            long manualProfileId = MemoryScopeCtx.run(MemoryExec.system("owner"), () -> items.insert(
                    new MemoryItemStore.Ownership(null, "USER", "USER_PROFILE", "L1", null, null, null, null),
                    new MemoryItemStore.Governance(null, "real", "explicit", "long", MemoryIdentity.REAL),
                    "profile", "过敏源", "对花生过敏", 1.0, "manual", null, "[]"));
            assertFalse(MemoryEditService.canEdit(scope, items.findById(manualProfileId).orElseThrow(), true),
                    "个人模式下 Agent 绝不可越权改写或遗忘用户手工确认的正式画像");
        }
    }

    @Test
    void unifiedGraphEpisodeRecallWorksWhenLegacyStoreDisabledAndRespectsAuthAndTime() throws Exception {
        try (var db = new DbFixture()) {
            var graph = new MemoryGraphStore(db.jdbc);
            var eventStore = new MemoryEventStore(db.jdbc);
            var embStore = new MemoryEventEmbeddingStore(db.jdbc);
            var writer = new MemoryWriter(eventStore, mock(cc.ginpika.rukksh.ai.memory.MemoryEmbeddingWriter.class));
            var props = new MemoryProps();
            props.setLegacyEventStore(false);
            ReflectionTestUtils.setField(writer, "graph", graph);
            ReflectionTestUtils.setField(writer, "memoryProps", props);

            var s1 = MemoryExec.chat("builtin", "p1", "sess-1", null, "t1", MemoryIdentity.REAL);
            var s2 = MemoryExec.chat("builtin", "p1", "sess-2", null, "t2", MemoryIdentity.REAL);
            var fiction = MemoryExec.chat("builtin", "p1", "sess-1", null, "t3", MemoryIdentity.FICTION);

            writer.onChatMessage(s1, 101L, "user", "架构讨论", "我们决定启用 SQLite WAL 模式");
            writer.onChatMessage(s2, 102L, "user", "其他会话", "私有会话机密");
            writer.onChatMessage(fiction, 103L, "user", "剧情", "魔法师在酒馆喝麦酒");

            // 确认旧表未写，但统一事件模式能从 graph_episode 精准召回且严格隔离其他会话与虚构上下文
            assertEquals(0, db.jdbc.queryForObject("SELECT COUNT(*) FROM memory_event", Integer.class));
            var emb = mock(EmbeddingClient.class);
            when(emb.configured()).thenReturn(false);
            var recall = new MemoryRecall(eventStore, embStore, emb);
            recall.setGraph(graph);

            var hits = recall.recall(s1, "SQLite WAL", null, null, null, null, 10);
            assertEquals(1, hits.size());
            assertTrue(hits.getFirst().event().payload().contains("SQLite WAL"));
            assertTrue(recall.recall(s1, "私有会话机密", null, null, null, null, 10).stream()
                    .noneMatch(h -> h.event().payload().contains("私有会话机密")));
            assertTrue(recall.recall(s1, "魔法师", null, null, null, null, 10).stream()
                    .noneMatch(h -> h.event().payload().contains("魔法师")));

            // 扩展相对时间解析：上周 / 3天前 / 去年
            ZoneId tz = ZoneId.of("Asia/Shanghai");
            long anchor = LocalDate.of(2026, 12, 13).atTime(10, 0).atZone(tz).toInstant().toEpochMilli();
            String refs = MemoryTime.anchor(MemoryEvidence.userInput(1L, "上周和3天前以及去年都讨论过这个", anchor), "Asia/Shanghai");
            ObjectNode tWeek = om.createObjectNode().put("kind", "event").put("source_ref", "chat_message:1").put("expression", "上周");
            var weekFrame = MemoryTime.extract(tWeek, refs, "上周讨论过", "episode");
            assertNotNull(weekFrame.start());
            assertEquals(LocalDate.of(2026, 11, 30), Instant.ofEpochMilli(weekFrame.start()).atZone(tz).toLocalDate());

            ObjectNode tAgo = om.createObjectNode().put("kind", "event").put("source_ref", "chat_message:1").put("expression", "3天前");
            var agoFrame = MemoryTime.extract(tAgo, refs, "3天前讨论过", "episode");
            assertEquals(LocalDate.of(2026, 12, 10), Instant.ofEpochMilli(agoFrame.start()).atZone(tz).toLocalDate());

            // 个人记忆体检与 active() 严格隔离 owner=KNOWLEDGE
            var items = new MemoryItemStore(db.jdbc, new MemoryRevisionStore(db.jdbc), graph);
            MemoryScopeCtx.run(MemoryExec.system("owner"), () -> items.insert(
                    new MemoryItemStore.Ownership(null, "KNOWLEDGE", "KNOWLEDGE", "L1", null, null, null, null),
                    new MemoryItemStore.Governance(null, "real", "explicit", "long", MemoryIdentity.REAL),
                    "knowledge", "KG边", "A 依赖 B", 1.0, "manual", null, "[]"));
            assertTrue(items.active(50).isEmpty(), "active() 不得把文档 KG 混进个人记忆巩固扫描");
            var health = new MemoryHealthService(items, new MemoryWorkStore(db.jdbc), new MemoryCandidateStore(db.jdbc)).report();
            assertTrue(health.crowding().domains().isEmpty(), "个人记忆体检不得统计 owner=KNOWLEDGE");
        }
    }

    // ==================== Pillar 3: Silicon Life & Closed-Loop Self-Evolution ====================

    @Test
    void closedLoopSelfEvolutionCapturesSignalsPromotesValidatedLessonsAndEnforcesFictionFirewall() throws Exception {
        try (var db = new DbFixture()) {
            var evolution = new CognitiveEvolutionStore(db.jdbc);
            var handoffs = new MemoryHandoffStore(db.jdbc);
            var realScope = MemoryExec.chat("builtin", "proj-agi", "s-agi", 99L, "t-1", MemoryIdentity.REAL);
            var fictionScope = MemoryExec.chat("builtin", "proj-rp", "s-rp", 100L, "t-2", MemoryIdentity.FICTION);

            // 1) 虚构场景禁止污染现实自我演化经验
            assertNull(evolution.recordLesson(fictionScope, CognitiveEvolutionStore.KIND_PLAYBOOK,
                    "战斗", "先放火球术", null, "[]"));

            // 2) reflect_and_learn 工具写入 hypothesis → 实证 helped×2 自动晋升 validated；harmed×2 自动淘汰 retired
            var memToolExec = new MemoryToolExecutor(null, null, null, null, null, null, null, null, new MemoryProps(), om);
            memToolExec.setEvolution(evolution);

            String recOut = MemoryScopeCtx.run(realScope, () -> memToolExec.run(ReflectLearnTool.NAME,
                    om.createObjectNode()
                            .put("action", "record_lesson")
                            .put("kind", "playbook")
                            .put("trigger_hint", "sqlite,pragma,hikari")
                            .put("principle", "修改 SQLite PRAGMA 时必须验证连接池每条连接均生效，而非依赖多语句 connection-init-sql")
                            .put("verification_hint", "运行连接池集成测试验证 PRAGMA foreign_keys=1")));
            assertTrue(recOut.contains("lesson="));
            long lessonId = evolution.listActive("builtin", "proj-agi", 10).getFirst().id();
            assertEquals(CognitiveEvolutionStore.STATUS_HYPOTHESIS, evolution.findById(lessonId).orElseThrow().status());

            // 单一任务只能贡献一票，晋升需独立人工确认
            MemoryScopeCtx.run(realScope, () -> memToolExec.run(ReflectLearnTool.NAME,
                    om.createObjectNode().put("action", "feedback").put("lesson_id", lessonId).put("outcome", "helped")));
            MemoryScopeCtx.run(realScope, () -> memToolExec.run(ReflectLearnTool.NAME,
                    om.createObjectNode().put("action", "feedback").put("lesson_id", lessonId).put("outcome", "helped")));
            assertEquals(1, evolution.findById(lessonId).orElseThrow().helpedCount());
            assertEquals(CognitiveEvolutionStore.STATUS_HYPOTHESIS, evolution.findById(lessonId).orElseThrow().status());
            assertTrue(evolution.review("builtin",lessonId,"approve","已复核连接池测试"));
            assertEquals(CognitiveEvolutionStore.STATUS_VALIDATED, evolution.findById(lessonId).orElseThrow().status());

            // 模型自评后由人工停用错误假设
            long badId = evolution.recordLesson(realScope, CognitiveEvolutionStore.KIND_ANTI_PATTERN,
                    "deploy", "跳过测试直接发版", null, MemoryEvidence.ref("chat_message", 501L, "skip", System.currentTimeMillis()));
            evolution.recordFeedback(realScope, badId, false);
            assertTrue(evolution.review("builtin",badId,"retire","不符合发版流程"));
            assertEquals(CognitiveEvolutionStore.STATUS_RETIRED, evolution.findById(badId).orElseThrow().status());

            // 3) ToolExecutionRecorder 精准捕获软失败（字符串错误）+ 失败后自愈恢复信号
            var toolStore = new ToolExecutionStore(db.jdbc);
            var recorder = new ToolExecutionRecorder(toolStore, mock(RuntimeEventBus.class));
            recorder.setEvolution(evolution);
            ObjectNode call = om.createObjectNode();
            call.putObject("function").put("name", "run_command").put("arguments", "{\"cmd\":\"bad\"}");
            MemoryScopeCtx.run(realScope, () -> {
                for (int i = 0; i < 3; i++) {
                    recorder.record("s-agi", "99", "b1", call, () -> "{\"status\":\"FAILED\",\"error\":\"permission denied\"}");
                }
                recorder.record("s-agi", "99", "b2", call, () -> "{\"status\":\"DONE\",\"output\":\"ok\"}");
                return null;
            });
            long failedExecs = db.jdbc.queryForObject(
                    "SELECT COUNT(*) FROM tool_execution WHERE status = 'failed'", Long.class);
            assertEquals(3L, failedExecs, "工具返回 JSON FAILED 必须记录为 failed 而非 done");
            assertTrue(evolution.pending("builtin","proj-agi",10).isEmpty());
            assertEquals(1, db.jdbc.queryForObject("SELECT COUNT(*) FROM cognitive_signal WHERE signal_type='tool_recovery'",Integer.class));
            assertEquals(0, evolution.sleepEvolve(System.currentTimeMillis()).immuneLessons());

            // 5) EvolutionContextProvider 按触发词动态注入经验 + 待处理交接（并严格拦截 FICTION）
            var items = new MemoryItemStore(db.jdbc, new MemoryRevisionStore(db.jdbc));
            long claimId = MemoryScopeCtx.run(realScope, () -> items.insertPersonal(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L1", "proj-agi", null, null, null),
                    new MemoryItemStore.Governance("builtin", "inferred", "explicit", "normal", MemoryIdentity.REAL),
                    "decision", "连接池方案", "使用单连接池校验", 0.9, "auto", null, "[]"));
            var offered = new cc.ginpika.rukksh.ai.memory.store.MemoryShareStore(db.jdbc);
            long grant = offered.publish(claimId,"PROJECT","builtin","proj-agi","agent","builtin","请复核");
            handoffs.offer(claimId, "agent", "builtin", "请复核 SQLite 连接池配置");
            var provider = new EvolutionContextProvider(evolution, handoffs, new ContextProps(), new MemoryProps());
            var chatReq = new ContextRequest("m", "sys", "s-agi", "builtin", "proj-agi", null,
                    false, "帮我检查 sqlite pragma 和 hikari 连接池", 4000, null,
                    ContextRequest.Surface.CHAT, MemoryIdentity.REAL, false, false);
            var frags = provider.fragments(chatReq);
            assertEquals(1, frags.size());
            String reminderText = frags.getFirst().messages().getFirst().path("content").asText();
            assertTrue(reminderText.contains("SQLite PRAGMA") && reminderText.contains("已验证"));
            assertTrue(reminderText.contains("待处理交接提醒") && reminderText.contains("请复核 SQLite 连接池配置"));

            assertTrue(handoffs.forHeartbeat("builtin",false).isEmpty(),"项目交接不得唤醒全局心跳");
            assertEquals("lesson:" + lessonId, frags.getFirst().refs().getFirst().value());
            offered.revoke(grant);
            assertFalse(provider.systemSuffix(chatReq).contains("请复核 SQLite 连接池配置"));

            var fictionReq = new ContextRequest("m", "sys", "s-rp", "builtin", "proj-rp", null,
                    false, "sqlite pragma", 4000, null,
                    ContextRequest.Surface.CHAT, MemoryIdentity.FICTION, false, false);
            assertTrue(provider.fragments(fictionReq).isEmpty(), "虚构场景不得注入现实自我演化经验");

            // 6) 回退撤回依赖被丢弃消息的经验假设
            long rewoundId = evolution.recordLesson(realScope, CognitiveEvolutionStore.KIND_SELF_INSIGHT,
                    "style", "临时尝试的风格", null, MemoryEvidence.ref("chat_message", 777L, "x", System.currentTimeMillis()));
            assertEquals(1, evolution.retractBySources(List.of("chat_message:777")));
            assertEquals(CognitiveEvolutionStore.STATUS_RETIRED, evolution.findById(rewoundId).orElseThrow().status());

            // 7) AgentAnchorService 在 anchor_id=null 时合成活态自我认知画像（告别「尚未建立图谱人格锚点」）
            var agentStore = new AgentStore(db.jdbc);
            db.jdbc.update("INSERT INTO agent(id, name, builtin, sort, role, created_at, updated_at) VALUES('builtin','rukksh',1,0,'个人AI伙伴',1,1)");
            var anchorSvc = new AgentAnchorService(agentStore, mock(GraphStore.class), mock(ChunkStore.class));
            ReflectionTestUtils.setField(anchorSvc, "evolution", evolution);
            String selfText = MemoryScopeCtx.run(realScope, () -> anchorSvc.text("builtin"));
            assertTrue(selfText.contains("rukksh") && selfText.contains("已沉淀的工作原则与经验"),
                    "read_my_anchor 即使未绑图谱节点也应返回活态自我画像与已沉淀原则");
        }
    }
}
