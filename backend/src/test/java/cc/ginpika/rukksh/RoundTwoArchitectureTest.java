package cc.ginpika.rukksh;

import cc.ginpika.rukksh.agent.chat.ChatCompactionService;
import cc.ginpika.rukksh.agent.chat.ChatContextSources;
import cc.ginpika.rukksh.agent.chat.ChatLiveStore;
import cc.ginpika.rukksh.agent.chat.ChatScenes;
import cc.ginpika.rukksh.agent.chat.SessionEventBus;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.context.ContextProvider;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.util.QueryTerms;
import cc.ginpika.rukksh.ai.llm.AnthropicMessagesRequest;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.llm.RerankScorer;
import cc.ginpika.rukksh.ai.memory.MemoryEvidence;
import cc.ginpika.rukksh.ai.memory.MemoryExtractor;
import cc.ginpika.rukksh.ai.memory.MemoryItemEmbeddingWriter;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemoryPurgeService;
import cc.ginpika.rukksh.ai.memory.MemorySnapshot;
import cc.ginpika.rukksh.ai.memory.MemorySnapshotBuilder;
import cc.ginpika.rukksh.ai.memory.UserProfileService;
import cc.ginpika.rukksh.ai.memory.WorkingSetService;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemEmbeddingStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore;
import cc.ginpika.rukksh.ai.memory.store.MemorySnapshotStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.coding.config.CodingProps;
import cc.ginpika.rukksh.coding.context.CodingContext;
import cc.ginpika.rukksh.coding.dto.CodingDtos;
import cc.ginpika.rukksh.coding.repository.CodingWorkspace;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelApiFormat;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 第二轮架构重构综合回归测试：验证面向个人 Graph Memory、语义取代/去重、Rerank 排序保真、
 * 快照 JSON 兼容防崩溃、Anthropic 4 断点跨轮缓存、无锁 Compaction 无重复压缩、
 * 动态提醒合并、Coding 上下文保护初始提示词及只读工具并行化。
 */
class RoundTwoArchitectureTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void anthropicPlacesFourthCacheBreakpointOnLastHistoricalAssistantForCrossTurnHits() {
        ObjectNode source = om.createObjectNode().put("model", "claude-3-7-sonnet");
        ArrayNode messages = source.putArray("messages");
        messages.addObject().put("role", "system").put("content", "静态系统指令");
        messages.addObject().put("role", "user").put("content", "第一轮问题");
        messages.addObject().put("role", "assistant").put("content", "第一轮回答");
        messages.addObject().put("role", "user").put("content", "<context-reminder>本轮动态记忆</context-reminder>");
        messages.addObject().put("role", "user").put("content", "第二轮问题");
        source.putArray("tools").addObject().put("type", "function")
                .putObject("function").put("name", "read_document").put("description", "read")
                .putObject("parameters").put("type", "object");

        ModelTarget anthropic = new ModelTarget("https://api.anthropic.com", "k", "claude-3-7-sonnet",
                ModelApiFormat.ANTHROPIC_MESSAGES, 4096);
        ObjectNode wire = AnthropicMessagesRequest.body(source, anthropic);

        // 1) tools[last] + 2) system[last]
        assertEquals("ephemeral", wire.path("tools").get(0).path("cache_control").path("type").asText());
        assertEquals("ephemeral", wire.path("system").get(0).path("cache_control").path("type").asText());
        ArrayNode wireMsgs = (ArrayNode) wire.path("messages");
        // [user1, assistant1, user2(merged reminder + q2)]
        assertEquals(3, wireMsgs.size());
        // 3) 最后一条历史 assistant 末尾必须挂 ephemeral，确保跨轮历史字节级命中缓存
        JsonNode assistantContent = wireMsgs.get(1).path("content");
        assertEquals("ephemeral", assistantContent.get(assistantContent.size() - 1).path("cache_control").path("type").asText());
        // 4) 末条消息末尾挂 ephemeral，供本轮多步工具调用命中缓存
        JsonNode lastContent = wireMsgs.get(2).path("content");
        assertEquals("ephemeral", lastContent.get(lastContent.size() - 1).path("cache_control").path("type").asText());
    }

    @Test
    void snapshotStoreWritesValidJsonAndPurgeHandlesBothJsonAndLegacyCommaRowsWithoutCrash() {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            MemoryGraphStore graph = new MemoryGraphStore(jdbc);
            MemoryItemStore items = graph.claims();
            MemorySnapshotStore snapshots = new MemorySnapshotStore(jdbc);
            MemoryRevocationStore revocations = new MemoryRevocationStore(jdbc);

            long id1 = items.insert(
                    new MemoryItemStore.Ownership(null, "AGENT", "AGENT", "L2", null, null, null, "a1"),
                    new MemoryItemStore.Governance("a1", "real", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "秘密1", "内容1", 0.9, "auto", null, null);
            long id2 = items.insert(
                    new MemoryItemStore.Ownership(null, "AGENT", "AGENT", "L2", null, null, null, "a1"),
                    new MemoryItemStore.Governance("a1", "real", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "秘密2", "内容2", 0.9, "auto", null, null);

            MemoryExec scope = MemoryExec.chat("a1", null, "s1", null, "t-json", MemoryIdentity.REAL);
            snapshots.save(new MemorySnapshot("t-json", scope, 1L,
                    List.of(items.findById(id1).orElseThrow(), items.findById(id2).orElseThrow()),
                    List.of(), System.currentTimeMillis(), 60_000L), 50);
            snapshots.save(new MemorySnapshot("t-empty", scope, 1L, List.of(), List.of(), System.currentTimeMillis(), 60_000L), 0);

            // 验证新写入的 item_ids 为合法 JSON 数组
            assertEquals("[" + id1 + "," + id2 + "]",
                    jdbc.queryForObject("SELECT item_ids FROM memory_snapshot WHERE turn_id='t-json'", String.class));
            assertEquals("[]",
                    jdbc.queryForObject("SELECT item_ids FROM memory_snapshot WHERE turn_id='t-empty'", String.class));
            assertEquals(List.of(id1, id2), snapshots.find("t-json").orElseThrow().itemIds());

            // 模拟历史数据库里残留的逗号分隔行与空串行
            jdbc.update("INSERT INTO memory_snapshot(turn_id, session_id, agent_id, watermark, item_ids, content_json, built_at) VALUES(?,?,?,?,?,?,?)",
                    "t-legacy-comma", "s1", "a1", 1L, id1 + "," + id2, "{\"items\":\"legacy\"}", 10L);
            jdbc.update("INSERT INTO memory_snapshot(turn_id, session_id, agent_id, watermark, item_ids, content_json, built_at) VALUES(?,?,?,?,?,?,?)",
                    "t-legacy-empty", "s1", "a1", 1L, "", "{\"items\":\"empty\"}", 10L);

            MemoryPurgeService purge = new MemoryPurgeService(items, revocations);
            ReflectionTestUtils.setField(purge, "jdbc", jdbc);
            assertEquals(1, purge.purge(new MemoryPurgeService.Filter(List.of(id1), null, null, null, null, null, "遗忘测试")));

            // 新 JSON 快照与旧逗号快照都被安全清正文，且空串行未触发 malformed JSON 异常
            assertNull(jdbc.queryForObject("SELECT content_json FROM memory_snapshot WHERE turn_id='t-json'", String.class));
            assertNull(jdbc.queryForObject("SELECT content_json FROM memory_snapshot WHERE turn_id='t-legacy-comma'", String.class));
            assertNotNull(jdbc.queryForObject("SELECT content_json FROM memory_snapshot WHERE turn_id='t-legacy-empty'", String.class));
        } finally {
            ds.destroy();
        }
    }

    @Test
    void rerankerScorePersistsThroughSnapshotBuilderAndStopwordsAreFiltered() {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            MemoryGraphStore graph = new MemoryGraphStore(jdbc);
            MemoryItemStore items = graph.claims();
            MemoryItemEmbeddingStore vectors = new MemoryItemEmbeddingStore(jdbc);
            MemoryProps props = new MemoryProps();
            MemoryExec scope = MemoryExec.chat("a1", "p1", "s1", null, "t1", MemoryIdentity.REAL);

            long first = items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p1", null, null, "a1"),
                    new MemoryItemStore.Governance("a1", "real", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "架构方案A", "项目采用微服务架构并配置 Redis 缓存", 0.9, "auto", null, null);
            long second = items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p1", null, null, "a1"),
                    new MemoryItemStore.Governance("a1", "real", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "架构方案B", "项目采用单体架构和 PostgreSQL 缓存策略", 0.9, "auto", null, null);
            long noise = items.insert(
                    new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L2", "p1", null, null, "a1"),
                    new MemoryItemStore.Governance("a1", "real", "explicit", "normal", MemoryIdentity.REAL),
                    "method", "架构杂项", "测试架构噪音条目缓存", 0.9, "auto", null, null);

            EmbeddingClient noEmbed = mock(EmbeddingClient.class);
            when(noEmbed.configured()).thenReturn(false);
            MemoryItemRecall recall = new MemoryItemRecall(items, vectors, noEmbed, props);

            // Reranker 给 second 最高分(0.95)、first 中等(0.45)、noise 极低(0.05 应被门控剔除)
            RerankScorer rerank = (query, docs) -> {
                double[] scores = new double[docs.size()];
                for (int i = 0; i < docs.size(); i++) {
                    if (docs.get(i).contains("PostgreSQL")) scores[i] = 0.95;
                    else if (docs.get(i).contains("Redis")) scores[i] = 0.45;
                    else scores[i] = 0.05;
                }
                return Optional.of(scores);
            };
            recall.setRerank(rerank);

            var snapshotBuilder = new MemorySnapshotBuilder(recall, new MemorySnapshotStore(jdbc),
                    new WorkingSetService(new MemoryWorkStore(jdbc), mock(cc.ginpika.rukksh.ai.memory.MemoryIngest.class), props), props);
            MemorySnapshot snap = snapshotBuilder.build(scope, "查询架构与缓存方案", "turn-rr", true);

            assertEquals(2, snap.items().size(), "Reranker 低于门控分的噪音条目应被剔除");
            assertEquals(second, snap.items().get(0).id(), "MemorySnapshotBuilder 不得用旧分推翻 Reranker 排在第一的条目");
            assertEquals(first, snap.items().get(1).id());

            // 停用词过滤：高频口语词不应生成无意义 trigram
            List<String> terms = QueryTerms.ftsTrigramTerms("我之前帮我查一下是什么数据库连接池", 20);
            assertFalse(terms.contains("我之前"));
            assertFalse(terms.contains("帮我查"));
            assertFalse(terms.contains("是什么"));
            assertTrue(terms.contains("数据库"));
        } finally {
            ds.destroy();
        }
    }

    @Test
    void unifiedGraphIsolatesSessionsAndSemanticallySupersedesLocalContradictions() {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            MemoryGraphStore graph = new MemoryGraphStore(jdbc);
            MemoryItemStore items = graph.claims();
            MemoryCandidateStore candidates = new MemoryCandidateStore(jdbc);
            MemoryRevocationStore revocations = new MemoryRevocationStore(jdbc);
            MemoryItemEmbeddingWriter embedWriter = mock(MemoryItemEmbeddingWriter.class);
            UserProfileService profiles = new UserProfileService(candidates, revocations, items, embedWriter);
            SettingsService settings = mock(SettingsService.class);
            when(settings.chatModel()).thenReturn(new ModelTarget("http://stub", "k", "m"));
            OpenAiChatClient chat = mock(OpenAiChatClient.class);

            MemoryExtractor extractor = new MemoryExtractor(new MemoryProps(), settings, chat, om, items,
                    embedWriter, profiles, revocations, new MemoryRetractionStore(jdbc, items, candidates));

            // 1) 会话 s1 提取项目事实（含图谱三元组）→ 落会话 L2，且不产生 CONTEXT/STATEMENT 冗余节点
            when(chat.chat(any(), anyList(), eq("memory-extract"))).thenReturn(
                    new OpenAiChatClient.Completion(
                            "[{\"scope\":\"fact\",\"title\":\"数据库选型\",\"body\":\"后端服务主库使用 PostgreSQL\",\"confidence\":0.95,"
                            + "\"relations\":[{\"subject\":\"后端服务\",\"predicate\":\"使用\",\"object\":\"PostgreSQL\"}]}]", null, null));
            assertTrue(extractor.extractConversationAsync(
                    MemoryExec.chat("a1", "p1", "s1", null, "t1", MemoryIdentity.REAL),
                    "后端服务主库定为 PostgreSQL", true, MemoryEvidence.ref("chat_message", 1, "后端服务主库定为 PostgreSQL")).join());

            // 验证图谱纯净：0 个 CONTEXT / STATEMENT 垃圾节点
            assertEquals(0, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM graph_entity WHERE type IN ('CONTEXT','STATEMENT')", Integer.class));

            // 2) 会话 s2 提取关联方法（共用同一实体 PostgreSQL）
            when(chat.chat(any(), anyList(), eq("memory-extract"))).thenReturn(
                    new OpenAiChatClient.Completion(
                            "[{\"scope\":\"method\",\"title\":\"连接池策略\",\"body\":\"PostgreSQL 部署使用 PgBouncer 连接池\",\"confidence\":0.95,"
                            + "\"relations\":[{\"subject\":\"PostgreSQL\",\"predicate\":\"配合\",\"object\":\"PgBouncer\"}]}]", null, null));
            when(chat.chat(any(), anyList(), eq("memory-consolidate"))).thenReturn(
                    new OpenAiChatClient.Completion("{\"action\":\"ADD\",\"target_id\":null,\"merged_body\":null}", null, null));
            assertTrue(extractor.extractConversationAsync(
                    MemoryExec.chat("a1", "p1", "s2", null, "t2", MemoryIdentity.REAL),
                    "PostgreSQL 配合 PgBouncer", true, MemoryEvidence.ref("chat_message", 2, "PostgreSQL 配合 PgBouncer")).join());

            // 实体仍统一。共享图实体不扩大可见范围。
            assertEquals(1, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM graph_entity WHERE name='PostgreSQL' AND namespace='project:p1'", Integer.class));
            MemoryExec s3 = MemoryExec.chat("a1", "p1", "s3", null, "t3", MemoryIdentity.REAL);
            var s3Visible = items.visible(s3, null, 20);
            assertTrue(s3Visible.isEmpty());
            MemoryExec s1 = MemoryExec.chat("a1","p1","s1",null,"t1b",MemoryIdentity.REAL);
            MemoryExec s2 = MemoryExec.chat("a1", "p1", "s2", null, "t4", MemoryIdentity.REAL);
            var s2Visible = items.visible(s2, null, 20);
            assertEquals(1, s2Visible.size());
            long factId = items.visible(s1,null,20).stream().filter(it -> it.body().contains("主库使用 PostgreSQL")).findFirst().orElseThrow().id();
            long methodId = s2Visible.stream().filter(it -> it.body().contains("PgBouncer")).findFirst().orElseThrow().id();
            assertFalse(graph.related(s3, List.of(factId), 10).contains(methodId));
            assertFalse(graph.related(s2, List.of(factId), 10).contains(methodId));

            // 3) 语义矛盾更新：用户改换数据库为 MySQL → 裁决器输出 SUPERSEDE，自动关闭旧事实并形成双时态链
            when(chat.chat(any(), anyList(), eq("memory-extract"))).thenReturn(
                    new OpenAiChatClient.Completion(
                            "[{\"scope\":\"fact\",\"title\":\"数据库选型\",\"body\":\"后端服务主库已改用 MySQL\",\"confidence\":0.95}]", null, null));
            when(chat.chat(any(), anyList(), eq("memory-consolidate"))).thenReturn(
                    new OpenAiChatClient.Completion(
                            "{\"action\":\"SUPERSEDE\",\"target_id\":" + factId + ",\"merged_body\":null}", null, null));
            assertTrue(extractor.extractConversationAsync(s1, "主库改用 MySQL", true,
                    MemoryEvidence.ref("chat_message", 3, "主库改用 MySQL")).join());

            var oldFact = items.findById(factId).orElseThrow();
            assertEquals("superseded", oldFact.status());
            assertNotNull(oldFact.supersededBy());
            assertNotNull(oldFact.invalidAt(), "被取代的旧事实必须关闭双时态 invalid_at");
            var latestVisible = items.visible(s1, null, 20);
            assertTrue(items.visible(s3,null,20).isEmpty());
            assertTrue(latestVisible.stream().noneMatch(it -> it.id() == factId));
            assertTrue(latestVisible.stream().anyMatch(it -> it.body().contains("改用 MySQL")));
            assertEquals(2, items.history(oldFact.supersededBy()).size(), "取代链应完整串联旧事实与新事实");
        } finally {
            ds.destroy();
        }
    }

    @Test
    void compactionDoesNotDuplicateBoundaryReplyAndMergesConsecutiveReminders() {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            var sessions = new HubSessionStore(jdbc);
            sessions.insert("s-comp", "压缩防重测");
            var messages = new ChatMessageStore(jdbc);
            var turns = new TurnStore(jdbc);
            var scenes = new ChatScenes(jdbc, new ChatLiveStore(), mock(SessionEventBus.class));
            var sources = new ChatContextSources(jdbc, om);
            OpenAiChatClient llm = mock(OpenAiChatClient.class);
            SettingsService settings = mock(SettingsService.class);
            var target = new ModelTarget("http://stub", "k", "m");
            when(settings.resolveChat(any())).thenReturn(new SettingsService.ResolvedModel("m", target, 32_768, 4096));
            var props = new ContextProps();
            var compaction = new ChatCompactionService(jdbc, om, sessions, messages, turns, scenes,
                    new ContextCompactor(llm), settings, props);
            compaction.setSources(sources);

            String sampleToolRounds = "[{\"role\":\"assistant\",\"tool_calls\":[{\"id\":\"c1\",\"function\":{\"name\":\"read_document\",\"arguments\":\"{\\\"doc_id\\\":9}\"}}]},"
                    + "{\"role\":\"tool\",\"tool_call_id\":\"c1\",\"content\":\"核心发现：索引缺失\"}]";
            long reply3 = 0L;
            for (int i = 1; i <= 5; i++) {
                long u = messages.insert("s-comp", "user", "第" + i + "轮问题", null, null, null, null, null);
                long a = messages.insert("s-comp", "assistant", "第" + i + "轮回答-唯一标记R" + i, null, null,
                        i == 2 ? sampleToolRounds : null, null, null);
                long t = turns.begin("s-comp", TurnTrigger.Source.USER_INPUT, u, null, null);
                turns.complete(t, a);
                if (i == 3) reply3 = a;
            }
            List<String> prompts = new ArrayList<>();
            when(llm.chat(any(), anyList(), anyString())).thenAnswer(inv -> {
                List<OpenAiChatClient.ChatMessage> ms = inv.getArgument(1);
                prompts.add(ms.getLast().content());
                return new OpenAiChatClient.Completion("## 摘要\n已压缩阶段", null, null);
            });

            var cp1 = compaction.compact("s-comp", 2);
            assertEquals(reply3, cp1.cutoffMessageId(), "cutoff 应推进到被压缩末轮的 replyMessageId 而非 triggerMessageId");
            assertTrue(prompts.getFirst().contains("read_document"), "压缩输入应包含持久化 tool_rounds 的精简摘要");

            // 追加 2 轮后再压缩一次：第 3 轮的助手回复 R3 绝不能被重复送进第二轮压缩
            for (int i = 6; i <= 7; i++) {
                long u = messages.insert("s-comp", "user", "第" + i + "轮问题", null, null, null, null, null);
                long a = messages.insert("s-comp", "assistant", "第" + i + "轮回答-唯一标记R" + i, null, null, null, null, null);
                long t = turns.begin("s-comp", TurnTrigger.Source.USER_INPUT, u, null, null);
                turns.complete(t, a);
            }
            compaction.compact("s-comp", 2);
            assertEquals(2, prompts.size());
            assertFalse(prompts.get(1).contains("唯一标记R3"), "边界轮次助手回复 R3 不得被重复压缩");
            assertTrue(prompts.get(1).contains("唯一标记R4"));

            // ContextPlan 经由 ContextBuilder.plan 合并尾部连续 <context-reminder> 块
            ContextProvider p1 = new ContextProvider() {
                @Override public boolean dynamicTail() { return true; }
                @Override public List<ContextFragment> fragments(ContextRequest req) {
                    return List.of(ContextFragment.reminder(ContextFragment.Layer.EVIDENCE, "memory",
                            ContextFragment.Trust.DATA, "记忆片段A"));
                }
            };
            ContextProvider p2 = new ContextProvider() {
                @Override public boolean dynamicTail() { return true; }
                @Override public List<ContextFragment> fragments(ContextRequest req) {
                    return List.of(ContextFragment.reminder(ContextFragment.Layer.TASK, "todo",
                            ContextFragment.Trust.DATA, "待办片段B"));
                }
            };
            ContextProvider curProvider = new ContextProvider() {
                @Override public List<ContextFragment> fragments(ContextRequest req) {
                    return List.of(new ContextFragment(ContextFragment.Layer.TASK, "history/USER_INPUT",
                            ContextFragment.Trust.TRANSCRIPT, List.of(new ContextFragment.Ref("user", "message:99")),
                            List.of(om.createObjectNode().put("role", "user").put("content", "当前问题"))));
                }
            };
            var builder = new ContextBuilder(om, List.of(p1, p2, curProvider));
            ContextPlan plan = builder.plan(
                    new ContextRequest("m", "sys", "s", false, "当前问题", 8000, null),
                    16_000, 1024, 99L, java.util.Set.of(99L));
            ArrayNode outMsgs = (ArrayNode) plan.fit(plan.body()).body().path("messages");
            // system + 合并后的单条 reminder + current = 3 条（而非 4 条）
            assertEquals(3, outMsgs.size(), "相邻动态提醒块应合并为单条 user 消息");
            assertTrue(outMsgs.get(1).path("content").asText().contains("记忆片段A"));
            assertTrue(outMsgs.get(1).path("content").asText().contains("待办片段B"));
        } finally {
            ds.destroy();
        }
    }

    @Test
    void codingCompactProtectsRealPromptInsteadOfMemoryReminderAndReadToolsAreParallelizable() {
        CodingContext ctx = new CodingContext(om, mock(CodingWorkspace.class), mock(CodingStore.class), new CodingProps());
        ObjectNode body = om.createObjectNode().put("model", "m");
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", "coding system");
        messages.addObject().put("role", "user").put("content", MemoryLiveContext.START + "\n<context-reminder>历史记忆</context-reminder>\n" + MemoryLiveContext.END);
        messages.addObject().put("role", "user").put("content", "核心编码需求：实现分布式锁并补齐单测");
        for (int i = 0; i < 12; i++) {
            messages.addObject().put("role", "assistant").put("content", "中间探索步骤 " + i + " " + "x".repeat(500));
            messages.addObject().put("role", "user").put("content", "继续执行步骤 " + i);
        }
        CodingDtos.Run run = mock(CodingDtos.Run.class);
        when(run.id()).thenReturn("run-1");

        ctx.compact(run, body, 6000);
        String after = body.path("messages").toString();
        assertTrue(after.contains("核心编码需求：实现分布式锁并补齐单测"),
                "CodingContext.compact 不得把 <rukksh-memory> 误判为首条需求而丢弃真正的 run.prompt()");

        // 只读查询工具应默认可并行，写/执行/交互控制工具保持串行
        ToolRegistry registry = new ToolRegistry(List.of(), om);
        assertTrue(registry.isParallelizable("search_vector_chunks"));
        assertTrue(registry.isParallelizable("read_document"));
        assertTrue(registry.isParallelizable("recall_memory"));
        assertTrue(registry.isParallelizable("search_web"));
        assertFalse(registry.isParallelizable("run_command"));
        assertFalse(registry.isParallelizable("write_todos"));
        assertFalse(registry.isParallelizable("set_turn_steps"));
        assertFalse(registry.isParallelizable("request_user_input"));
    }

    @Test
    void sceneForkAndSettleIsolatesVerboseBattleAndRestoresMainlineWithoutLosingPrefix() throws Exception {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            var sessions = new HubSessionStore(jdbc);
            sessions.insert("rp-session", "跑团主线");
            var messages = new ChatMessageStore(jdbc);
            var turns = new TurnStore(jdbc);
            var scenes = new ChatScenes(jdbc, new ChatLiveStore(), mock(SessionEventBus.class));
            var sources = new ChatContextSources(jdbc, om);
            var ingest = mock(cc.ginpika.rukksh.ai.memory.MemoryIngest.class);

            // 1) 开关控制：普通会话默认关，创作项目自动开，或用户手动打开
            assertFalse(scenes.isSceneForkEnabled("rp-session", false));
            assertTrue(scenes.isSceneForkEnabled("rp-session", true));
            scenes.setSceneForkEnabled("rp-session", true);
            assertTrue(scenes.isSceneForkEnabled("rp-session", false));

            // 2) 主线跑 2 轮
            long u1 = messages.insert("rp-session", "user", "队伍抵达银霜城外", null, null, null, null, null);
            long a1 = messages.insert("rp-session", "assistant", "城门守卫要求出示通行证。", null, null, null, null, null);
            long t1 = turns.begin("rp-session", TurnTrigger.Source.USER_INPUT, u1, null, null);
            turns.complete(t1, a1);

            // 3) 模型通过 manage_scene 自主分叉战斗副本
            MemoryExec rpExec = MemoryExec.chat("builtin", "novel-1", "rp-session", null, "turn-1", MemoryIdentity.FICTION);
            String forkResp = scenes.runTool("rp-session",
                    om.readTree("{\"action\":\"fork\",\"name\":\"城门遭遇战\",\"role_prompt\":\"战斗裁判\",\"inherit_turns\":4}"),
                    rpExec, ingest, false);
            assertTrue(forkResp.contains("\"status\":\"forked\""));
            var active = scenes.active("rp-session");
            assertNotNull(active);
            assertNotNull(active.parentContext());
            assertTrue(active.parentContext().contains("队伍抵达银霜城外"), "副本应只读承接主线近期上下文");

            // 4) 战斗副本内产生冗长战斗描写（归属 battle sceneId）
            long bu = messages.insert("rp-session", "user", "我拔剑迎战！", null, null, null, null, null);
            long ba = messages.insert("rp-session", "assistant", "【冗长战斗描写】剑气纵横三千字……", null, null, null, null, null);
            long bt = turns.begin("rp-session", TurnTrigger.Source.USER_INPUT, bu, null, active.id());
            turns.complete(bt, ba);

            // 5) 模型结算战斗：merge_summary 回写精炼结果，不推进主线边界，不丢主线历史
            String settleResp = scenes.runTool("rp-session",
                    om.readTree("{\"action\":\"settle\",\"mode\":\"merge_summary\",\"outcome\":\"主角击退伏兵，左臂轻伤，缴获银钥匙。\"}"),
                    rpExec, ingest, false);
            assertTrue(settleResp.contains("\"status\":\"settled\""));
            assertNull(scenes.active("rp-session"));
            assertEquals(0L, scenes.segmentBoundary("rp-session"), "副本结算不得推进主线边界，确保主线历史与 KV Cache 完整留存");

            var mainlineIds = sources.segmentMessageIds("rp-session", "builtin", null, null, scenes.segmentBoundary("rp-session"));
            assertTrue(mainlineIds.contains(u1) && mainlineIds.contains(a1), "主线原对话必须完整保留");
            assertFalse(mainlineIds.contains(bu) || mainlineIds.contains(ba), "战斗副本内的冗长过程必须彻底隔离出主线");
            var mergedRow = messages.listBySession("rp-session").stream()
                    .filter(m -> "scene_summary".equals(m.kind())).findFirst().orElseThrow();
            assertTrue(mainlineIds.contains(mergedRow.id()), "精炼结算消息必须出现在主线可见集合中");
            assertTrue(mergedRow.content().contains("缴获银钥匙"));
            verify(ingest).tapExec(eq(rpExec), contains("城门遭遇战"), contains("缴获银钥匙"));

            // 6) 再分叉一个日常副本并选择 discard：彻底丢弃，主线零新增
            int beforeCount = messages.listBySession("rp-session").size();
            scenes.runTool("rp-session", om.readTree("{\"action\":\"fork\",\"name\":\"酒馆日常\"}"), rpExec, ingest, false);
            String discardResp = scenes.runTool("rp-session",
                    om.readTree("{\"action\":\"settle\",\"mode\":\"discard\"}"), rpExec, ingest, false);
            assertTrue(discardResp.contains("\"mode\":\"discard\""));
            assertEquals(beforeCount, messages.listBySession("rp-session").size());
        } finally {
            ds.destroy();
        }
    }

    @Test
    void personalTodoToolNoLongerRequiresVerbatimBasisAndRuntimeClipsOversizeToolOutput() throws Exception {
        var todoTool = new cc.ginpika.rukksh.ai.core.tool.todo.ManagePersonalTodosTool();
        assertNull(todoTool.validate(om.readTree("{\"action\":\"create\",\"title\":\"买牛奶\"}")),
                "个人待办工具不应强制要求逐字引用 basis");
        assertFalse(todoTool.parameters(om).path("required").toString().contains("basis"));

        String huge = "HEAD_MARKER_" + "x".repeat(40_000) + "_TAIL_MARKER";
        String clipped = cc.ginpika.rukksh.ai.runtime.ContextWindowManager.clipToolOutput(huge, 4000);
        assertTrue(clipped.length() < 4200);
        assertTrue(clipped.contains("HEAD_MARKER_"));
        assertTrue(clipped.contains("_TAIL_MARKER"));
    }

    @Test
    void graphMemoryTwoHopRecallAndEntityTimelineEvolutionWorkWithFictionIsolation() throws Exception {
        var ds = TestSqliteDb.dataSource();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            var graph = new MemoryGraphStore(jdbc);
            var items = graph.claims();

            var exec = MemoryExec.chat("a1", "p-graph", "s1", null, "t1", MemoryIdentity.REAL);
            var own = new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L1", "p-graph", "s1", null, "a1");
            var gov = new MemoryItemStore.Governance("a1", "extracted", "confirmed", "normal", MemoryIdentity.REAL);

            long c1 = items.insert(own, gov, "fact", "Redis 缓存层", "Redis 负责承载登录会话缓存", 0.95, "auto", null, null);
            graph.triples(c1, om.readTree("[{\"subject\":\"Redis\",\"predicate\":\"承载\",\"object\":\"会话缓存\"}]"));

            long c2 = items.insert(own, gov, "fact", "会话过期机制", "会话缓存关联 JWT 刷新令牌校验", 0.95, "auto", null, null);
            graph.triples(c2, om.readTree("[{\"subject\":\"会话缓存\",\"predicate\":\"驱动\",\"object\":\"令牌刷新\"}]"));

            long c3 = items.insert(own, gov, "decision", "续期策略", "令牌刷新采用 7 天滑动续期", 0.95, "auto", null, null);
            graph.triples(c3, om.readTree("[{\"subject\":\"令牌刷新\",\"predicate\":\"采用\",\"object\":\"滑动续期\"}]"));

            // 取代旧决策形成演化历史
            long c3New = items.insert(own, gov, "decision", "续期策略", "令牌刷新改为 14 天滑动续期", 0.98, "auto", null, null);
            graph.triples(c3New, om.readTree("[{\"subject\":\"令牌刷新\",\"predicate\":\"采用\",\"object\":\"14天续期\"}]"));
            items.supersede(c3, c3New);

            // 虚构世界同名实体不得跨入现实两跳图谱
            var fictionOwn = new MemoryItemStore.Ownership(null, "PROJECT", "PROJECT", "L1", "p-rpg", "s-rp", null, "a1");
            var fictionGov = new MemoryItemStore.Governance("a1", "extracted", "confirmed", "normal", MemoryIdentity.FICTION);
            long cFiction = items.insert(fictionOwn, fictionGov, "fact", "剧情设定", "Redis 是赛博城邦里的黑客代号", 0.95, "auto", null, null);
            graph.triples(cFiction, om.readTree("[{\"subject\":\"Redis\",\"predicate\":\"代号\",\"object\":\"黑客\"}]"));

            // 无关 1 跳噪声（余弦极低，绝不能靠图谱绕过语义门控）
            long cNoise = items.insert(own, gov, "fact", "茶水间通知", "楼下咖啡机本周检修", 0.95, "auto", null, null);
            graph.triples(cNoise, om.readTree("[{\"subject\":\"Redis\",\"predicate\":\"旁白\",\"object\":\"咖啡机\"}]"));

            // 验证两跳图谱扩展：从 c1(Redis) → Hop1 c2(会话缓存) → Hop2 c3New(14天滑动续期)
            var hops = graph.relatedWithHops(exec, List.of(c1), 16);
            assertEquals(1, hops.get(c2), "c2 应为一跳直连邻接");
            assertEquals(2, hops.get(c3New), "c3New 应为二跳联想邻接");
            assertFalse(hops.containsKey(cFiction), "虚构世界实体绝不能泄露到现实图谱召回");

            // 验证 MemoryItemRecall 在向量在线时：c3New(cos=0.26 < minScore=0.30) 凭二跳图谱加成(+0.07)被召回，
            // 而低语义无关邻居 cNoise(cos=0.05) 仍被严格挡在门控之外
            var vectors = new MemoryItemEmbeddingStore(jdbc);
            vectors.save(c1, "test-embed", new float[]{1.0f, 0.0f});
            vectors.save(c2, "test-embed", new float[]{0.22f, 0.975f});
            vectors.save(c3New, "test-embed", new float[]{0.26f, 0.965f});
            vectors.save(cNoise, "test-embed", new float[]{0.05f, 0.998f});
            var embedding = mock(EmbeddingClient.class);
            when(embedding.configured()).thenReturn(true);
            when(embedding.model()).thenReturn("test-embed");
            when(embedding.embed(anyString())).thenReturn(java.util.Optional.of(new float[]{1.0f, 0.0f}));
            var recall = new MemoryItemRecall(items, vectors, embedding, new MemoryProps());
            var hits = recall.recall(exec, "Redis", null, 10);
            var hitIds = hits.stream().map(h -> h.item().id()).toList();
            assertTrue(hitIds.contains(c1));
            assertTrue(hitIds.contains(c2), "1 跳语义相关邻居 c2 应被图谱加成召回");
            assertTrue(hitIds.contains(c3New), "2 跳语义相关邻居 c3New 应被二跳图谱加成召回");
            assertFalse(hitIds.contains(cNoise), "低语义无关邻居 cNoise 不得绕过门控");
            assertFalse(hitIds.contains(cFiction));

            // 验证实体演化时间线：查「令牌刷新」同时看到 active 新决策 + superseded 旧决策 + 邻居实体
            var timeline = graph.entityTimeline("令牌刷新", 20).orElseThrow();
            assertEquals("令牌刷新", timeline.entity().name());
            assertTrue(timeline.claims().stream().anyMatch(e -> e.id() == c3New && "active".equals(e.status())));
            assertTrue(timeline.claims().stream().anyMatch(e -> e.id() == c3 && "superseded".equals(e.status())));
            assertFalse(timeline.neighbors().isEmpty(), "实体时间线应包含一跳图谱邻居");
        } finally {
            ds.destroy();
        }
    }
}
