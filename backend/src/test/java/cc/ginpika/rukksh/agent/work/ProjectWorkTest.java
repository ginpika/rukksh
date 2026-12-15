package cc.ginpika.rukksh.agent.work;

import static cc.ginpika.rukksh.agent.work.Work.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.heartbeat.store.PlanStore;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.runtime.*;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.ToolValidator;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.*;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.todo.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class ProjectWorkTest {
    static final String PLAN = """
            {"action":"plan","title":"检查恢复","reason":"目标尚未验证","plan":["梳理","核对"],"criteria":"说明重启后的边界"}
            """;
    static final String REPORT = """
            {"report":"发现重启丢失的风险，建议持久化。","source":"项目","quote":"跨会话恢复"}
            """;
    static final String ASK = """
            {"pass":true,"review":"有依据，符合边界","next":"ask","question":"下一步看提醒吗？","recommendation":"分析提醒"}
            """;
    static final String FINISH = """
            {"pass":true,"review":"全部满足","next":"finish"}
            """;
    @TempDir Path tmp;
    SingleConnectionDataSource ds;
    JdbcTemplate db;
    WorkService work;
    WorkCoordinator coordinator;
    WorkContext context;
    final Deque<String> script = new ArrayDeque<>();
    final ObjectMapper json = new ObjectMapper();
    final List<String> inputs = new ArrayList<>();
    final MemoryIngest memory = mock(MemoryIngest.class);

    @BeforeEach void init() {
        connect();
        db.update("INSERT INTO agent(id,name,builtin,created_at,updated_at) VALUES('builtin','Atlas',1,1,1)");
        new ProjectStore(db).insert("p","me","项目","software",false,"active","跨会话恢复");
        new PlanStore(db).saveHeartbeat(new PlanStore.HeartbeatRow("builtin","",null,true,5000,null));
    }

    void connect() {
        ds = new SingleConnectionDataSource("jdbc:sqlite:" + tmp.resolve("work.db"),true);
        db = new JdbcTemplate(ds);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql"),new ClassPathResource("coding/schema.sql"),
                new ClassPathResource("todo/schema.sql"),new ClassPathResource("work/schema.sql")).execute(ds);
        var projects = new ProjectStore(db);
        var plans = new PlanStore(db);
        var agents = new AgentStore(db);
        var evolution = new CognitiveEvolutionStore(db);
        context = new WorkContext(projects,new ProjectKnowledgeStore(db),new TodoService(new TodoStore(db),projects),json);
        work = new WorkService(db,projects,agents,plans,evolution,new WorkFlow(db),new HubSessionStore(db),new ProjectTasks(db,new TodoService(new TodoStore(db),projects)),context,mock(WorkCoding.class),mock(WorkChat.class));
        var settings = mock(SettingsService.class);
        var client = mock(OpenAiChatClient.class);
        when(settings.resolveChatModel(any())).thenReturn(new ModelTarget("http://fixture","key","model"));
        when(settings.chatContextWindow(any())).thenReturn(64000);
        when(client.chatRaw(any(), any(), any(), anyString(), any())).thenAnswer(call -> {
            assertEquals("me",UserScope.get());
            assertEquals("p",MemoryScopeCtx.get().projectId());
            ObjectNode body = call.getArgument(1);
            assertFalse(body.has("tools"));
            inputs.add(body.toString());
            return new OpenAiChatClient.RawResult(json.createObjectNode().put("content",script.remove()),"{}");
        });
        var execs = new ExecStore(db);
        var runner = new AgentRunner(settings,new AgentRuntime(client),execs,new TaskStore(db),
                mock(ChangeSetStore.class),json,mock(MemoryWriter.class),memory,mock(ToolValidator.class));
        coordinator = new WorkCoordinator(work,context,new WorkAnalyst(runner,agents,plans,json),evolution,execs,mock(WorkCoding.class));
    }
    @AfterEach void close() { ds.destroy(); }
    Goal create(String mode) { return work.create("me",new Create("p","builtin",mode,"检查工作连续性",null,null)); }
    Board board() { return work.boards("me","p").getFirst(); }
    void run(boolean auto,String... responses) {
        script.addAll(List.of(responses));
        var target = Objects.requireNonNull(work.due("builtin"));
        coordinator.prepare(target,auto,new OpenAiChatClient.CallControl()).run();
        assertTrue(script.isEmpty(), () -> board().toString());
    }
    Action answer(String action,String note) {
        return new Action(board().goal().version(),action,board().decisions().getFirst().id(),note);
    }

    @Test void threeBeatsRestartDecisionReplayAndSecondStage() {
        var goal = create("D");
        run(true,PLAN);
        assertEquals("execute",board().goal().phase());
        run(true,REPORT);
        assertEquals("verify",board().goal().phase());
        run(true,ASK);
        assertEquals("done",board().items().getFirst().status());
        assertEquals("waiting",board().goal().phase());
        assertNull(work.due("builtin"));
        assertEquals(3,board().attempts().size());
        assertEquals(3,db.queryForObject("SELECT count(*) FROM autonomous_beat WHERE status='done'",Integer.class));
        ds.destroy();
        connect();
        assertNull(work.due("builtin"));
        var yes = answer("approve","");
        var no = answer("end","");
        assertThrows(DomainException.class,() -> work.act("other",goal.id(),yes));
        var resumed = work.act("me",goal.id(),yes);
        assertEquals(resumed,work.act("me",goal.id(),yes));
        assertThrows(DomainException.class,() -> work.act("me",goal.id(),no));
        run(false,PLAN.replace("检查恢复","提醒"),REPORT,FINISH);
        assertTrue(inputs.get(3).contains("分析提醒"));
        assertEquals("done",board().goal().phase());
        assertEquals(2,board().items().size());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM task_artifact",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM task WHERE context<>'[]'",Integer.class));
        verifyNoInteractions(memory);
    }

    @Test void autonomousContinuationRequiresANewDeliverable() {
        create("D");
        run(false,PLAN,REPORT,ASK.replace("\"ask\"","\"continue\""));
        assertEquals("discover",board().goal().phase());
        run(true,PLAN);
        assertEquals("waiting",board().goal().phase());
        assertEquals(1,board().items().size());
    }

    @Test void maintenanceIsQuietUntilDueAndExplicitDecisionStopsTheBranch() {
        var g = create("D");
        run(true,"{\"action\":\"idle\",\"reason\":\"资料已检查\"}");
        assertTrue(board().goal().nextAt() > System.currentTimeMillis() + 23 * 3600000L);
        assertNull(work.due("builtin"));
        assertTrue(board().decisions().isEmpty());
        db.update("UPDATE work_goal SET next_at=0");
        run(true,"{\"action\":\"ask\",\"question\":\"检查哪个阶段？\",\"recommendation\":\"优先检查第一阶段\"}");
        assertNull(work.due("builtin"));
        assertEquals("done",work.act("me",g.id(),answer("end","")).phase());
    }

    @Test void planningOnlyAndHumanReview() {
        var g = create("A");
        run(false,PLAN);
        assertEquals("candidate",board().items().getFirst().status());
        assertNull(work.due("builtin"));
        work.act("me",g.id(),answer("approve",""));
        run(false,REPORT,FINISH);
        assertEquals("done",board().goal().phase());
        g = create("C");
        run(false,PLAN,REPORT,FINISH);
        assertEquals("review",board().items().getFirst().status());
        work.act("me",g.id(),answer("approve",""));
        assertEquals("done",board().items().getFirst().status());
    }

    @Test void invalidCitationAndRevisionNeverFinishSilently() {
        var g = create("B");
        run(false,PLAN,REPORT.replace("跨会话恢复","虚假证据"));
        assertTrue(board().goal().paused());
        assertNull(work.due("builtin"));
        work.act("me",g.id(),new Action(board().goal().version(),"resume",null,null));
        String reject = "{\"pass\":false,\"review\":\"补充风险\"}";
        run(true,REPORT);
        run(true,reject);
        run(true,REPORT);
        run(true,reject);
        assertEquals("waiting",board().goal().phase());
        assertEquals(2,board().items().getFirst().revisions());
        assertEquals(1,board().items().size());
    }

    @Test void oldWorkerCannotPublishAfterPauseOrReclaim() {
        var g = create("D");
        var job = work.claim(work.due("builtin"),true);
        var source = context.read("me",g);
        assertNull(work.due("builtin"));
        db.update("UPDATE work_goal SET lease_until=0");
        var fresh = work.claim(work.due("builtin"),true);
        assertThrows(DomainException.class,() -> work.commit(job,source,json.createObjectNode(),true));
        work.failed(job,"expired");
        assertTrue(board().goal().busy());
        work.act("me",g.id(),new Action(board().goal().version(),"pause",null,null));
        assertThrows(DomainException.class,() -> work.commit(fresh,source,json.createObjectNode(),true));
        assertTrue(board().items().isEmpty());
        assertFalse(board().goal().busy());
    }

    @Test void upgradesLegacyStagesOnceAndDoesNotResurrectRemovedSessionLinks() {
        var g=create("D");
        new HubSessionStore(db).insert("legacy","汇报","p");
        db.update("INSERT INTO work_channel(goal_id,session_id,scope) VALUES(?,'legacy',0)",g.id());
        db.update("""
                INSERT INTO work_item(goal_id,title,reason,plan,criteria,status,source_digest,created_at,updated_at)
                VALUES(?,'历史工作','背景','计划','验收','done','snapshot',10,20)
                """,g.id());
        ds.destroy();
        connect();
        var taskId=board().items().getFirst().todoId();
        var todos=new TodoService(new TodoStore(db),new ProjectStore(db));
        var migrated=todos.sessionItems("me","legacy").getFirst();
        assertEquals(taskId,migrated.id());
        assertEquals(20L,migrated.completedAt());
        assertEquals(0,migrated.spentMillis());
        assertNull(migrated.activeGoalId());
        db.update("DELETE FROM todo_session WHERE session_id='legacy'");
        ds.destroy();
        connect();
        todos=new TodoService(new TodoStore(db),new ProjectStore(db));
        assertEquals(List.of(migrated),todos.list("me","p",null,null,20,0));
        assertTrue(todos.sessionItems("me","legacy").isEmpty());
    }

    @Test void authenticatedProjectSnapshotIsExplicitAndSurvivesSessionDeletion() {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var sessions = new HubSessionStore(db);
        sessions.insert("s","会话","p");
        var todo=new TodoService(new TodoStore(db),new ProjectStore(db))
                .create("me",new TodoDtos.ItemRequest("分析","","p",null,null,null));
        db.update("INSERT INTO todo_session(session_id,todo_id,scope) VALUES('s',?,0)",todo.id());
        var req = new Create("p","builtin","A","分析","s",todo.id(),null,"s",todo.version());
        assertThrows(DomainException.class,() -> tx.execute(t -> work.create("other",req)));
        db.update("UPDATE hub_session SET memory_off=1");
        assertThrows(DomainException.class,() -> tx.execute(t -> work.create("me",req)));
        db.update("UPDATE hub_session SET memory_off=0");
        tx.execute(t -> work.create("me",req));
        db.update("DELETE FROM hub_session");
        assertEquals("分析",board().goal().objective());
        assertTrue(work.boards("other",null).isEmpty());
    }

    @Test void disabledAgentAndChangedSourcesAreRechecked() {
        var goal = create("C");
        new PlanStore(db).setHeartbeatEnabled("builtin",false);
        assertThrows(DomainException.class,() -> work.claim(work.due("builtin"),true));
        run(false,PLAN,REPORT,ASK);
        db.update("UPDATE project SET note='new'");
        assertThrows(DomainException.class,() -> work.act("me",goal.id(),answer("approve","")));
        var changed = work.act("me",goal.id(),answer("redirect","检查新的说明"));
        assertEquals("discover",changed.phase());
        assertEquals("dropped",board().items().getFirst().status());
    }
}
