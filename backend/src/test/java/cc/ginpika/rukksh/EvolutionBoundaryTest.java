package cc.ginpika.rukksh;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import cc.ginpika.rukksh.agent.member.AgentAnchorService;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionStore;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.tool.memory.ReflectLearnTool;
import cc.ginpika.rukksh.ai.knowledge.store.ChunkStore;
import cc.ginpika.rukksh.ai.knowledge.store.GraphStore;
import cc.ginpika.rukksh.ai.memory.MemoryToolExecutor;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.persistence.migration.SchemaColumnPatches;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;


class EvolutionBoundaryTest {
    final ObjectMapper json = new ObjectMapper();
    final MemoryExec a = MemoryExec.chat("builtin", "A", "sa", 1L, "t1", MemoryIdentity.REAL);
    final MemoryExec b = MemoryExec.chat("builtin", "B", "sb", 2L, "t2", MemoryIdentity.REAL);
    final MemoryExec f = MemoryExec.chat("builtin", "A", "sf", 3L, "t3", MemoryIdentity.FICTION);
    final org.springframework.jdbc.datasource.SingleConnectionDataSource db = TestSqliteDb.dataSource();
    final JdbcTemplate jdbc = new JdbcTemplate(db);
    final CognitiveEvolutionStore store = new CognitiveEvolutionStore(jdbc);
    final MemoryToolExecutor tools = new MemoryToolExecutor(null, null, null, null, null, null,
            null, null, new MemoryProps(), json);
    final ToolExecutionStore log = new ToolExecutionStore(jdbc);
    final ToolExecutionRecorder recorder = new ToolExecutionRecorder(log, mock(RuntimeEventBus.class));

    @BeforeEach void init() {
        new SchemaColumnPatches(jdbc).apply();
        tools.setEvolution(store);
        recorder.setEvolution(store);
    }
    @AfterEach void close() { db.destroy(); }

    String run(MemoryExec exec, ObjectNode args) {
        return MemoryScopeCtx.run(exec, () -> tools.run(ReflectLearnTool.NAME, args));
    }
    long create() {
        run(a, json.createObjectNode().put("action", "record_lesson")
                .put("trigger_hint", "sqlite").put("principle", "A_ONLY"));
        return store.listActive("builtin", "A", 1).getFirst().id();
    }
    void vote(MemoryExec exec, long id) {
        run(exec, json.createObjectNode().put("action", "feedback")
                .put("lesson_id", id).put("outcome", "helped"));
    }
    void signal(String type) {
        store.recordSignal(a, type, "example", "A_DETAIL");
    }

    @Test void otherProjectCannotSeeSignalOrAnchorOrVote() {
        long id = create();
        assertTrue(store.listActive("builtin", "B", 10).isEmpty());
        signal("tool_failure");
        assertFalse(run(b, json.createObjectNode().put("action", "list_signals")).contains("A_DETAIL"));
        jdbc.update("INSERT INTO agent(id,name,builtin,sort,role,created_at,updated_at)"
                + " VALUES('builtin','demo',1,0,'assistant',1,1)");
        var anchor = new AgentAnchorService(new AgentStore(jdbc), mock(GraphStore.class), mock(ChunkStore.class));
        ReflectionTestUtils.setField(anchor, "evolution", store);
        assertFalse(MemoryScopeCtx.run(b, () -> anchor.text("builtin")).contains("A_ONLY"));
        vote(b, id);
        assertEquals(0, store.findById(id).orElseThrow().helpedCount());
    }

    @Test void fictionCannotReadOrVoteForRealLesson() {
        long id = create();
        assertFalse(run(f, json.createObjectNode().put("action", "list_lessons")).contains("A_ONLY"));
        vote(f, id);
        assertEquals(0, store.findById(id).orElseThrow().helpedCount());
    }

    @Test void sameTurnCannotPromote() {
        long id = create();
        vote(a, id);
        vote(a, id);
        assertEquals(1, store.findById(id).orElseThrow().helpedCount());
        assertEquals("hypothesis", store.findById(id).orElseThrow().status());
    }

    @Test void recoveredFailuresDoNotBecomeLessons() {
        for (int i = 0; i < 3; i++) {
            signal("tool_failure");
            signal("tool_recovery");
        }
        store.retractBySources(List.of("task:1"));
        assertEquals(0, store.sleepEvolve(System.currentTimeMillis()).immuneLessons());
        assertTrue(store.listActive("builtin","A",1).isEmpty());
    }

    @Test void oldSignalsExpire() {
        for (String type : List.of("user_rewind", "tool_recovery", "tool_failure")) signal(type);
        store.sleepEvolve(System.currentTimeMillis() + 90L * 86_400_000L);
        assertTrue(store.pending("builtin","A",10).isEmpty());
    }

    @Test void semanticLessonRankingReceivesOnlyReviewedAndScopedCandidates() {
        long id = create();
        store.setRanker((query,candidates) -> {
            assertEquals(1,candidates.size());
            assertTrue(candidates.getFirst().contains("A_ONLY"));
            return java.util.Map.of(0,0.85);
        });
        assertTrue(store.matchLessons("builtin","A","事务隔离",2).isEmpty());
        assertTrue(store.review("builtin",id,"approve","已核验"));
        assertTrue(store.matchLessons("builtin","B","事务隔离",2).isEmpty());
        assertEquals(id,store.matchLessons("builtin","A","事务隔离",2).getFirst().id());
        signal("tool_failure");
        var sameProject=MemoryExec.chat("builtin","A","somewhere",null,false);
        assertFalse(run(sameProject,json.createObjectNode().put("action","list_signals")).contains("A_DETAIL"));
    }

    @Test void recorderDistinguishesCancellationAndBusinessFailure() {
        var call = json.createObjectNode();
        call.putObject("function").put("name", "example").put("arguments", "{}");
        assertThrows(CancellationException.class, () -> recorder.record("sa", "1", "b", call,
                () -> { throw new CancellationException("stop"); }));
        assertEquals("cancelled", log.recent("sa", 1).getFirst().status());
        recorder.record("sa", "1", "b", call, () -> "编程任务操作失败：这是日志样例");
        assertEquals("done", log.recent("sa", 1).getFirst().status());
        recorder.record("sa", "1", "b", call, () -> cc.ginpika.rukksh.ai.core.tool.ToolResult.denied("未经授权"));
        assertEquals("denied", log.recent("sa", 1).getFirst().status());
        recorder.record("sa", "1", "b", call, () -> cc.ginpika.rukksh.ai.core.tool.ToolResult.failed("任务不存在"));
        assertEquals("failed", log.recent("sa", 1).getFirst().status());
    }

    private void mode(String mode) {
        store.configure("builtin",new CognitiveEvolutionStore.Policy(mode,12,100000,5));
    }

    @Test void hundredTicksOnlyDispatchOnceAndIntakeSeesTheClaim() {
        var scope = MemoryExec.chat("builtin",null,"neutral",7L,"t7",MemoryIdentity.REAL);
        for (int n=0;n<3;n++) store.recordSignal(scope,"tool_failure","编译","缺少依赖");
        assertTrue(store.actionable("builtin").isEmpty());
        mode("active");
        int dispatched=0;
        for (int tick=0; tick<100; tick++) {
            var batch = store.actionable("builtin").stream().map(s -> s.id()).toList();
            if (batch.isEmpty()) continue;
            String job = "beat-" + tick;
            store.beginBeat(job,"builtin","编译",batch,List.of());
            assertEquals(3,store.claimedSignals("builtin").size());
            assertTrue(store.actionable("builtin").isEmpty());
            dispatched++;
            store.endBeat(job,batch,true);
        }
        assertEquals(1,dispatched);
        assertTrue(store.claimedSignals("builtin").isEmpty());
        jdbc.update("UPDATE autonomous_beat SET unpriced=1");
        assertFalse(store.withinBudget("builtin"));
        jdbc.update("UPDATE autonomous_beat SET unpriced=0, tokens=100000");
        assertFalse(store.withinBudget("builtin"));
        jdbc.update("UPDATE autonomous_beat SET tokens=1, cost=5");
        assertFalse(store.withinBudget("builtin"));
        mode("manual");
        assertFalse(store.withinBudget("builtin"));
        assertFalse(store.allowed(scope));
    }

    @Test void acknowledgedOffersDoNotBlockOlderUnseenOffers() {
        var items = new cc.ginpika.rukksh.ai.memory.store.MemoryItemStore(jdbc,
                new cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore(jdbc));
        var handoffs = new cc.ginpika.rukksh.ai.memory.store.MemoryHandoffStore(jdbc);
        var shares = new cc.ginpika.rukksh.ai.memory.store.MemoryShareStore(jdbc);
        long item = items.insertPersonal(
                new cc.ginpika.rukksh.ai.memory.store.MemoryItemStore.Ownership(null,"AGENT","AGENT","L2",null,null,null,"builtin"),
                new cc.ginpika.rukksh.ai.memory.store.MemoryItemStore.Governance("builtin","real","explicit","normal",MemoryIdentity.REAL),
                "decision","记录","内容",0.9,"manual",null,"[]");
        long grant=shares.publish(item,"AGENT","builtin",null,"agent","builtin","请确认");
        for(int i=0;i<5;i++) handoffs.offer(item,"agent","builtin","待确认"+i);
        var first = handoffs.forHeartbeat("builtin",false).stream().map(h->h.id()).toList();
        assertEquals(4,first.size());
        mode("active");
        store.beginBeat("job","builtin","交接",List.of(),first);
        assertEquals(4,handoffs.forHeartbeat("builtin",true).size());
        store.endBeat("job",List.of(),true);
        assertEquals(1,handoffs.forHeartbeat("builtin",false).size());
        shares.revoke(grant);
        assertTrue(handoffs.forHeartbeat("builtin",false).isEmpty());
    }

    @Test void retriesAreBoundedAndOneRecoveredSessionCannotCloseAnother() {
        mode("active");
        var scope = MemoryExec.chat("builtin",null,"neutral",7L,"t7",MemoryIdentity.REAL);
        for (int n=0;n<3;n++) store.recordSignal(scope,"tool_failure","编译","缺少依赖");
        store.recordSignal(MemoryExec.chat("builtin",null,"other",8L,"t8",MemoryIdentity.REAL),
                "tool_recovery","编译","已恢复");
        for (int n=0;n<3;n++) {
            var batch=store.actionable("builtin").stream().map(s->s.id()).toList();
            assertEquals(3,batch.size());
            store.beginBeat("b"+n,"builtin","编译",batch,List.of());
            store.endBeat("b"+n,batch,false);
            assertTrue(store.actionable("builtin").isEmpty());
            jdbc.update("UPDATE signal_source SET retry_at=0");
        }
        assertTrue(store.actionable("builtin").isEmpty());
    }

    @Test void independentVotesAreRetractableAndHumanApprovalIsRequired() {
        long id=create();
        vote(a,id);
        vote(MemoryExec.chat("builtin","A","sa",4L,"t4",MemoryIdentity.REAL),id);
        assertEquals(2,store.findById(id).orElseThrow().helpedCount());
        assertTrue(store.approved("builtin","A",5).isEmpty());
        jdbc.update("UPDATE agent_lesson SET status='validated'");
        assertTrue(store.approved("builtin","A",5).isEmpty());
        assertTrue(store.review("builtin",id,"approve","已核验"));
        assertTrue(store.review("builtin",id,"publish","请先查阅索引文档"));
        assertEquals(1,store.approved("builtin","B",5).size());
        assertFalse(store.approved("builtin","B",5).toString().contains("A_ONLY"));
        store.retractBySources(List.of("task:4"));
        assertEquals(1,store.findById(id).orElseThrow().helpedCount());
        store.toggle("builtin","A",false);
        assertTrue(store.approved("builtin","A",5).isEmpty());
        assertFalse(store.allowed(a));
        store.toggle("builtin","A",true);
        assertEquals(2,store.retractBySources(List.of("task:1")));
        jdbc.update("INSERT INTO memory_retracted_source VALUES('task:1',1)");
        assertNull(store.recordLesson(a,"playbook","修复","迟到的结果",null,CognitiveEvolutionStore.evidence("task:1")));
    }

    @Test void chineseReplayChecksThreeModesAndWithdrawals() {
        var triggers=List.of("数据库迁移","服务部署","故障排查","附件上传","日志检索","消息回退");
        var prompts=List.of("请协助数据库迁移","服务部署前检查哪些项目","故障排查从哪里入手",
                "附件上传失败怎么办","帮我做日志检索","能否支持消息回退","总结会议纪要","请推荐一本小说");
        var ids=new java.util.ArrayList<Long>();
        for (String trigger:triggers) ids.add(store.recordLesson(a,"playbook",trigger,
                trigger+"时先确认操作范围",null,CognitiveEvolutionStore.evidence("task:1")));
        for(String m:List.of("manual","review","active")) {
            mode(m);
            if ("active".equals(m)) ids.forEach(id->assertTrue(store.review("builtin",id,"approve","确认")));
            for(int i=0;i<prompts.size();i++) {
                String query=prompts.get(i);
                var matches=store.matchLessons("builtin","A",query,5).stream().map(l->l.id()).toList();
                assertEquals(m.equals("active") && i<ids.size() ? List.of(ids.get(i)) : List.of(),matches,m+" "+query);
                assertTrue(store.matchLessons("builtin","B",query,5).isEmpty());
            }
        }
        assertEquals(ids.size(),store.retractBySources(List.of("task:1")));
        prompts.forEach(q->assertTrue(store.matchLessons("builtin","A",q,5).isEmpty()));
    }

    @Test void cancelledWriteRequiresReconciliationAndCannotBeConfirmedTwice() {
        var call = json.createObjectNode().put("id","write-1");
        call.putObject("function").put("name","run_command").put("arguments","{}");
        var scope = MemoryExec.chat("peer","A","sa",1L,"t1",MemoryIdentity.REAL);
        assertThrows(CancellationException.class, () -> MemoryScopeCtx.run(scope, () ->
                recorder.record("sa","1",null,call,()->{throw new CancellationException("已停止");})));
        var row = log.uncertain("peer").getFirst();
        assertFalse(log.reconcile("builtin",row.id(),true));
        assertTrue(log.reconcile("peer",row.id(),true));
        assertFalse(log.reconcile("peer",row.id(),false));
        assertEquals("done",log.recent("sa",1).getFirst().status());
    }

    @Test void disabledAndMissingScopesCannotCreateExperience() {
        var settings = new MemoryProps();
        var access = new cc.ginpika.rukksh.ai.core.MemoryAccess(jdbc,settings);
        ReflectionTestUtils.setField(store,"access",access);
        assertFalse(store.allowed(null));
        assertFalse(store.allowed(MemoryExec.none()));
        assertFalse(store.allowed(a));
        jdbc.update("INSERT INTO hub_session(id,created_at,memory_off) VALUES('sa',1,1)");
        assertFalse(store.allowed(a));
        signal("tool_failure");
        jdbc.update("UPDATE hub_session SET memory_off=0 WHERE id='sa'");
        assertTrue(store.allowed(a));
        assertTrue(store.pending("builtin","A",10).isEmpty());
        settings.setEnabled(false);
        assertFalse(store.allowed(a));
    }

    @Test void typedStatusWinsAndDeliveryIdsAreScopedToTurns() {
        var call=json.createObjectNode().put("id","same");
        call.putObject("function").put("name","run_command").put("arguments","{}");
        var attempts=new java.util.concurrent.atomic.AtomicInteger();
        Runnable deliver=()->recorder.recordResult("sa","1",null,call,()->{
            attempts.incrementAndGet();
            return new cc.ginpika.rukksh.ai.core.tool.ToolResult("run_command","{}","工具执行失败：这是日志样例",false,
                    cc.ginpika.rukksh.ai.core.tool.ToolResult.Status.DONE);
        });
        MemoryScopeCtx.run(a,()->{deliver.run();deliver.run();return null;});
        assertEquals(1,attempts.get());
        assertEquals("done",log.recent("sa",1).getFirst().status());
        MemoryScopeCtx.run(MemoryExec.chat("builtin","A","sa",4L,"t4",MemoryIdentity.REAL),()->{deliver.run();return null;});
        assertEquals(2,attempts.get());
    }
}
