package cc.ginpika.rukksh;

import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.context.MemoryProvider;
import cc.ginpika.rukksh.agent.group.GroupSessionStore;
import cc.ginpika.rukksh.agent.runtime.AgentRunner;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.agent.runtime.ChangeSetStore;
import cc.ginpika.rukksh.agent.runtime.ExecStore;
import cc.ginpika.rukksh.agent.runtime.TaskCheckpointService;
import cc.ginpika.rukksh.agent.runtime.TaskRecovery;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionStore;
import cc.ginpika.rukksh.agent.runtime.WorkingSetRestorer;
import cc.ginpika.rukksh.ai.computer.browser.BrowserUrls;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.ToolValidator;
import cc.ginpika.rukksh.ai.core.util.QueryTerms;
import cc.ginpika.rukksh.ai.knowledge.recall.RagRecallRecorder;
import cc.ginpika.rukksh.ai.knowledge.retrieval.EntityEnricher;
import cc.ginpika.rukksh.ai.knowledge.retrieval.KeywordRecaller;
import cc.ginpika.rukksh.ai.knowledge.store.ChunkStore;
import cc.ginpika.rukksh.ai.knowledge.store.GraphStore;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryEditService;
import cc.ginpika.rukksh.ai.memory.MemoryEvidence;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemorySnapshot;
import cc.ginpika.rukksh.ai.memory.MemorySnapshotBuilder;
import cc.ginpika.rukksh.ai.memory.MemoryVocabulary;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.ai.memory.WorkingSetService;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemEmbeddingStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import cc.ginpika.rukksh.ai.memory.store.MemorySnapshotStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.ai.runtime.CalibratedTokenEstimator;
import cc.ginpika.rukksh.ai.runtime.ContextWindowManager;
import cc.ginpika.rukksh.ai.runtime.ToolOutputSpill;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.DeepSeekWebSettings;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.config.store.DeepSeekWebStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.stats.TokenUsageService;
import cc.ginpika.rukksh.stats.store.TokenUsageStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 第三轮全面架构重构综合回归测试：
 * <ul>
 *   <li>Document KG 与个人记忆物理隔离、清空个人记忆绝不误删知识图谱；</li>
 *   <li>Memory v7 诚实审计、个人模式自编辑、USER 画像预算封顶、访问强化与指令分层；</li>
 *   <li>Context Engine v3 多模态安全窗口、在线 EWMA Token 校准、Anthropic 缓存写入 1.25× 计费；</li>
 *   <li>Coding 运行时反哺主线（截断自动续接、超长工具输出落盘、派生态 CallControl 取消、重试重置、结构化 Checkpoint 与崩溃恢复）；</li>
 *   <li>群聊独立 routing_mode 列与标准 JSON 证据、单人 SSO 门禁、防 SSRF/密钥转发及中文短词 + 2-hop 实体 RAG。</li>
 * </ul>
 */
class RoundThreeArchitectureTest {

    private final ObjectMapper om = new ObjectMapper();

    private record DbFixture(SingleConnectionDataSource ds, JdbcTemplate jdbc) implements AutoCloseable {
        static DbFixture create() throws Exception {
            Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
            SingleConnectionDataSource ds = new SingleConnectionDataSource(conn, true);
            new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
            return new DbFixture(ds, new JdbcTemplate(ds));
        }

        @Override
        public void close() {
            ds.destroy();
        }
    }

    @Test
    void kgAndPersonalMemoryArePhysicallyIsolatedAndClearMemoryPreservesKg() throws Exception {
        try (var db = DbFixture.create()) {
            var graph = new GraphStore(db.jdbc(), om);
            var items = new MemoryItemStore(db.jdbc(), new MemoryRevisionStore(db.jdbc()));

            // 写入文档知识图谱实体与关系（无 MemoryScopeCtx → namespace='knowledge'）
            String e1 = graph.upsertEntity("System", List.of(), "Rukksh", List.of("鲁克什"), "本地优先伙伴", null);
            String e2 = graph.upsertEntity("Database", List.of(), "SQLite", List.of(), "嵌入式存储", null);
            graph.upsertRelation(e1, "USES", e2, null);

            // 知识图谱实体不再向 graph_claim 写入原始 JSON 元数据镜像
            Integer kgMetadataClaims = db.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM graph_claim WHERE owner = 'KNOWLEDGE' AND source_kind = 'graph_metadata'",
                    Integer.class);
            assertEquals(0, kgMetadataClaims, "Document KG 实体不得向 graph_claim 写入 JSON 元数据镜像");

            // 写入个人记忆并确认个人可见召回看不到 KG 实体或关系
            var exec = MemoryExec.chat("builtin", null, "s1", null, "turn-1", MemoryIdentity.REAL);
            long prefId = MemoryScopeCtx.run(exec, () -> items.insertPersonal(
                    new MemoryItemStore.Ownership(null, MemoryVocabulary.OWNER_USER, MemoryVocabulary.DOMAIN_USER_PROFILE,
                            MemoryVocabulary.LAYER_L1, null, null, null, null),
                    new MemoryItemStore.Governance("builtin", MemoryVocabulary.SRC_INFERRED, MemoryVocabulary.EVIDENCE_EXPLICIT,
                            MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.REAL),
                    "preference", "咖啡偏好", "只喝黑咖啡", 0.9, "chat", null, "[]"));
            assertTrue(prefId > 0);
            var visible = items.visible(exec, null, 20);
            assertEquals(1, visible.size());
            assertEquals("咖啡偏好", visible.getFirst().title());

            // 清空个人记忆（preserveProjectDocs=true）必须完整保留 Document KG 实体与关系！
            items.clearAll(true);
            assertTrue(items.visible(exec, null, 20).isEmpty());
            assertFalse(graph.lookup(List.of("Rukksh"), 5).isEmpty(), "清空个人记忆绝不能误删文档知识图谱实体");
            assertFalse(graph.neighborsOf(Set.of(e1)).isEmpty(), "清空个人记忆绝不能误删文档知识图谱关系");
        }
    }

    @Test
    void personalMemoryInsertRecordsHonestAgentActorAndAllowsSelfEditing() throws Exception {
        try (var db = DbFixture.create()) {
            var items = new MemoryItemStore(db.jdbc(), new MemoryRevisionStore(db.jdbc()));
            var exec = MemoryExec.chat("builtin", "proj-1", "s1", null, "turn-42", MemoryIdentity.REAL);

            long prefId = MemoryScopeCtx.run(exec, () -> items.insertPersonal(
                    new MemoryItemStore.Ownership(null, MemoryVocabulary.OWNER_USER, MemoryVocabulary.DOMAIN_USER_PROFILE,
                            MemoryVocabulary.LAYER_L1, null, null, null, null),
                    new MemoryItemStore.Governance("builtin", MemoryVocabulary.SRC_INFERRED, MemoryVocabulary.EVIDENCE_EXPLICIT,
                            MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.REAL),
                    "preference", "语言偏好", "偏好中文回复", 0.92, "auto", null, "[]"));
            long projId = MemoryScopeCtx.run(exec, () -> items.insertPersonal(
                    new MemoryItemStore.Ownership(null, MemoryVocabulary.OWNER_PROJECT, MemoryVocabulary.DOMAIN_PROJECT,
                            MemoryVocabulary.LAYER_L1, "proj-1", null, null, null),
                    new MemoryItemStore.Governance("builtin", MemoryVocabulary.SRC_INFERRED, MemoryVocabulary.EVIDENCE_EXPLICIT,
                            MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.REAL),
                    "decision", "数据库选型", "采用 SQLite WAL", 0.9, "auto", null, "[]"));

            // 审计表必须诚实记为 AGENT + turn-42，不得假冒 SYSTEM/HUMAN
            var rev = db.jdbc().queryForMap(
                    "SELECT actor_kind, turn_id FROM memory_revision WHERE item_id = ? ORDER BY id DESC LIMIT 1", prefId);
            assertEquals("AGENT", rev.get("actor_kind"));
            assertEquals("turn-42", rev.get("turn_id"));

            // 个人模式下 Agent 可以响应用户要求更新自己的 USER 画像和 PROJECT×L1 结论
            var prefRow = items.findById(prefId).orElseThrow();
            var projRow = items.findById(projId).orElseThrow();
            assertTrue(MemoryEditService.canEdit(exec, prefRow, true));
            assertTrue(MemoryEditService.canEdit(exec, projRow, true));
            // 严格企业治理模式（personalMode=false）仍然拦截 Agent 直接改 USER 画像
            assertFalse(MemoryEditService.canEdit(exec, prefRow, false));
        }
    }

    @Test
    void memorySnapshotCapsNonDirectiveUserProfileAndTracksAccessEvolution() throws Exception {
        try (var db = DbFixture.create()) {
            var items = new MemoryItemStore(db.jdbc(), new MemoryRevisionStore(db.jdbc()));
            var works = new MemoryWorkStore(db.jdbc());
            var snaps = new MemorySnapshotStore(db.jdbc());
            var embStore = new MemoryItemEmbeddingStore(db.jdbc());
            var props = new MemoryProps();
            props.getBudget().setTotal(400);
            var recall = new MemoryItemRecall(items, embStore, mock(cc.ginpika.rukksh.ai.llm.EmbeddingClient.class), props);
            var workingSet = new WorkingSetService(works, mock(MemoryIngest.class), props);
            var builder = new MemorySnapshotBuilder(recall, snaps, workingSet, props);
            ReflectionTestUtils.setField(builder, "itemStore", items);
            var exec = MemoryExec.chat("builtin", "proj-budget", "s-budget", null, "t-1", MemoryIdentity.REAL);

            var userOwn = new MemoryItemStore.Ownership(null, MemoryVocabulary.OWNER_USER, MemoryVocabulary.DOMAIN_USER_PROFILE,
                    MemoryVocabulary.LAYER_L1, null, null, null, null);
            var human = new MemoryExec("owner", null, null, null, null,
                    cc.ginpika.rukksh.ai.core.MemorySurface.SYSTEM, true, null, MemoryIdentity.REAL);
            MemoryScopeCtx.run(human, () -> items.insert(userOwn, new MemoryItemStore.Governance(null,
                            MemoryVocabulary.SRC_REAL, MemoryVocabulary.EVIDENCE_EXPLICIT,
                            MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.REAL),
                    "directive", "输出铁律", "所有代码修改必须附带单元测试。", 0.99, "manual", null, "[]"));
            MemoryScopeCtx.run(exec, () -> {
                var gov = new MemoryItemStore.Governance("builtin", MemoryVocabulary.SRC_INFERRED, MemoryVocabulary.EVIDENCE_EXPLICIT,
                        MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.REAL);
                for (int i = 0; i < 8; i++) {
                    items.insertPersonal(userOwn, gov, "preference", "偏好" + i,
                            "这是一段很长的日常兴趣偏好描述，用来测试普通画像是否会挤爆总预算槽位：" + "偏好细节".repeat(12),
                            0.85, "auto", null, "[]");
                }
                var projOwn = new MemoryItemStore.Ownership(null, MemoryVocabulary.OWNER_PROJECT, MemoryVocabulary.DOMAIN_PROJECT,
                        MemoryVocabulary.LAYER_L1, "proj-budget", null, null, null);
                items.insertPersonal(projOwn, gov, "decision", "关键项目架构",
                        "SQLite 必须启用 transaction_mode=IMMEDIATE", 0.95, "auto", null, "[]");
                return null;
            });

            var snapshot = builder.build(exec, "SQLite 事务配置", "t-1");
            assertTrue(snapshot.items().stream().anyMatch(i -> "directive".equals(i.scope())),
                    "directive 必须优先保留");
            assertTrue(snapshot.items().stream().anyMatch(i -> "关键项目架构".equals(i.title())),
                    "普通 USER 画像受 35% 上限约束，绝不能饿死项目关键记忆");

            long directiveId = snapshot.items().stream().filter(i -> "directive".equals(i.scope()))
                    .findFirst().orElseThrow().id();
            Integer accessCount = db.jdbc().queryForObject(
                    "SELECT access_count FROM graph_claim WHERE id = ?", Integer.class, directiveId);
            assertTrue(accessCount != null && accessCount >= 1, "真实召回必须递增 access_count 参与时间演化");
        }
    }

    @Test
    void memoryProviderSplitsDirectiveIntoTaskLayerAndAttachesSnapshot() {
        var props = new MemoryProps();
        var ctxProps = new ContextProps();
        var builder = mock(MemorySnapshotBuilder.class);
        var exec = MemoryExec.chat("builtin", null, "s1", null, "t1", MemoryIdentity.REAL);
        var directive = new MemoryItemStore.ItemRow(1L, "builtin", "directive", "核心准则", "严禁伪造数据",
                0.99, "manual", true, 1L, null, null, null, 1L, 1L,
                null, "USER", "USER_PROFILE", "L1", null, null, null, null, "real", "explicit",
                "active", "long", 1L, null, null, null, null, null, "REAL", null, null);
        var oldAutoRule = new MemoryItemStore.ItemRow(3L, "builtin", "directive", "旧规则", "旧自动规则正文",
                0.99, "auto", false, 1L, null, null, null, 1L, 1L,
                null, "USER", "USER_PROFILE", "L1", null, null, null, "builtin", "real", "explicit",
                "active", "long", 1L, null, null, null, null, null, "REAL", null, null);
        var pref = new MemoryItemStore.ItemRow(2L, "builtin", "preference", "饮食偏好", "喜欢乌龙茶",
                0.85, "auto", false, 1L, null, null, null, 1L, 1L);
        var snap = new MemorySnapshot("t1", exec, 1L, List.of(directive, pref, oldAutoRule), List.of(), 100L, 1L);
        when(builder.build(any(), anyString(), any())).thenReturn(snap);

        var provider = new MemoryProvider(builder, ctxProps, props, mock(RagRecallRecorder.class));

        var chatReq = new ContextRequest("m", "sys", "s1", "builtin", null, null, false, "hi",
                8000, null, ContextRequest.Surface.CHAT, MemoryIdentity.REAL, false, false);
        List<ContextFragment> frags = MemoryScopeCtx.run(exec, () -> provider.fragments(chatReq));
        assertEquals(2, frags.size());
        assertEquals(ContextFragment.Layer.TASK, frags.get(0).layer());
        assertEquals(ContextFragment.Trust.AUTHORITATIVE_STATE, frags.get(0).trust());
        assertEquals(ContextFragment.Layer.EVIDENCE, frags.get(1).layer());
        assertEquals(ContextFragment.Trust.DATA, frags.get(1).trust());
        assertFalse(frags.get(0).messages().getFirst().path("content").asText().contains("旧自动规则正文"));
        assertTrue(frags.get(1).messages().getFirst().path("content").asText().contains("未确认规则，仅供参考"));
        assertTrue(frags.getFirst().messages().getFirst().has(MemoryLiveContext.SNAPSHOT));

        var hbReq = new ContextRequest("m", "sys", null, "builtin", null, null, false, "tick",
                8000, null, ContextRequest.Surface.HEARTBEAT, MemoryIdentity.REAL, false, false);
        var before = MemoryLiveContext.current();
        var heartbeat = MemoryScopeCtx.run(exec, () -> provider.renderSuffix(hbReq));
        assertNotNull(heartbeat.memory());
        assertSame(before, MemoryLiveContext.current(), "装配不会修改线程的运行中记忆");
    }

    @Test
    void contextWindowManagerHandlesHugeBase64ImageWithoutFalseOverflow() {
        ObjectNode body = om.createObjectNode().put("model", "gpt-4o");
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", "你是视觉助手");
        ObjectNode user = messages.addObject().put("role", "user");
        ArrayNode parts = user.putArray("content");
        parts.addObject().put("type", "text").put("text", "请描述这张截图");
        parts.addObject().put("type", "image_url")
                .putObject("image_url").put("url", "data:image/png;base64," + "A".repeat(2_000_000));

        var outcome = ContextWindowManager.compactInPlace(om, body, 16_000, 1024, null, null);
        assertFalse(outcome.overflow(), "2MB Base64 截图在 16K 窗口下绝不能触发误判溢出");
        assertFalse(outcome.compacted());
    }

    @Test
    void calibratedTokenEstimatorTracksProviderPromptTokensAndAnthropicCacheWritePricing() throws Exception {
        CalibratedTokenEstimator.resetForTest();
        try {
            ObjectNode body = om.createObjectNode().put("model", "claude-3-7-sonnet");
            body.putArray("messages").addObject().put("role", "user").put("content", "测试 token 校准估算文本".repeat(20));
            long raw = CalibratedTokenEstimator.estimateRaw(body);
            long initial = CalibratedTokenEstimator.estimateRequest("anthropic", "claude-3-7-sonnet", body);
            assertEquals(raw, initial);

            CalibratedTokenEstimator.observe("anthropic", "claude-3-7-sonnet", raw, Math.round(raw * 1.5));
            long calibrated = CalibratedTokenEstimator.estimateRequest("anthropic", "claude-3-7-sonnet", body);
            assertTrue(calibrated > raw, "EWMA 校准后应平滑上调该模型估算值");
        } finally {
            CalibratedTokenEstimator.resetForTest();
        }

        // 验证 Anthropic cache_creation_input_tokens 全链路落库与 1.25× 计价（不再被降级为 partial/unpriced）
        var usage = TokenUsageService.Usage.reported(7000L, 500L, 7500L, false, 2000L, 0L, 4000L);
        assertEquals("reported", usage.quality());
        assertEquals(4000L, usage.cacheCreationTokens());

        try (var db = DbFixture.create()) {
            var store = new TokenUsageStore(db.jdbc());
            var svc = new TokenUsageService(store);
            svc.savePrice(new cc.ginpika.rukksh.stats.dto.StatsDtos.PriceRequest(
                    "https://api.anthropic.com/v1", "claude-sonnet", "2026-01-01", "USD",
                    new BigDecimal("3.00"), new BigDecimal("15.00"), new BigDecimal("0.30")));
            svc.record(TokenUsageService.SOURCE_CHAT,
                    new ModelTarget("https://api.anthropic.com/v1", "k", "claude-sonnet"),
                    usage, "success");
            var view = svc.view(1);
            assertEquals(0L, view.total().unpricedCalls(), "Anthropic 缓存写入应按 1.25× 精确计价而非 unpriced");
            assertEquals(1, view.total().costs().size());
            // 1000*3 + 2000*0.3 + 4000*(3*1.25) + 500*15 = 26100 / 1_000_000 = 0.0261 USD
            assertEquals(0, new BigDecimal("0.0261").compareTo(view.total().costs().getFirst().amount()));
        }
    }

    @Test
    void outputContinuationRecoversLengthTruncatedAnswerAndDropsPartialToolCalls() {
        var client = mock(OpenAiChatClient.class);
        AtomicInteger callIdx = new AtomicInteger();
        AtomicInteger dispatchedTools = new AtomicInteger();

        when(client.chatRaw(any(), any(), any(), any())).thenAnswer(inv -> {
            int n = callIdx.getAndIncrement();
            if (n == 0) {
                ObjectNode msg = om.createObjectNode().put("content", "");
                msg.putArray("tool_calls").addObject().put("id", "tc-broken")
                        .putObject("function").put("name", "run_command").put("arguments", "{\"cmd\":\"echo hel");
                return new OpenAiChatClient.RawResult(msg, "{\"finish_reason\":\"length\"}", "length");
            }
            if (n == 1) {
                ObjectNode msg = om.createObjectNode().put("content", "第一段完整分析。");
                return new OpenAiChatClient.RawResult(msg, "{\"finish_reason\":\"max_tokens\"}", "max_tokens");
            }
            ObjectNode msg = om.createObjectNode().put("content", "第二段最终结论。");
            return new OpenAiChatClient.RawResult(msg, "{\"finish_reason\":\"stop\"}", "stop");
        });

        var runtime = new AgentRuntime(client);
        ObjectNode body = om.createObjectNode().put("model", "m");
        body.putArray("messages").addObject().put("role", "user").put("content", "写一份长分析");
        var res = runtime.run(new AgentRuntime.Spec(
                new ModelTarget("http://fixture", "k", "m"), "chat", body,
                call -> {
                    dispatchedTools.incrementAndGet();
                    return "ok";
                }, null, new AgentRuntime.RunState()));

        assertEquals(0, dispatchedTools.get(), "截断轮次的残缺 tool_calls 严禁进入工具执行");
        assertEquals(AgentRuntime.End.ANSWERED, res.end());
        assertTrue(res.content().contains("第一段完整分析。"));
        assertTrue(res.content().contains("第二段最终结论。"));
    }

    @Test
    void toolOutputSpillOffloadsHugePayloadToDiskWithHeadTailPointer(@TempDir Path tempDir) throws Exception {
        String huge = "HEAD_MARKER_" + "x".repeat(50_000) + "_TAIL_MARKER";
        String guarded = ToolOutputSpill.guard(huge, 2_000, "run_command", tempDir);

        assertTrue(guarded.length() < 2_400, "返回给模型的预览必须严格受限于上限");
        assertTrue(guarded.contains("HEAD_MARKER_"));
        assertTrue(guarded.contains("_TAIL_MARKER"));
        assertTrue(guarded.contains("完整输出已落盘至："));
        try (var files = Files.list(tempDir)) {
            List<Path> spilled = files.toList();
            assertEquals(1, spilled.size());
            assertEquals(huge, Files.readString(spilled.getFirst()), "落盘文件必须完整保留原始工具输出");
        }
    }

    @Test
    void modelLoopPropagatesParentCallControlCancellationAndForwardsRetryingReset() {
        var client = mock(OpenAiChatClient.class);
        var runtime = new AgentRuntime(client);
        AtomicInteger attempt = new AtomicInteger();
        AtomicInteger retryCallbacks = new AtomicInteger();

        when(client.chatRaw(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            if (attempt.getAndIncrement() == 0) {
                throw new OpenAiChatClient.ChatFailure(503, "HTTP 503", null, 10L);
            }
            return new OpenAiChatClient.RawResult(om.createObjectNode().put("content", "重试后成功"), "{}", "stop");
        });

        ObjectNode body = om.createObjectNode().put("model", "m");
        body.putArray("messages").addObject().put("role", "user").put("content", "hello");
        var res = runtime.run(new AgentRuntime.Spec(
                new ModelTarget("http://fixture", "k", "m"), "chat", body,
                call -> "ok",
                new AgentRuntime.Listener() {
                    @Override
                    public void retrying(int round, int retry, int max, long delayMs, RuntimeException error) {
                        retryCallbacks.incrementAndGet();
                    }
                },
                new AgentRuntime.RunState(), null, null, new OpenAiChatClient.CallControl(), 0));

        assertEquals(1, retryCallbacks.get(), "可重试失败必须回调 Listener.retrying 触发流式重置");
        assertEquals("重试后成功", res.content());

        var parent = new OpenAiChatClient.CallControl();
        var derived = parent.derive();
        assertFalse(derived.cancelled());
        parent.cancel();
        assertTrue(derived.cancelled(), "外层 CallControl 取消必须穿透到 steering 派生句柄");
    }

    @Test
    void agentRunnerPersistsStructuredJsonCheckpointAndFailsExecOnRuntimeError() throws Exception {
        try (var db = DbFixture.create()) {
            var tasks = new TaskStore(db.jdbc());
            var execs = new ExecStore(db.jdbc());
            var checkpoints = new TaskCheckpointService(tasks);
            var works = new MemoryWorkStore(db.jdbc());
            var workingSet = new WorkingSetService(works, mock(MemoryIngest.class), new MemoryProps());
            var restorer = new WorkingSetRestorer(tasks, workingSet, works, om);
            var settings = mock(SettingsService.class);
            when(settings.resolveChatModel(any())).thenReturn(new ModelTarget("http://fixture", "k", "m"));
            var client = mock(OpenAiChatClient.class);

            AtomicInteger round = new AtomicInteger();
            when(client.chatRaw(any(), any(), any(), any())).thenAnswer(inv -> {
                if (round.getAndIncrement() == 0) {
                    ObjectNode msg = om.createObjectNode().put("content", "");
                    msg.putArray("tool_calls").addObject().put("id", "c1")
                            .putObject("function").put("name", "search_web").put("arguments", "{}");
                    return new OpenAiChatClient.RawResult(msg, "{}", "tool_calls");
                }
                throw new IllegalStateException("上游连接断开");
            });

            var runner = new AgentRunner(settings, new AgentRuntime(client), execs, tasks,
                    mock(ChangeSetStore.class), om, mock(MemoryWriter.class), mock(MemoryIngest.class),
                    new ToolValidator(new ToolRegistry(List.of(), om), om));
            ReflectionTestUtils.setField(runner, "taskCheckpoints", checkpoints);
            ReflectionTestUtils.setField(runner, "workingSet", workingSet);

            ArrayNode msgs = om.createArrayNode();
            msgs.addObject().put("role", "user").put("content", "调查任务");
            var req = new AgentRunner.Request("run-1", ExecStore.KIND_AGENT, null, "深度调研", null,
                    msgs, om.createArrayNode(), (call, id) -> new ToolResult("search_web", "{}", "结果", false),
                    null, "sess-1", "builtin", "{}");
            long execId = runner.openExec(req);

            assertThrows(IllegalStateException.class, () -> runner.run(req, execId));

            var execRow = execs.exec(execId).orElseThrow();
            assertEquals(TaskStore.ST_FAILED, execRow.status());
            assertTrue(execRow.error().contains("上游连接断开"));

            String cpJson = checkpoints.load(execId).orElseThrow();
            JsonNode cp = om.readTree(cpJson);
            assertTrue(cp.path("work").isArray() && !cp.path("work").isEmpty(),
                    "Checkpoint 必须包含结构化 work 数组而非纯标题文本");
            tasks.setStatus(execId, TaskStore.ST_INTERRUPTED);
            assertEquals(1, restorer.restore(execId));
        }
    }

    @Test
    void taskRecoveryMarksRunningToolExecutionsUncertainWithoutClobberingCodingTasks() throws Exception {
        try (var db = DbFixture.create()) {
            var tasks = new TaskStore(db.jdbc());
            var execs = new ExecStore(db.jdbc());
            var toolExecs = new ToolExecutionStore(db.jdbc());
            var checkpoints = new TaskCheckpointService(tasks);
            var works = new MemoryWorkStore(db.jdbc());
            var restorer = new WorkingSetRestorer(tasks, new WorkingSetService(works, mock(MemoryIngest.class), new MemoryProps()), works, om);

            long sessionTask = tasks.insert(TaskStore.KIND_SESSION, null, "普通对话", "s1", "builtin", "hi");
            tasks.setStatus(sessionTask, TaskStore.ST_RUNNING);
            db.jdbc().update("INSERT INTO task(kind, status, title, created_at, updated_at) VALUES('code', 'running', '编码任务', 1, 1)");
            long codeTask = db.jdbc().queryForObject("SELECT last_insert_rowid()", Long.class);
            long toolId = toolExecs.start("s1", Long.toString(sessionTask), "run_command", "{\"cmd\":\"ls\"}", "k1", true);

            var recovery = new TaskRecovery(tasks, execs, checkpoints, restorer);
            ReflectionTestUtils.setField(recovery, "toolExecutions", toolExecs);
            ReflectionTestUtils.invokeMethod(recovery, "recover");

            assertEquals(TaskStore.ST_INTERRUPTED, tasks.task(sessionTask).orElseThrow().status());
            assertEquals(TaskStore.ST_RUNNING, tasks.task(codeTask).orElseThrow().status(),
                    "TaskRecovery 不得干扰由 CodingService.recover 独立管理的 code 任务");
            var row = toolExecs.recent("s1", 5).stream().filter(r -> r.id() == toolId).findFirst().orElseThrow();
            assertEquals(ToolExecutionStore.STATUS_UNCERTAIN, row.status(),
                    "重启时遗留的 running tool_execution 必须标记为 uncertain");
        }
    }

    @Test
    void groupSessionUsesDedicatedRoutingModeColumnAndValidMemoryEvidence() throws Exception {
        try (var db = DbFixture.create()) {
            var groupStore = new GroupSessionStore(db.jdbc(), om);
            var created = groupStore.create("技术讨论", List.of("arch", "qa"), null, null, "round_robin");
            assertEquals("round_robin", created.routingMode());

            Map<String, Object> raw = db.jdbc().queryForMap(
                    "SELECT prompt_id, routing_mode FROM hub_session WHERE id = ?", created.id());
            assertNull(raw.get("prompt_id"), "群聊不得再劫持 hub_session.prompt_id 列");
            assertEquals("round_robin", raw.get("routing_mode"));

            String refJson = MemoryEvidence.ref("chat_message", 88L, "group:" + created.id());
            assertTrue(MemoryEvidence.references(refJson).contains("chat_message:88"));

            var hubStore = new HubSessionStore(db.jdbc());
            hubStore.saveLoadedTools(created.id(), List.of("run_command", "chrome"));
            assertTrue(hubStore.loadedTools(created.id()).containsAll(List.of("run_command", "chrome")));
        }
    }

    @Test
    void ssoSingleOwnerGateRejectsNonOwnerAndSecurityGuardsHold() {
        var sso = new SsoProps();
        sso.setSingleOwnerOnly(true);
        sso.setOwnerUsernames(List.of("alice"));
        assertTrue(sso.isAllowedOwner("alice", "user"));
        assertTrue(sso.isAllowedOwner("bob", "admin"));
        assertFalse(sso.isAllowedOwner("stranger", "user"), "单人伙伴模式下非 Owner 普通用户必须被 SSO 门禁拒绝");

        var dsStore = mock(DeepSeekWebStore.class);
        when(dsStore.read()).thenReturn(Optional.of(
                new DeepSeekWebSettings.Config("https://official.example.com", "secret-token", true, true, true, 5, 15)));
        var dsSettings = new DeepSeekWebSettings(dsStore);
        assertThrows(DomainException.class, () -> dsSettings.validate(
                new DeepSeekWebSettings.Draft("https://attacker.example.com", null, true, true, true, 5, 15), false),
                "更换 baseUrl 但未显式提供 apiKey 时必须拒绝保存，防密钥外泄");

        // IPv6 隧道网段（6to4 / Teredo / 文档保留）必须被 SSRF 防护拦截
        assertThrows(IllegalArgumentException.class, () -> BrowserUrls.validate("http://[2002:7f00:0001::1]/", true));
        assertThrows(IllegalArgumentException.class, () -> BrowserUrls.validate("http://[2001:0000:4136:e378::1]/", true));
        assertThrows(IllegalArgumentException.class, () -> BrowserUrls.validate("http://[2001:db8::1]/", true));
    }

    @Test
    void chineseRagMatchesShortAndNaturalQueriesAndIncludesTwoHopEntityChunks() throws Exception {
        try (var db = DbFixture.create()) {
            var chunks = new ChunkStore(db.jdbc());
            var graph = new GraphStore(db.jdbc(), om);
            var recaller = new KeywordRecaller(chunks, 12);

            long c1 = chunks.replace("c1", "doc", "1", "咖啡与锁机制指南",
                    "我们团队在日常冲煮手冲咖啡时发现，SQLite 写锁机制非常关键。", List.of("咖啡", "SQLite"), null, "enabled");
            long disabled = chunks.replace("c2", "doc", "1", "禁用片段",
                    "已禁用的咖啡与锁测试片段", List.of(), null, "disabled");

            // 1. 短词中文（2 字 "咖啡"、1 字 "锁"）与自然长中文问句均可命中且过滤 disabled
            var hits2 = recaller.recallCn(QueryTerms.parse("咖啡"));
            assertTrue(hits2.contains(c1) && !hits2.contains(disabled), "2 字中文词必须命中有效片段并过滤禁用片段");
            var hits1 = recaller.recallCn(QueryTerms.parse("锁"));
            assertTrue(hits1.contains(c1), "1 字中文词必须命中");
            var hitsLong = recaller.recallCn(QueryTerms.parse("请问团队在冲煮手冲咖啡和写锁上有什么经验"));
            assertTrue(hitsLong.contains(c1), "自然中文长问句通过 3-gram 切分必须命中");

            // 2. EntityEnricher 使用 entityTerms 匹配中文问句里的实体，且返回 2-hop 邻居关联 chunks
            long hop2Chunk = chunks.replace("c3", "doc", "2", "连接池详解",
                    "二跳关联：HikariPool 与 transaction_mode=IMMEDIATE 详解", List.of("Hikari"), null, "enabled");
            String eA = graph.upsertEntity("Concept", List.of(), "并发写锁", List.of(), "写锁", null);
            String eB = graph.upsertEntity("Component", List.of(), "连接池", List.of(), "Hikari", null);
            graph.upsertRelation(eA, "AFFECTS", eB, hop2Chunk);
            graph.linkEntityChunk(hop2Chunk, eB);

            var enricher = new EntityEnricher(graph, 2);
            var enriched = enricher.enrich(QueryTerms.parse("如何排查并发写锁导致的超时问题？"));
            assertTrue(enriched.chunkIds().contains(hop2Chunk),
                    "EntityEnricher 必须从自然中文问句抽取实体并带回 2-hop 邻居的 chunk");
            assertTrue(enriched.edges().stream().anyMatch(e -> "AFFECTS".equals(e.predicate())));
        }
    }
}
