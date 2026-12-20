package cc.ginpika.rukksh.ai.memory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.*;
import cc.ginpika.rukksh.config.MemoryProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/** 用实际 schema 和 SQLite 验证架构边界，而非仅对照策略函数自身。 */
class MemoryArchitectureRegressionTest {
    static final class Fixture implements AutoCloseable {
        final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        final JdbcTemplate jdbc = new JdbcTemplate(ds);
        final MemoryRevisionStore revisions;
        final MemoryItemStore items;
        final MemoryPublisher publisher;
        final MemoryItemEmbeddingStore vectors;
        Fixture() throws Exception {
            ScriptUtils.executeSqlScript(ds.getConnection(), new ClassPathResource("schema.sql"));
            revisions = new MemoryRevisionStore(jdbc);
            items = new MemoryItemStore(jdbc, revisions);
            publisher = new MemoryPublisher(new MemoryShareStore(jdbc), new MemoryHandoffStore(jdbc),
                    new MemoryPromotionStore(jdbc), items);
            vectors = new MemoryItemEmbeddingStore(jdbc);
        }
        long item(String owner, String layer, String project, String agent, String session,
                  String scope, String body, String retention) {
            java.util.function.Supplier<Long> write = () -> items.insert(new MemoryItemStore.Ownership(null, owner,
                            owner.equals("USER") ? "USER_PROFILE" : owner.equals("TASK") ? "TASK_EPISODIC" : owner,
                            layer, project, session, null, agent),
                    new MemoryItemStore.Governance(agent, "real", "explicit", retention, MemoryIdentity.REAL),
                    scope, body, body, 0.9, "manual", null,
                    MemoryEvidence.ref("chat_message", 1, body));
            return "directive".equals(scope) ? MemoryScopeCtx.run(human(), write) : write.get();
        }
        public void close() { ds.destroy(); MemoryLiveContext.clear(); }
    }
    static MemoryExec exec(String agent, String project, String session) {
        return MemoryExec.chat(agent, project, session, 10L, "turn", MemoryIdentity.REAL);
    }
    static MemoryExec human() {
        return new MemoryExec("owner", null, null, null, null, MemorySurface.SYSTEM, true, null, MemoryIdentity.REAL);
    }

    @Test void projectLayersDoNotBypassIsolationOrPublication() throws Exception {
        try (var f = new Fixture()) {
            f.item("PROJECT", "L2", "p", "a", "s1", "method", "私有方法", "normal");
            f.item("PROJECT", "L3", "p", "a", "s1", "fact", "临时事实", "normal");
            long l4 = f.item("PROJECT", "L4", "p", "a", "s1", "knowledge", "交接", "long");
            assertEquals(0, f.items.visible(exec("b", "p", "s2"), null, 50).size());
            long share = f.publisher.publish(l4, "agent", "b", null);
            assertEquals(List.of(l4), f.items.visible(exec("b", "p", "s2"), null, 50).stream().map(MemoryItemStore.ItemRow::id).toList());
            f.publisher.revoke(share);
            assertTrue(f.items.visible(exec("b", "p", "s2"), null, 50).isEmpty());
        }
    }
    @Test void eventsAreBoundToSessionAndLegacyEventsAreHumanOnly() throws Exception {
        try (var f = new Fixture()) {
            var events = new MemoryEventStore(f.jdbc);
            events.append(exec("a", "p", "s1"), "one", "chat", "user", null, "秘密", "chat_message", 1);
            events.append("legacy", "chat", "user", null, "历史", "chat_message", 2);
            assertTrue(events.window(MemoryExec.chat("b", "other", "s2", null, false), null, null, null, null, List.of(), 10).isEmpty());
            assertEquals(1, events.window(exec("a", "p", "s1"), null, null, null, null, List.of(), 10).size());
            assertEquals(2, events.recent(10).size());
            assertTrue(events.window(MemoryExec.none(), null, null, null, null, List.of(), 10).isEmpty());
        }
    }
    @Test void protectedEntriesSurviveCandidateFloodAndMissingEmbedding() throws Exception {
        try (var f = new Fixture()) {
            long profile = f.item("USER", "L1", null, null, null, "profile", "使用 Java", "long");
            long rule = f.item("USER", "L1", null, null, null, "directive", "不能覆盖已确认决策", "long");
            for (int i = 0; i < 230; i++) { f.item("PROJECT", "L3", "p", "a", "s1", "episode", "剧情" + i, "normal"); }
            var embedding = mock(EmbeddingClient.class);
            var recall = new MemoryItemRecall(f.items, f.vectors, embedding, new MemoryProps());
            var result = recall.recall(exec("a", "p", "s1"), "查询", null, 1);
            assertEquals(java.util.Set.of(profile, rule), result.stream().map(h -> h.item().id()).collect(java.util.stream.Collectors.toSet()));
            assertEquals(2, recall.visible(exec("a", "p", "s1"), 1).size());
        }
    }
    @Test void unrankedTailCannotDisplaceRerankedEvidenceInSnapshot() throws Exception {
        try (var f = new Fixture()) {
            var props = new MemoryProps();
            props.setMinScore(0.01);
            props.setTopK(1);
            for (int i = 1; i <= 25; i++) {
                f.item("PROJECT", "L1", "p", null, null, "fact", "数据库连接池方案 " + i, "normal");
            }
            var recall = new MemoryItemRecall(f.items, f.vectors, mock(EmbeddingClient.class), props);
            var winner = new java.util.concurrent.atomic.AtomicReference<String>();
            recall.setRerank((query, docs) -> {
                assertEquals(20, docs.size());
                winner.set(docs.getLast());
                double[] scores = new double[docs.size()];
                scores[19] = 0.16;
                return java.util.Optional.of(scores);
            });
            var builder = new MemorySnapshotBuilder(recall, new MemorySnapshotStore(f.jdbc),
                    mock(WorkingSetService.class), props);
            var snap = builder.build(exec("a", "p", "s"), "数据库连接池", "rank", true);
            assertEquals(1, snap.items().size());
            assertTrue(winner.get().contains("[id=" + snap.itemIds().getFirst() + "]"));
        }
    }

    @Test void learnedPreferencesNeedRelevanceWhileManualProfilesRemainAvailable() throws Exception {
        try (var f = new Fixture()) {
            var scope = exec("a", null, "s");
            long manual = f.item("USER", "L1", null, null, null, "profile", "名字小林", "normal");
            long soft = MemoryScopeCtx.run(scope, () -> f.items.insertPersonal(
                    new MemoryItemStore.Ownership(null, "USER", "USER_PROFILE", "L1", null, null, null, null),
                    new MemoryItemStore.Governance("a", "inferred", "inferred", "normal", MemoryIdentity.REAL),
                    "profile", "饮品口味", "拿铁咖啡不要糖", 0.9, "auto", System.currentTimeMillis() + 60000, "[]"));
            var recall = new MemoryItemRecall(f.items, f.vectors, mock(EmbeddingClient.class), new MemoryProps());
            assertEquals(List.of(manual), recall.visible(scope, 10).stream().map(MemoryItemStore.ItemRow::id).toList());
            assertFalse(recall.recall(scope, "数据库连接池", null, 6).stream().anyMatch(h -> h.item().id() == soft));
            assertTrue(recall.recall(scope, "拿铁咖啡", null, 6).stream().anyMatch(h -> h.item().id() == soft));
        }
    }

    @Test void disabledEventWriterSkipsGraphAndLegacyProjections() throws Exception {
        try (var f = new Fixture()) {
            var props = new MemoryProps();
            props.setEnabled(false);
            props.setLegacyEventStore(true);
            var writer = new MemoryWriter(new MemoryEventStore(f.jdbc), mock(MemoryEmbeddingWriter.class));
            var graph = new cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore(f.jdbc);
            org.springframework.test.util.ReflectionTestUtils.setField(writer, "graph", graph);
            org.springframework.test.util.ReflectionTestUtils.setField(writer, "memoryProps", props);
            writer.onChatMessage(exec("a", null, "s"), 1, "user", "会话", "临时消息");
            props.setEnabled(true);
            writer.onChatMessage(exec("a", null, "s"), 2, "user", "会话", "可保留消息");
            assertEquals(List.of("可保留消息"), f.jdbc.queryForList("SELECT payload FROM graph_episode", String.class));
            assertEquals(List.of("可保留消息"), f.jdbc.queryForList("SELECT payload FROM memory_event", String.class));
        }
    }

    @Test void missingEmbeddingsKeepLexicalHitsAndMalformedRerankFallsBackToFusion() throws Exception {
        try (var f = new Fixture()) {
            var session = exec("a", "p", "s");
            f.item("PROJECT", "L1", "p", null, null, "fact", "数据库一号", "normal");
            f.item("PROJECT", "L1", "p", null, null, "fact", "数据库二号", "normal");
            var embedding = mock(EmbeddingClient.class);
            when(embedding.configured()).thenReturn(true);
            when(embedding.model()).thenReturn("fixture");
            when(embedding.embed("数据库")).thenReturn(java.util.Optional.of(new float[]{1, 0}));
            var recall = new MemoryItemRecall(f.items, f.vectors, embedding, new MemoryProps());
            var baseline = recall.recall(session, "数据库", null, 5);
            assertEquals(2, baseline.size());
            recall.setRerank((query, docs) -> java.util.Optional.of(new double[]{0.95, Double.NaN}));
            assertEquals(baseline.stream().map(h -> h.item().id()).toList(),
                    recall.recall(session, "数据库", null, 5).stream().map(h -> h.item().id()).toList());
        }
    }

    @Test void episodeRetentionIsIndependentAndLongRetentionIsRespected() throws Exception {
        try (var f = new Fixture()) {
            long other = f.item("AGENT", "L2", null, "b", null, "episode", "重要旧事件", "normal");
            long permanent = f.item("AGENT", "L2", null, "a", null, "episode", "长期保留", "long");
            for (int i = 0; i < 5; i++) { f.item("PROJECT", "L3", "novel", "a", "s1", "episode", "小说" + i, "normal"); }
            var props = new MemoryProps(); props.setEpisodeMax(2);
            assertEquals(3, new MemoryConsolidator(props, f.items).consolidate());
            assertEquals("active", f.items.findById(other).orElseThrow().status());
            assertEquals("active", f.items.findById(permanent).orElseThrow().status());
        }
    }
    @Test void identicalTaskBodiesHaveIndependentFingerprints() throws Exception {
        try (var f = new Fixture()) {
            long a = f.item("TASK", "L3", null, "a", "s1", "fact", "相同内容", "normal");
            long b = f.item("TASK", "L3", null, "a", "s2", "fact", "相同内容", "normal");
            assertNotEquals(f.items.findById(a).orElseThrow().fingerprint(), f.items.findById(b).orElseThrow().fingerprint());
            assertEquals(0, new MemoryConsolidator(new MemoryProps(), f.items).consolidate());
        }
    }
    @Test void updateInvalidatesVectorAndRejectsOldAsyncEmbedding() throws Exception {
        try (var f = new Fixture()) {
            long id = f.item("AGENT", "L2", null, "a", null, "method", "旧内容", "normal");
            String oldFp = f.items.findById(id).orElseThrow().fingerprint();
            assertTrue(f.vectors.saveVersion(id, "m", new float[]{1,0}, 0));
            assertEquals(1, f.items.updateContentCas(id, "new", "新内容", 0));
            assertNotEquals(oldFp, f.items.findById(id).orElseThrow().fingerprint());
            assertTrue(f.vectors.byItemIds("m", List.of(id)).isEmpty());
            assertFalse(f.vectors.saveVersion(id, "m", new float[]{1,0}, 0));
            assertEquals(id, f.vectors.itemsMissing("m", 10).get(0).id());
            assertTrue(f.revisions.byItem(id, 10).get(0).beforeJson().contains("旧内容"));
        }
    }
    @Test void profileCandidateCarriesIndependentEvidenceAndExpiry() throws Exception {
        try (var f = new Fixture()) {
            var candidates = new MemoryCandidateStore(f.jdbc);
            var revocations = new MemoryRevocationStore(f.jdbc);
            var profiles = new UserProfileService(candidates, revocations, f.items, mock(MemoryItemEmbeddingWriter.class));
            long expiry = System.currentTimeMillis() + 100000;
            String refs = MemoryEvidence.ref("chat_message", 1, "我使用 Java");
            long id = profiles.submit(exec("a", null, "s1"), "profile", null, "使用 Java", "explicit", refs, expiry);
            profiles.submit(exec("a", null, "s1"), "profile", null, "使用 Java", "explicit", refs, expiry);
            assertEquals(1, candidates.findById(id).orElseThrow().evidenceCount());
            long approved = profiles.approve(id);
            assertEquals(expiry, f.items.findById(approved).orElseThrow().validUntil());
            var fiction = new MemoryExec(null,"a","novel","s1",null,MemorySurface.CHAT,false,null,MemoryIdentity.FICTION);
            assertNull(profiles.submit(fiction, "profile", null, "角色偏好", "explicit", refs));
            assertEquals("L2", MemoryExtractor.ownershipFor(exec("a", "p", "s1"), "method").layer());
            assertEquals("L2", MemoryExtractor.ownershipFor(exec("a", "p", "s1"), "fact", true).layer());
            assertEquals("L3", MemoryExtractor.ownershipFor(exec("a", "p", "s1"), "fact", false).layer());
            assertEquals("L3", MemoryExtractor.ownershipFor(exec("a", "p", "s1"), "checkpoint", true).layer());
        }
    }
    @Test void sharedAuthorityAndOtherSessionCannotBeEditedByAgent() throws Exception {
        try (var f = new Fixture()) {
            for (String layer : List.of("L1", "L3", "L4")) {
                long id = f.item("PROJECT", layer, "p", "a", "s1", "fact", "内容" + layer, "normal");
                assertFalse(MemoryEditService.canEdit(exec("a", "p", "s2"), f.items.findById(id).orElseThrow()));
            }
            long temporary = f.item("PROJECT", "L3", "p", "a", "s1", "fact", "待确认", "normal");
            assertEquals(1, f.publisher.confirmProject(temporary, 0));
            assertEquals("L1", f.items.findById(temporary).orElseThrow().layer());
        }
    }
    @Test void revokedHandoffsDisappearAndTransitionsAreAuthorized() throws Exception {
        try (var f = new Fixture()) {
            long id = f.item("AGENT", "L2", null, "a", null, "method", "交接内容", "normal");
            var handoff = f.publisher.handoff(id, "agent", "b", null);
            assertThrows(IllegalArgumentException.class, () -> f.publisher.move(exec("c",null,"s"), handoff[1], "accepted"));
            assertThrows(IllegalStateException.class, () -> f.publisher.move(exec("b",null,"s"), handoff[1], "done"));
            f.publisher.revoke(handoff[0]);
            assertTrue(f.publisher.inbox(exec("b",null,"s"),10).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> f.publisher.move(exec("b",null,"s"), handoff[1], "accepted"));
        }
    }
    @Test void forgettingBlocksRelearningAndInvalidPromotionIsRejected() throws Exception {
        try (var f = new Fixture()) {
            long id = f.item("AGENT", "L2", null, "a", null, "method", "应忘掉", "normal");
            var edit = new MemoryEditService(f.items, mock(MemoryItemRecall.class), new MemoryRevocationStore(f.jdbc), f.publisher);
            assertTrue(edit.forget(exec("a",null,"s1"),id,null,"用户要求").ok());
            assertTrue(f.items.relearnBlocked(f.items.findById(id).orElseThrow().fingerprint()));
            long active = f.item("AGENT", "L2", null, "a", null, "method", "私有经验", "normal");
            long promotion = f.publisher.promote(active,"L1",1,null);
            assertThrows(IllegalArgumentException.class, () -> f.publisher.applyPromotion(promotion));
            assertEquals("L2", f.items.findById(active).orElseThrow().layer());
        }
    }
    @Test void immutableReplayAndLiveRevocationKeepTheirDifferentSemantics() throws Exception {
        try (var f = new Fixture()) {
            long id = f.item("USER","L1",null,null,null,"directive","旧规则","long");
            var scope = exec("a",null,"s1");
            var snapshot = new MemorySnapshot("turn",scope,1,List.of(f.items.findById(id).orElseThrow()),List.of(),System.currentTimeMillis(),1000);
            var snapshots = new MemorySnapshotStore(f.jdbc); snapshots.save(snapshot,10);
            assertThrows(IllegalArgumentException.class, () -> f.items.updateContentCas(id, null, "未授权改写", 0));
            MemoryScopeCtx.run(human(), () -> f.items.updateContentCas(id, null, "新规则", 0));
            assertTrue(snapshots.find("turn").orElseThrow().contentJson().contains("旧规则"));
            var om = new ObjectMapper(); var messages = om.createArrayNode();
            messages.addObject().put("role","system").put("content",MemoryLiveContext.START+"旧规则"+MemoryLiveContext.END)
                    .set("_rukksh_memory",om.valueToTree(snapshot));
            MemoryLiveContext.begin(messages);
            var live = new MemoryLiveContext(f.items,new MemoryWorkStore(f.jdbc));
            MemoryScopeCtx.runVoid(scope, () -> live.refresh(messages));
            assertTrue(messages.toString().contains("新规则"));
            f.items.setStatus(id,"revoked");
            MemoryScopeCtx.runVoid(scope, () -> live.refresh(messages));
            assertFalse(messages.toString().contains("新规则"));
            assertFalse(messages.get(0).has("_rukksh_memory"));
        }
    }
    @Test void failedDistillationLeavesWorkAvailableForRetry() throws Exception {
        try (var f = new Fixture()) {
            var ingest = mock(MemoryIngest.class);
            when(ingest.distill(any(),anyString(),anyString())).thenReturn(CompletableFuture.completedFuture(false));
            var service = new WorkingSetService(new MemoryWorkStore(f.jdbc),ingest,new MemoryProps());
            var scope = exec("a","p","s1");
            long id = service.record(scope,"temp_conclusion",null,"待验证猜测",null,null);
            assertEquals(1, service.distill(scope));
            assertEquals(id, service.open(scope,10).get(0).id());
            assertTrue(service.open(null,10).isEmpty());
        }
    }

    @Test void lateExtractionAfterSessionCloseCannotReopenTaskMemory() throws Exception {
        try (var f = new Fixture()) {
            var scope = exec("a", "p", "s1");
            String refs = MemoryEvidence.ref("chat_message", 1, "收尾前的内容");
            f.items.closeSession(scope);
            long late = MemoryScopeCtx.run(scope, () -> f.items.insert(
                    MemoryExtractor.ownershipFor(scope, "checkpoint"),
                    new MemoryItemStore.Governance("a","inferred","inferred","normal",MemoryIdentity.REAL),
                    "checkpoint",null,"延迟写入",0.9,"auto",null,refs));
            assertEquals("archived", f.items.findById(late).orElseThrow().status());
        }
    }

    @Test void publicationRollsBackBothTablesWhenHandoffCreationFails() throws Exception {
        try (var f = new Fixture()) {
            long id = f.item("AGENT","L2",null,"a",null,"method","事务交接","normal");
            f.jdbc.execute("CREATE TRIGGER fail_handoff BEFORE INSERT ON memory_handoff BEGIN SELECT RAISE(ABORT,'test failure'); END");
            var proxy = new org.springframework.aop.framework.ProxyFactory(f.publisher);
            proxy.setProxyTargetClass(true);
            proxy.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(f.ds),
                    new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
            var service = (MemoryPublisher) proxy.getProxy();
            assertThrows(RuntimeException.class, () -> service.handoff(id,"agent","b",null));
            assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM memory_share",Integer.class));
            assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM memory_handoff",Integer.class));
        }
    }

    @Test void extractionUsesRealUserQuoteAndHonorsTombstones() throws Exception {
        try (var f = new Fixture()) {
            var settings = mock(cc.ginpika.rukksh.config.SettingsService.class);
            when(settings.chatModel()).thenReturn(new cc.ginpika.rukksh.config.ModelTarget("local","test","stub"));
            var client = mock(cc.ginpika.rukksh.ai.llm.OpenAiChatClient.class);
            String output = "[{\"scope\":\"profile\",\"body\":\"使用Java\",\"confidence\":0.9,\"evidence_quote\":\"我使用Java\"},"
                    + "{\"scope\":\"method\",\"body\":\"应忘掉的方法\",\"confidence\":0.9}]";
            when(client.chat(any(),anyList(),anyString())).thenReturn(
                    new cc.ginpika.rukksh.ai.llm.OpenAiChatClient.Completion(output,null,null));
            var candidates = new MemoryCandidateStore(f.jdbc);
            var revocations = new MemoryRevocationStore(f.jdbc);
            var vectors = mock(MemoryItemEmbeddingWriter.class);
            var profiles = new UserProfileService(candidates, revocations, f.items, vectors);
            // 1) 严格治理模式（personalMode=false）：画像走 pending 候选审批，墓碑仍拦截已遗忘方法
            var strictProps = new MemoryProps();
            strictProps.setPersonalMode(false);
            var strictExtractor = new MemoryExtractor(strictProps,settings,client,new ObjectMapper(),f.items,vectors,profiles,revocations,
                    new MemoryRetractionStore(f.jdbc, f.items, candidates));
            var scope = exec("a",null,"s1");
            revocations.add(null,MemoryVocabulary.fingerprint("AGENT",null,"a","AGENT","method","应忘掉的方法"),"忘掉",false);
            assertTrue(strictExtractor.extractConversationAsync(scope, "我使用Java", true,
                    MemoryEvidence.userInput(1, "我使用Java", System.currentTimeMillis())).join());
            var candidate = candidates.listByStatus("pending").get(0);
            assertEquals("explicit",candidate.evidenceLevel());
            assertEquals(0,f.items.listAll().size(),"已遗忘的方法没有被重建，严格模式下画像尚未批准");
            assertEquals("USER",f.items.findById(profiles.approve(candidate.id())).orElseThrow().owner());

            // 2) 个人模式下单条消息即使模型识别为明确请求，也只生成会话记录和待审候选。
            var personalExtractor = new MemoryExtractor(new MemoryProps(),settings,client,new ObjectMapper(),f.items,vectors,profiles,revocations,
                    new MemoryRetractionStore(f.jdbc, f.items, candidates));
            when(client.chat(any(),anyList(),anyString())).thenReturn(
                    new cc.ginpika.rukksh.ai.llm.OpenAiChatClient.Completion(
                            "[{\"scope\":\"profile\",\"title\":\"回答语言\",\"body\":\"偏好简洁中文回答\",\"confidence\":0.9,\"requested\":true,\"evidence_quote\":\"简洁中文\"},"
                            + "{\"scope\":\"method\",\"body\":\"应忘掉的方法\",\"confidence\":0.9}]", null, null));
            long now = System.currentTimeMillis();
            assertTrue(personalExtractor.extractConversationAsync(scope, "简洁中文", true,
                    MemoryEvidence.userInput(2, "简洁中文", now)).join());
            assertTrue(f.items.visible(exec("a", null, "s1"), null, 20).stream()
                    .anyMatch(it -> "L2".equals(it.layer()) && it.body().contains("偏好简洁中文回答")));
            assertTrue(f.items.visible(exec("a", null, "s2"), null, 20).stream()
                    .noneMatch(it -> it.body().contains("偏好简洁中文回答")));
            assertTrue(candidates.listByStatus("pending").stream().anyMatch(it -> it.body().contains("偏好简洁中文回答")));
            assertTrue(f.items.listAll().stream().noneMatch(it -> it.body().contains("应忘掉的方法")),
                    "面向个人模式依然严格遵守显式遗忘墓碑");
        }
    }

    @Test void extractionRequiresPerClaimUserEvidenceAndHumanApproval() throws Exception {
        try (var f = new Fixture()) {
            var settings = mock(cc.ginpika.rukksh.config.SettingsService.class);
            when(settings.chatModel()).thenReturn(new cc.ginpika.rukksh.config.ModelTarget("local", "test", "fixture"));
            var client = mock(cc.ginpika.rukksh.ai.llm.OpenAiChatClient.class);
            when(client.chat(any(), anyList(), eq("memory-extract"))).thenReturn(
                    new cc.ginpika.rukksh.ai.llm.OpenAiChatClient.Completion("""
                            [
                              {"scope":"directive","title":"单位","body":"使用摄氏度","confidence":0.99,
                               "evidence_quote":"以后固定用摄氏度"},
                              {"scope":"directive","body":"使用华氏度","confidence":0.99,
                               "evidence_quote":"只能使用华氏度"},
                              {"scope":"directive","body":"始终用表格","confidence":0.99,"evidence_quote":""},
                              {"scope":"profile","body":"爱吃甜食","confidence":0.99,"evidence_quote":""}
                            ]
                            """, null, null));
            var candidates = new MemoryCandidateStore(f.jdbc);
            var revocations = new MemoryRevocationStore(f.jdbc);
            var embeddings = mock(MemoryItemEmbeddingWriter.class);
            var profiles = new UserProfileService(candidates, revocations, f.items, embeddings);
            var extractor = new MemoryExtractor(new MemoryProps(), settings, client, new ObjectMapper(), f.items,
                    embeddings, profiles, revocations, new MemoryRetractionStore(f.jdbc, f.items, candidates));
            var scope = exec("a", null, "s1");
            long now = System.currentTimeMillis();
            String refs = MemoryEvidence.merge(MemoryEvidence.userInput(11, "记住，以后固定用摄氏度。", now),
                    MemoryEvidence.ref("chat_message", 12, "只能使用华氏度", now));
            assertTrue(extractor.extractConversationAsync(scope, "记住，以后固定用摄氏度。", true, refs).join());
            assertTrue(f.items.listAll().isEmpty());
            var pending = candidates.listByStatus("pending");
            assertEquals(1, pending.size());
            var candidate = pending.getFirst();
            assertEquals("使用摄氏度", candidate.body());
            assertEquals(java.util.Set.of("chat_message:11"), MemoryEvidence.references(candidate.evidenceRefs()));
            assertThrows(IllegalStateException.class,
                    () -> MemoryScopeCtx.run(scope, () -> profiles.approve(candidate.id())));

            var ownership = new MemoryItemStore.Ownership(null, "USER", "USER_PROFILE", "L1", null, null, null, null);
            var governance = new MemoryItemStore.Governance("a", "real", "explicit", "long", MemoryIdentity.REAL);
            assertThrows(IllegalArgumentException.class, () -> f.items.insert(
                    ownership, governance, "directive", "单位", "使用摄氏度", 0.9, "manual", null, null));
            long oldRuleId = MemoryScopeCtx.run(human(), () -> f.items.insert(
                    ownership, governance, "directive", "单位", "使用摄氏度", 0.9, "manual", null, null));
            f.jdbc.update("UPDATE graph_claim SET source = 'auto' WHERE id = ?", oldRuleId);
            assertFalse(f.items.findById(oldRuleId).orElseThrow().isConfirmedDirective());
            long id = MemoryScopeCtx.run(human(), () -> profiles.approve(candidate.id()));
            var confirmed = f.items.findById(id).orElseThrow();
            assertTrue(confirmed.isConfirmedDirective());
            assertEquals("archived", f.items.findById(oldRuleId).orElseThrow().status());
            assertEquals("USER", f.revisions.byItem(id, 10).getFirst().actorKind());
            assertFalse(MemoryEditService.canEdit(scope, confirmed, true));
            assertThrows(IllegalArgumentException.class, () -> MemoryScopeCtx.run(scope,
                    () -> f.items.updateContentCas(id, confirmed.title(), "旧版复写", confirmed.version())));
        }
    }

    @Test void completingChildTaskDoesNotArchiveItsParentSession() throws Exception {
        try (var f = new Fixture()) {
            long one = f.items.insert(new MemoryItemStore.Ownership(null,"PROJECT","PROJECT","L3","p","s",1L,"a"),
                    new MemoryItemStore.Governance("a","real","explicit","normal",MemoryIdentity.REAL),"fact",null,"子任务",0.9,"manual",null,null);
            long two = f.items.insert(new MemoryItemStore.Ownership(null,"PROJECT","PROJECT","L3","p","s",2L,"a"),
                    new MemoryItemStore.Governance("a","real","explicit","normal",MemoryIdentity.REAL),"fact",null,"父任务",0.9,"manual",null,null);
            f.items.closeTask(new MemoryExec(null,"a","p",null,1L,MemorySurface.SUBAGENT,false,null,MemoryIdentity.REAL));
            assertEquals("archived",f.items.findById(one).orElseThrow().status());
            assertEquals("active",f.items.findById(two).orElseThrow().status());
        }
    }

    @Test void subagentAndParallelToolsInheritFictionIdentity() throws Exception {
        var parent = new MemoryExec(null,"a","novel","s",1L,MemorySurface.CHAT,false,"t",MemoryIdentity.FICTION);
        var service = new cc.ginpika.rukksh.agent.subagent.SubagentService(null,null,null,null,null,null,null,null,null,null);
        var method = service.getClass().getDeclaredMethod("memScope",String.class,String.class);
        method.setAccessible(true);
        MemoryScopeCtx.runVoid(parent, () -> {
            try {
                var child = (MemoryExec) method.invoke(service,"a","s");
                assertEquals("novel",child.projectId());
                assertEquals(MemoryIdentity.FICTION,child.identity());
                var om = new ObjectMapper();
                var call = om.createObjectNode(); call.putObject("function").put("name","test");
                var result = cc.ginpika.rukksh.agent.runtime.ToolBatch.run(List.of(call,call), name -> true,
                        ignored -> MemoryScopeCtx.get().projectId()+":"+MemoryScopeCtx.get().identity());
                assertEquals(List.of("novel:FICTION","novel:FICTION"),result);
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        assertNull(MemoryScopeCtx.get());
    }
}
