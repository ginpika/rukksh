package cc.ginpika.rukksh.ai.memory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.TestSqliteDb;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.store.*;
import cc.ginpika.rukksh.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class ConversationMemoryTest {
    final org.springframework.jdbc.datasource.SingleConnectionDataSource db = TestSqliteDb.dataSource();
    final JdbcTemplate jdbc = new JdbcTemplate(db);
    final MemoryProps props = new MemoryProps();
    final MemoryGraphStore graph = new MemoryGraphStore(jdbc);
    final MemoryItemStore items = graph.claims();
    final MemoryWorkStore work = new MemoryWorkStore(jdbc);
    final MemoryCandidateStore candidates = new MemoryCandidateStore(jdbc);
    final MemoryRevocationStore revocations = new MemoryRevocationStore(jdbc);
    final MemoryRetractionStore retractions = new MemoryRetractionStore(jdbc, items, candidates);
    final MemoryItemEmbeddingWriter embeddings = mock(MemoryItemEmbeddingWriter.class);
    final UserProfileService profiles = new UserProfileService(candidates, revocations, items, embeddings);
    final MemoryAccess access = new MemoryAccess(jdbc, props);
    final ConversationMemory memory = new ConversationMemory(work, retractions, props, access);
    final SettingsService settings = mock(SettingsService.class);
    final OpenAiChatClient client = mock(OpenAiChatClient.class);
    final ObjectMapper json = new ObjectMapper();
    final MemoryExtractor extractor = new MemoryExtractor(props, settings, client, json, items, embeddings,
            profiles, revocations, retractions);
    final MemoryIngest ingest = new MemoryIngest(props, extractor, new MemoryIngestStore(jdbc, graph));
    final WorkingSetService working = new WorkingSetService(work, ingest, props);
    final MemoryExec a = MemoryExec.chat("one", null, "a", "1", false);
    final MemoryExec b = MemoryExec.chat("one", null, "b", "2", false);
    final long now = System.currentTimeMillis();
    static final String PREF = "我喜欢用中文回答";

    @BeforeEach void setup() {
        when(settings.chatModel()).thenReturn(new ModelTarget("local","key","stub"));
        ReflectionTestUtils.setField(extractor, "retention",
                new MemoryRetentionReview(props, access, items, retractions, profiles, client, json));
        ReflectionTestUtils.setField(ingest, "access", access);
        ReflectionTestUtils.setField(ingest, "conversation", memory);
        for (var session : List.of("a","b")) {
            jdbc.update("INSERT INTO hub_session(id,agent_id,created_at) VALUES(?,'one',?)", session, now);
        }
    }
    @AfterEach void stop() { ingest.stop(); db.destroy(); }

    void turn(MemoryExec exec, long id, String input) {
        jdbc.update("INSERT OR IGNORE INTO chat_message(id,session_id,role,content,created_at) VALUES(?,?,'user',?,?)",
                id, exec.sessionId(), input, now);
        ingest.tap(exec.sessionId(), exec, input, "助手内容", MemoryEvidence.userInput(id, input, now));
    }

    @Test void personalTurnUsesExistingQueueImmediatelyUnlessDisabled() throws Exception {
        when(client.chat(any(),anyList(),eq("memory-extract"))).thenReturn(completion("[]"));
        ingest.start();
        turn(a,1,PREF);
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline && !"done".equals(jdbc.queryForObject(
                "SELECT state FROM graph_ingest_job", String.class))) Thread.sleep(20);
        assertEquals("done",jdbc.queryForObject("SELECT state FROM graph_ingest_job", String.class));
        verify(client,times(1)).chat(any(),anyList(),eq("memory-extract"));
        props.setRealtimeProfile(false);
        turn(b,2,PREF);
        assertEquals(props.getIdleMs(),jdbc.queryForObject(
                "SELECT next_at-created_at FROM graph_ingest_job WHERE state='pending'", Long.class));
    }

    @Test void contextualConfirmationMayNotNominateTheAssistantProposal() throws Exception {
        jdbc.update("INSERT INTO chat_message(id,session_id,role,content,created_at) VALUES(1,'a','assistant','选用甲方案吗',1),(2,'b','assistant','乙方案',2)");
        jdbc.update("INSERT INTO chat_turn(session_id,trigger_source,reply_message_id,created_at,updated_at) VALUES('a','USER_INPUT',1,1,1)");
        turn(a,3,"行");
        assertEquals("选用甲方案吗",access.previousReply(a,3));
        assertNull(access.previousReply(b,3));
        when(client.chat(any(),anyList(),eq("memory-extract"))).thenAnswer(call -> {
            List<OpenAiChatClient.ChatMessage> messages = call.getArgument(1);
            assertTrue(messages.getLast().content().contains("选用甲方案吗"));
            assertFalse(messages.getLast().content().contains("乙方案"));
            return completion("""
                    [{"scope":"profile","body":"本次采用甲方案","confidence":1,"evidence_quote":"行",
                      "contextual":true,"requested":true,"durable":true,"temporal":{"kind":"timeless"}}]
                    """);
        });
        String group = jdbc.queryForObject("SELECT group_key FROM graph_ingest_job", String.class);
        ReflectionTestUtils.invokeMethod(ingest,"flush",group);
        long deadline=System.nanoTime()+java.time.Duration.ofSeconds(4).toNanos();
        while (System.nanoTime()<deadline && !"done".equals(jdbc.queryForObject(
                "SELECT state FROM graph_ingest_job", String.class))) Thread.sleep(15);
        assertEquals("decision",items.visible(a,null,5).getFirst().scope());
        assertTrue(items.visible(b,null,5).isEmpty());
        assertTrue(candidates.listByStatus("pending").isEmpty());
        verify(client,never()).chat(any(),anyList(),eq("memory-retention-review"));
    }

    @Test void lateProjectSwitchPreventsCommit() {
        ReflectionTestUtils.setField(extractor,"access",access);
        turn(a,1,"本地结论");
        when(client.chat(any(),anyList(),eq("memory-extract"))).thenAnswer(call -> {
            jdbc.update("UPDATE hub_session SET project_id='new' WHERE id='a'");
            return completion("""
                    [{"scope":"decision","body":"迟到的结论","confidence":1}]
                    """);
        });
        extractor.extractConversationAsync(a,"本地结论",false,MemoryEvidence.userInput(1,"本地结论",now)).join();
        assertTrue(items.listAll().isEmpty());
    }

    @Test void unattestedProjectHistoryAndSideChannelPublishingStayPrivate() {
        long id=items.insert(new MemoryItemStore.Ownership(null,"PROJECT","PROJECT","L1","p",null,null,null),
                new MemoryItemStore.Governance("one","inferred","explicit","normal",MemoryIdentity.REAL),
                "fact","旧版提炼","机密",1,"auto",null,MemoryEvidence.userInput(1,"机密",now));
        assertTrue(items.visibleById(MemoryExec.chat("one","p","other",null,false),id).isEmpty());
        assertTrue(items.visibleById(MemoryExec.system("one"),id).isPresent());
        var publisher = new MemoryPublisher(null,null,null,items);
        for (String audience: List.of("user","agent","project","session")) {
            assertThrows(IllegalArgumentException.class,()->publisher.publishNew(a,"private","test",audience,"b",null,false));
        }
        assertEquals(1,items.listAll().size());
    }

    @Test void relativeDayOffsetRequiresAVerbatimPhraseAndSourceClock() {
        var time = json.createObjectNode().put("kind","event").put("source_ref","chat_message:1")
                .put("expression","avant-hier").put("day_offset",-2);
        long at=java.time.Instant.parse("2026-01-01T12:00:00Z").toEpochMilli();
        String refs=MemoryTime.anchor(MemoryEvidence.userInput(1,"avant-hier",at),"UTC");
        assertEquals(java.time.Instant.parse("2025-12-30T00:00:00Z").toEpochMilli(),
                MemoryTime.extract(time,refs,"test","episode").start());
        assertNull(MemoryTime.extract(time.put("expression","unquoted"),refs,"test","episode").start());
    }

    @Test void boundedPrivateWorkingSetIsNotDistilledOrRestored() {
        turn(a, 1, "好的");
        assertEquals(1, work.countOpen(now));
        for (int i=2; i<=6; i++) turn(a, i, "分析这个问题" + i);
        turn(a, 6, "分析这个问题6");
        assertEquals(List.of(6L,5L,4L), working.open(a,10).stream().map(MemoryWorkStore.WorkRow::refId).toList());
        assertEquals(0, work.countOpen(now + 86400000L));
        assertTrue(working.open(b,10).isEmpty());
        assertTrue(working.open(MemoryExec.chat("two",null,"a","3",false),10).isEmpty());
        assertTrue(working.open(MemoryExec.chat("one","p","a","3",false),10).isEmpty());
        assertTrue(working.open(MemoryExec.chat("one",null,"a","3",true),10).isEmpty());
        assertFalse(working.checkpointDigest(a).contains("分析"));
        assertEquals(0, working.distill(a));
        assertTrue(items.listAll().isEmpty());
    }

    static final String RETAIN = """
            [{"claim":0,"decision":"retain","safe":true,"stable":true,"supported":true,"evidence":[0,1],"replace":null}]
            """;
    static final String FACT = "用户常年负责修复古籍";

    private void extract(MemoryExec exec, long id, String message, String scope, String body) {
        turn(exec,id,message);
        var draft = json.createObjectNode().put("scope", scope).put("body",body)
                .put("evidence_quote",message).put("confidence",0.96).put("durable",true);
        draft.putObject("temporal").put("kind","timeless");
        when(client.chat(any(),anyList(),eq("memory-extract"))).thenReturn(completion("[" + draft + "]"));
        when(client.chat(any(),anyList(),eq("memory-consolidate"))).thenReturn(completion("{\"action\":\"ADD\"}"));
        assertTrue(extractor.extractConversationAsync(exec,message,false,MemoryEvidence.userInput(id,message,now)).join());
    }

    private static OpenAiChatClient.Completion completion(String value) {
        return new OpenAiChatClient.Completion(value,null,null);
    }

    @Test void independentParaphrasesCanBackADurableFactAndRewindRevokesIt() {
        when(client.chat(any(),anyList(),eq("memory-retention-review"))).thenAnswer(call -> {
            List<OpenAiChatClient.ChatMessage> prompt = call.getArgument(1);
            assertTrue(prompt.getLast().content().contains("修复古书"));
            assertTrue(prompt.getLast().content().contains("老本行"));
            assertFalse(prompt.getLast().content().contains("另一个会话"));
            return completion(RETAIN);
        });
        extract(a,1,"我在图书馆常年修复古书","fact",FACT);
        extract(a,1,"我在图书馆常年修复古书","fact",FACT);
        assertTrue(items.visible(b,null,20).isEmpty());
        extract(b,2,"另一个会话里的古籍","fact","另一条私有记录");
        assertTrue(profiles.overview(props,new ContextProps()).preview().isEmpty());
        verify(client,never()).chat(any(),anyList(),eq("memory-retention-review"));
        extract(a,3,"修补古籍是我的老本行","method","用户长期从事古籍修补");
        var shared = items.visible(b,null,20).stream().filter(i -> "L1".equals(i.layer())).findFirst().orElseThrow();
        assertEquals("用户长期从事古籍修补", shared.body());
        assertTrue(profiles.overview(props,new ContextProps()).preview().contains(shared.body()));
        assertEquals(now + 30L * 86400000, shared.validUntil());
        var sources = MemoryEvidence.references(shared.sourceRefs());
        assertTrue(sources.containsAll(List.of("chat_message:1","chat_message:3")));
        assertTrue(sources.stream().filter(s -> s.startsWith("graph_claim:")).count() == 2);
        assertFalse(sources.contains("chat_message:2"));
        assertTrue(graph.evidence(b, shared.id(), 0, 10).evidence().stream().allMatch(e -> e.payload().isEmpty()));
        assertFalse(shared.sourceRefs().contains("助手内容"));
        retractions.retractChat("a", List.of(3L), List.of(), List.of(), now+1000);
        assertTrue(profiles.overview(props,new ContextProps()).preview().isEmpty());
        assertTrue(items.visible(b,null,20).stream().noneMatch(i -> "L1".equals(i.layer())));
        assertTrue(working.open(a,10).stream().noneMatch(w -> w.refId() == 3L));
        turn(a,3,"修补古籍是我的老本行");
        assertTrue(items.visible(b,null,20).stream().noneMatch(i -> "L1".equals(i.layer())));
    }

    @Test void temporaryFictionMismatchedSourcesAndProjectInputsCannotVote() {
        jdbc.update("UPDATE hub_session SET memory_off=1 WHERE id='a'");
        turn(a,1,PREF);
        jdbc.update("UPDATE hub_session SET memory_off=0 WHERE id='a'");
        turn(MemoryExec.chat("one",null,"a","t",true),2,PREF);
        turn(b,1,PREF);
        assertEquals(0, work.countOpen(now));
        jdbc.update("UPDATE hub_session SET project_id='p' WHERE id='a'");
        var project = MemoryExec.chat("one","p","a","t",false);
        turn(project,3,PREF);
        turn(project,4,PREF);
        turn(b,5,"小说角色说：“我喜欢用中文回答”");
        turn(b,6,"这次我喜欢用中文回答");
        assertEquals(2, working.open(project,10).size());
        assertTrue(items.listAll().isEmpty());
    }

    @Test void semanticCorrectionRequiresTwoNewSourcesAndRespectsRevocation() {
        when(client.chat(any(),anyList(),eq("memory-retention-review")))
                .thenReturn(completion(RETAIN), completion("[]"), completion(RETAIN.replace("null","0")), completion(RETAIN));
        extract(a,1,"我每周三轮值","profile","用户周三轮值");
        extract(a,2,"周三一直是我的值班日","profile","用户周三轮值");
        var old = items.visible(b,null,20).getFirst();
        extract(a,3,"现在固定改到周四","profile","用户周四轮值");
        assertEquals("active", items.findById(old.id()).orElseThrow().status());
        extract(a,4,"我的值班日固定是周四","profile","用户周四轮值");
        assertEquals("superseded", items.findById(old.id()).orElseThrow().status());
        revocations.add(old.id(),old.fingerprint(),"不要重新学习",false);
        extract(a,5,"周三我轮值","profile","用户周三轮值");
        assertTrue(items.visible(b,null,20).stream().noneMatch(i -> i.body().contains("周三")));
    }

    @Test void invalidOrNegativeReviewLeavesOnlyLocalMemory() {
        extract(a,1,PREF,"profile","用户喜欢中文");
        int id = 2;
        for (String response : List.of("not-json", "[]", RETAIN.replace("[0,1]","[0,0]"),
                RETAIN.replace("[0,1]","[0,77]"), RETAIN.replace(":0,",":99,"),
                RETAIN.replace("true","false"), RETAIN.replace("retain","session"), RETAIN.replace("null","99"))) {
            when(client.chat(any(),anyList(),eq("memory-retention-review"))).thenReturn(completion(response));
            extract(a,id++,PREF,"profile","用户喜欢中文");
            assertTrue(items.visible(b,null,20).isEmpty(),response);
        }
        assertEquals(1,items.listAll().size());
    }

    @Test void differentQuotesInOneBatchProvideIndependentEvidence() throws Exception {
        String first = "我经常步行上班", second = "我通常走路通勤";
        turn(a,1,first);
        turn(a,2,second);
        String group = jdbc.queryForObject("SELECT DISTINCT group_key FROM graph_ingest_job", String.class);
        when(client.chat(any(),anyList(),eq("memory-extract"))).thenReturn(completion("""
                [{"scope":"fact","body":"用户通常步行通勤","durable":true,"confidence":0.95,"temporal":{"kind":"timeless"},
                  "evidence_quote":"我经常步行上班","evidence_quotes":["我通常走路通勤","伪造的第三句"]}]
                """));
        when(client.chat(any(),anyList(),eq("memory-retention-review"))).thenReturn(completion(RETAIN));
        ReflectionTestUtils.invokeMethod(ingest,"flush",group);
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline && jdbc.queryForObject(
                "SELECT count(*) FROM graph_ingest_job WHERE state='done'", Integer.class) < 2) Thread.sleep(15);
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM graph_ingest_job WHERE state='done'", Integer.class));
        verify(client,times(1)).chat(any(),anyList(),eq("memory-retention-review"));
        var visible = items.visible(b,null,10);
        assertEquals(1,visible.size());
        assertEquals("用户通常步行通勤",visible.getFirst().body());
        assertFalse(visible.getFirst().sourceRefs().contains("伪造"));
    }

    @Test void projectGroupFictionAndCopiedEvidenceNeverReachTheReviewer() {
        jdbc.update("UPDATE hub_session SET project_id='p' WHERE id='a'");
        var project = MemoryExec.chat("one","p","a","t",false);
        extract(project,1,PREF,"profile",FACT);
        extract(project,2,PREF,"profile",FACT);
        jdbc.update("UPDATE hub_session SET mode='group' WHERE id='b'");
        extract(b,3,PREF,"profile",FACT);
        extract(b,4,PREF,"profile",FACT);
        jdbc.update("UPDATE hub_session SET mode='ai' WHERE id='b'");
        var fiction = MemoryExec.chat("one",null,"b","t",true);
        extract(fiction,5,PREF,"profile",FACT);
        extract(fiction,6,PREF,"profile",FACT);
        jdbc.update("UPDATE hub_session SET project_id=NULL WHERE id='a'");
        turn(a,7,PREF);
        jdbc.update("INSERT INTO chat_message_origin VALUES(7,'b',3,0,?)", now);
        extract(a,7,PREF,"profile",FACT);
        extract(a,8,PREF,"profile",FACT);
        verify(client,never()).chat(any(),anyList(),eq("memory-retention-review"));
        assertTrue(items.listAll().stream().noneMatch(i -> "L1".equals(i.layer())));
    }

    @Test void unverifiedEvidenceAndSingleMessageCannotBeSplitIntoTwoVotes() {
        turn(a,1,"原始用户消息");
        extract(a,1,"一段虚构的内容","fact",FACT);
        extract(a,2,"修补古籍是我的老本行","fact",FACT);
        verify(client,never()).chat(any(),anyList(),eq("memory-retention-review"));
        assertTrue(items.visible(b,null,10).isEmpty());
    }

    @Test void nonNominatedFactsDoNotTriggerReviewEvenWhenRepeated() {
        when(client.chat(any(),anyList(),eq("memory-extract"))).thenReturn(completion("""
                [{"scope":"fact","body":"用户喜欢用中文回答","durable":false,"confidence":0.99,
                  "temporal":{"kind":"timeless"},"evidence_quote":"我喜欢用中文回答"}]
                """));
        for(int i=1; i<=2; i++) {
            turn(a,i,PREF);
            assertTrue(extractor.extractConversationAsync(a,PREF,false,MemoryEvidence.userInput(i,PREF,now)).join());
        }
        verify(client,never()).chat(any(),anyList(),eq("memory-retention-review"));
        assertTrue(items.visible(b,null,10).isEmpty());
    }

    @Test void lateReviewCannotPublishAfterRewind() {
        extract(a,1,PREF,"profile","用户喜欢中文");
        when(client.chat(any(),anyList(),eq("memory-retention-review"))).thenAnswer(call -> {
            retractions.retractChat("a", List.of(2L), List.of(), List.of(), now+1);
            return completion(RETAIN);
        });
        extract(a,2,PREF,"profile","用户喜欢中文");
        verify(client).chat(any(),anyList(),eq("memory-retention-review"));
        assertTrue(items.visible(b,null,20).isEmpty());
    }

    @Test void groupInputStaysWithSpeakerAndDisabledMemoryStaysEmpty() {
        props.setEnabled(false);
        turn(a,1,PREF);
        props.setEnabled(true);
        jdbc.update("UPDATE hub_session SET mode='group', member_ids='[\"one\"]' WHERE id='a'");
        turn(MemoryExec.chat("two",null,"a","t",false),4,"未获准的成员");
        turn(a,2,PREF);
        turn(a,3,PREF);
        assertTrue(items.listAll().isEmpty());
        assertEquals(2,working.open(a,10).size());
        assertTrue(working.open(MemoryExec.chat("two",null,"a","2",false),10).isEmpty());
    }

    @Test void reviewDecisionCreatesOnlyAHumanCandidate() {
        when(client.chat(any(),anyList(),eq("memory-retention-review"))).thenReturn(completion(RETAIN.replace("retain","review")));
        extract(a,1,"我喜欢喝茶","profile","用户喜欢喝茶");
        extract(a,2,"我日常喝茶","profile","用户喜欢喝茶");
        assertEquals(1,candidates.listByStatus("pending").size());
        assertTrue(items.visible(b,null,20).isEmpty());
    }

    @Test void modelCannotMakeAOneOffObservationGlobal() {
        when(client.chat(any(), anyList(), anyString())).thenReturn(new OpenAiChatClient.Completion("""
                [{"scope":"profile","body":"用户偏好英文","confidence":0.99,"evidence_quote":"用英文"}]
                """,null,null));
        String refs = MemoryEvidence.merge(MemoryEvidence.userInput(1,"记住另一个事实",now),
                MemoryEvidence.userInput(2,"这次用英文",now));
        assertTrue(extractor.extractConversationAsync(a,"记住另一个事实。这次用英文",true,refs).join());
        assertEquals("L2",items.listAll().getFirst().layer());
        assertTrue(items.visible(b,null,10).isEmpty());
    }
}
