package cc.ginpika.rukksh;

import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextProvider;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.LoadToolsTool;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolRisk;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import cc.ginpika.rukksh.ai.core.util.HybridFusion;
import cc.ginpika.rukksh.ai.llm.AnthropicMessagesRequest;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryHealthService;
import cc.ginpika.rukksh.ai.memory.MemoryPurgeService;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemEmbeddingStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelApiFormat;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.web.sso.MemoryAdminInterceptor;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 架构级综合评估套件：验证本轮减法与重构的核心不变量——
 * 前缀缓存稳定、Anthropic 缓存断点、延迟工具省流、结构化压缩、中文 FTS5 + 零 0.4 图噪音、
 * 彻底遗忘（Purge）明文清理、健康度分级与管理面鉴权审计。
 */
class ArchitectureEvalTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void prefixCacheStaysByteIdenticalAndAnthropicAddsCacheBreakpoints() {
        var dynamicProvider = new ContextProvider() {
            int turn = 0;
            @Override public boolean dynamicTail() { return true; }
            @Override public String systemSuffix(ContextRequest req) {
                return "<rukksh-memory>第" + (++turn) + "轮动态记忆</rukksh-memory>";
            }
            @Override public List<ContextFragment> fragments(ContextRequest req) {
                return List.of(ContextFragment.reminder(ContextFragment.Layer.EVIDENCE, "memory",
                        ContextFragment.Trust.DATA, systemSuffix(req)));
            }
        };
        var builder = new ContextBuilder(om, List.of(dynamicProvider));
        ObjectNode req1 = builder.build(new ContextRequest("claude-3-7-sonnet", "静态系统提示词", "s1", false, "q1", 8000, null));
        ObjectNode req2 = builder.build(new ContextRequest("claude-3-7-sonnet", "静态系统提示词", "s1", false, "q2", 8000, null));

        // 静态 system 逐字节稳定，动态记忆进非 system 的 user 块
        assertEquals("静态系统提示词", req1.path("messages").get(0).path("content").asText());
        assertEquals(req1.path("messages").get(0).toString(), req2.path("messages").get(0).toString());
        assertEquals("user", req1.path("messages").get(1).path("role").asText());
        assertTrue(req1.path("messages").get(1).path("content").asText().contains("第1轮动态记忆"));

        // Anthropic 请求转换自动挂上 ephemeral cache_control 断点
        req1.putArray("tools").addObject().put("type", "function")
                .putObject("function").put("name", "read_document").put("description", "read")
                .putObject("parameters").put("type", "object");
        ModelTarget anthropic = new ModelTarget("https://api.anthropic.com", "k", "claude-3-7-sonnet",
                ModelApiFormat.ANTHROPIC_MESSAGES, 4096);
        ObjectNode wire = AnthropicMessagesRequest.body(req1, anthropic);
        assertEquals("ephemeral", wire.path("system").get(0).path("cache_control").path("type").asText());
        assertEquals("ephemeral", wire.path("tools").get(0).path("cache_control").path("type").asText());
        JsonNode lastMsgContent = wire.path("messages").get(wire.path("messages").size() - 1).path("content");
        assertEquals("ephemeral", lastMsgContent.get(lastMsgContent.size() - 1).path("cache_control").path("type").asText());
    }

    @Test
    void deferredToolsCutInitialSchemaPayloadByOverHalfAndAppendWithoutReordering() {
        List<AiTool> all = new ArrayList<>();
        all.add(new LoadToolsTool());
        all.add(stubTool("read_document", "读取文档正文与页码信息".repeat(6)));
        all.add(stubTool("search_vector_chunks", "混合向量检索知识库片段".repeat(6)));
        all.add(stubTool("run_command", "在受控工作空间执行命令".repeat(6)));
        for (int i = 1; i <= 26; i++) {
            all.add(stubTool("specialized_tool_" + i, "专用长尾工具说明，用于测试按需加载 schema 体积缩减".repeat(6)));
        }
        var registry = new ToolRegistry(all, om);
        ArrayNode eager = registry.toolsOf(ToolSurface.CHAT);
        ArrayNode core = registry.coreToolsOf(ToolSurface.CHAT, t -> true);
        assertTrue(core.toString().length() * 2 < eager.toString().length(),
                "延迟加载初始 schema 应比全量缩小超过 50%：core=" + core.toString().length()
                        + ", eager=" + eager.toString().length());

        String prefixBefore = core.get(0).toString();
        String loadResult = registry.loadTools(core, ToolSurface.CHAT, t -> true,
                List.of("specialized_tool_7", "specialized_tool_19"), null);
        assertTrue(loadResult.contains("specialized_tool_7"));
        assertTrue(loadResult.contains("specialized_tool_19"));
        // 仅向尾部追加，绝不打乱前面核心工具前缀
        assertEquals(prefixBefore, core.get(0).toString());
        assertEquals("specialized_tool_19", core.get(core.size() - 1).path("function").path("name").asText());
    }

    @Test
    void structuredCompactionPreservesAssistantConclusionsAndNewestFindings() {
        List<JsonNode> old = new ArrayList<>();
        old.add(om.createObjectNode().put("role", "user").put("content", "初始目标：排查生产 OOM 根因"));
        for (int i = 1; i <= 20; i++) {
            old.add(om.createObjectNode().put("role", "assistant").put("content", "排查步骤 " + i + " 的分析结论：暂未发现问题。".repeat(8)));
        }
        old.add(om.createObjectNode().put("role", "assistant").put("content", "最终根因结论：ChunkStore 全表加载向量导致 OOM"));

        String compacted = ContextCompactor.deterministicCompact(old, null, 600);
        assertTrue(compacted.contains("排查生产 OOM 根因"), "应保留首条用户目标");
        assertTrue(compacted.contains("最终根因结论：ChunkStore 全表加载向量导致 OOM"), "应优先保留最新助手结论而非腰斩");
    }

    @Test
    void chineseMemoryFtsWorksWithoutEmbeddingsAndEliminatesFlatGraphNeighborNoise() {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            MemoryGraphStore graph = new MemoryGraphStore(jdbc);
            MemoryItemStore items = graph.claims();
            MemoryItemEmbeddingStore vectors = new MemoryItemEmbeddingStore(jdbc);
            MemoryExec scope = MemoryExec.chat("a1", "p1", "s1", null, "t1", MemoryIdentity.REAL);

            long dbItem = items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p1", "s1", null, "a1"),
                    new MemoryItemStore.Governance("a1", "inferred", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "数据库选型", "用户习惯使用 PostgreSQL 数据库连接池", 0.9, "auto", null, null);
            long coffeeItem = items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p1", "s1", null, "a1"),
                    new MemoryItemStore.Governance("a1", "inferred", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "饮品习惯", "日常偏好手冲浅烘咖啡", 0.9, "auto", null, null);
            long noiseNeighbor = items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p1", "s1", null, "a1"),
                    new MemoryItemStore.Governance("a1", "inferred", "inferred", "normal", MemoryIdentity.REAL),
                    "method", "无关邻居", "上周五楼下餐厅换了新菜单", 0.9, "auto", null, null);
            // 把 dbItem 与 noiseNeighbor 经共同实体连成 1-hop 邻居
            items.attachTriples(dbItem, om.createArrayNode().add(
                    om.createObjectNode().put("subject", "项目P1").put("predicate", "使用").put("object", "PostgreSQL")));
            items.attachTriples(noiseNeighbor, om.createArrayNode().add(
                    om.createObjectNode().put("subject", "项目P1").put("predicate", "旁白").put("object", "餐厅菜单")));

            EmbeddingClient noEmbed = mock(EmbeddingClient.class);
            when(noEmbed.configured()).thenReturn(false);
            var recall = new MemoryItemRecall(items, vectors, noEmbed, new MemoryProps());

            // 1. 中文长问句走 trigram FTS5 命中，且无关 1-hop 邻居不再以硬编码 0.4 绕过门控
            var dbHits = recall.recall(scope, "我之前说过的数据库连接池是什么", null, 6);
            assertTrue(dbHits.stream().anyMatch(h -> h.item().id() == dbItem), "中文长问句应通过 trigram FTS5 召回");
            assertTrue(dbHits.stream().noneMatch(h -> h.item().id() == noiseNeighbor), "无关图邻接不得绕过门控被注入");

            // 2. 中文 2 字概念（「咖啡」）无向量时通过回退子串召回
            var coffeeHits = recall.recall(scope, "帮我查一下咖啡", null, 6);
            assertTrue(coffeeHits.stream().anyMatch(h -> h.item().id() == coffeeItem), "2 字中文概念应能召回");

            // 3. RRF 累加：两路同时命中的文档分必须严格高于单路同位文档
            Map<Long, Double> rrf = HybridFusion.rrfScores(List.of(List.of(10L, 20L), List.of(10L, 30L)), 60);
            assertTrue(rrf.get(10L) > rrf.get(20L) && rrf.get(10L) > rrf.get(30L));
        } finally {
            ds.destroy();
        }
    }

    @Test
    void purgeScrubsFtsEmbeddingsAndSnapshotsAndHealthDoesNotStayRiskOnRejectedCandidate() {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            MemoryGraphStore graph = new MemoryGraphStore(jdbc);
            MemoryItemStore items = graph.claims();
            MemoryItemEmbeddingStore vectors = new MemoryItemEmbeddingStore(jdbc);
            MemoryRevocationStore revocations = new MemoryRevocationStore(jdbc);
            MemoryCandidateStore candidates = new MemoryCandidateStore(jdbc);

            long id = items.insert(
                    new MemoryItemStore.Ownership(null, "AGENT", "AGENT", "L2", null, null, null, "a1"),
                    new MemoryItemStore.Governance("a1", "inferred", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "敏感口令", "秘密内容XYZ123", 0.9, "auto", null, null);
            vectors.saveVersion(id, "m", new float[]{1f, 0f}, 0);
            jdbc.update("INSERT INTO memory_snapshot(turn_id, session_id, agent_id, watermark, item_ids, content_json, built_at) VALUES(?,?,?,?,?,?,?)",
                    "turn-1", "s1", "a1", 1L, "[" + id + "]", "{\"items\":[{\"body\":\"秘密内容XYZ123\"}],\"work\":[]}", 1L);

            MemoryPurgeService purge = new MemoryPurgeService(items, revocations);
            ReflectionTestUtils.setField(purge, "jdbc", jdbc);
            assertEquals(1, purge.purge(new MemoryPurgeService.Filter(List.of(id), null, null, null, null, null, "遗忘")));

            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM graph_claim_fts WHERE rowid = ?", Integer.class, id));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM memory_item_embedding WHERE item_id = ?", Integer.class, id));
            assertNull(jdbc.queryForObject("SELECT content_json FROM memory_snapshot WHERE turn_id = 'turn-1'", String.class));

            // 拒绝一条画像候选后，体检不应永久标红为 risk
            candidates.upsertPending("fp-reject", null, "profile", "偏好", "猜测偏好", "inferred", "inferred", null);
            candidates.setStatus(1L, "rejected");
            var health = new MemoryHealthService(items, new MemoryWorkStore(jdbc), candidates).report();
            assertEquals("ok", health.grade(), "仅拒绝候选不应永久判 risk");
            assertEquals(1, health.pollution().rejectedCandidates());
        } finally {
            ds.destroy();
        }
    }

    @Test
    void memoryAdminInterceptorGuardsSsoAndBindsHumanAuditScope() throws Exception {
        SsoProps sso = new SsoProps();
        sso.setServerUrl("https://sso.example.com");
        sso.setAdminUsernames(List.of("boss"));
        var interceptor = new MemoryAdminInterceptor(sso, om);

        // 非管理员被 403 拒绝
        var reqDenied = new MockHttpServletRequest("DELETE", "/api/memory");
        var nonAdmin = new SsoUser("u-2", "guest", "guest", "", "user", "");
        reqDenied.setAttribute(SsoInterceptor.ATTR, nonAdmin);
        var respDenied = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(reqDenied, respDenied, new Object()));
        assertEquals(403, respDenied.getStatus());

        // 管理员放行并绑定 human=true 作用域，写入审计记录 USER/boss
        var reqAdmin = new MockHttpServletRequest("POST", "/api/memory/items");
        var admin = new SsoUser("u-1", "boss", "boss", "", "admin", "");
        reqAdmin.setAttribute(SsoInterceptor.ATTR, admin);
        var respAdmin = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(reqAdmin, respAdmin, new Object()));
        try {
            var ds = TestSqliteDb.dataSource();
            try {
                JdbcTemplate jdbc = new JdbcTemplate(ds);
                var revisions = new MemoryRevisionStore(jdbc);
                var items = new MemoryItemStore(jdbc, revisions);
                long id = items.insert(
                        new MemoryItemStore.Ownership(null, "USER", "USER_PROFILE", "L1", null, null, null, null),
                        new MemoryItemStore.Governance("boss", "real", "explicit", "normal", MemoryIdentity.REAL),
                        "profile", "称呼", "叫我老板", 0.9, "manual", null, null);
                var rev = revisions.byItem(id, 5).getFirst();
                assertEquals("USER", rev.actorKind());
                assertEquals("boss", rev.actorId());
            } finally {
                ds.destroy();
            }
        } finally {
            interceptor.afterCompletion(reqAdmin, respAdmin, new Object(), null);
            assertNull(MemoryScopeCtx.get());
        }
    }

    @Test
    void agentRuntimeEnforcesContextPropsMaxToolRoundsWithNoToolsWrapUp() {
        OpenAiChatClient client = mock(OpenAiChatClient.class);
        List<Boolean> toolsAllowed = new ArrayList<>();
        List<Boolean> toolsSchemaKept = new ArrayList<>();
        when(client.chatRaw(any(), any(), any(), anyString())).thenAnswer(inv -> {
            ObjectNode reqBody = inv.getArgument(1);
            boolean hasTools = reqBody.has("tools") && reqBody.path("tools").isArray() && !reqBody.path("tools").isEmpty();
            boolean allowTools = hasTools && !"none".equals(reqBody.path("tool_choice").asText("auto"));
            toolsSchemaKept.add(hasTools);
            toolsAllowed.add(allowTools);
            ObjectNode msg = om.createObjectNode().put("role", "assistant");
            if (allowTools) {
                msg.put("content", "");
                ArrayNode tc = msg.putArray("tool_calls");
                ObjectNode c = tc.addObject().put("id", "tc-" + toolsAllowed.size()).put("type", "function");
                c.putObject("function").put("name", "ping").put("arguments", "{}");
            } else {
                msg.put("content", "已达轮次上限，汇总收尾。");
            }
            return new OpenAiChatClient.RawResult(msg, msg.toString());
        });

        ContextProps props = new ContextProps();
        props.setMaxToolRounds(2);
        AgentRuntime runtime = new AgentRuntime(client);
        runtime.setContextProps(props);

        ObjectNode body = om.createObjectNode().put("model", "m");
        body.putArray("messages").addObject().put("role", "user").put("content", "循环测试");
        body.putArray("tools").addObject().put("type", "function").putObject("function").put("name", "ping");
        var state = new AgentRuntime.RunState();
        var result = runtime.run(new AgentRuntime.Spec(
                new ModelTarget("http://local", "k", "m"), "chat", body,
                call -> "pong", null, state));

        assertEquals(AgentRuntime.End.ANSWERED, result.end());
        assertEquals("已达轮次上限，汇总收尾。", result.content());
        assertEquals(List.of(true, true, true), toolsSchemaKept, "收尾轮必须保留 tools 前缀以维持 KV Cache 并避免 Anthropic 400");
        assertEquals(List.of(true, true, false), toolsAllowed, "前两轮允许工具，到达上限后通过 tool_choice=none 强制收尾");
    }

    private static AiTool stubTool(String name, String description) {
        return new AiTool() {
            @Override public String name() { return name; }
            @Override public String description() { return description; }
            @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
            @Override public ToolRisk risk() { return ToolRisk.READ; }
            @Override public ObjectNode parameters(ObjectMapper om) {
                ObjectNode p = om.createObjectNode().put("type", "object");
                p.putObject("properties").putObject("query").put("type", "string").put("description", "查询关键词与过滤参数");
                return p;
            }
        };
    }
}
