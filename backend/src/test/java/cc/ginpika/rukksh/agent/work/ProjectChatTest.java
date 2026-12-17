package cc.ginpika.rukksh.agent.work;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.RukkshApplication;
import cc.ginpika.rukksh.agent.chat.SessionTasks;
import cc.ginpika.rukksh.agent.chat.PersonalTodoTools;
import cc.ginpika.rukksh.agent.runtime.SessionTodoStore;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.todo.TodoDtos.*;
import cc.ginpika.rukksh.todo.TodoService;
import cc.ginpika.rukksh.agent.heartbeat.HeartbeatService;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.web.controller.ProjectWorkController;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;

@SpringBootTest(classes=RukkshApplication.class, webEnvironment=SpringBootTest.WebEnvironment.NONE,
        properties="rukksh.heartbeat.initial-delay-ms=3600000")
class ProjectChatTest {
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry properties) throws Exception {
        Path file=Files.createTempFile("rukksh-chat-test-",".db");
        file.toFile().deleteOnExit();
        properties.add("spring.datasource.url",()->"jdbc:sqlite:"+file);
    }

    @Autowired ProjectWorkController api;
    @Autowired cc.ginpika.rukksh.web.controller.ProjectController directory;
    @Autowired cc.ginpika.rukksh.agent.group.GroupSessionStore groups;
    @Autowired ProjectStore projects;
    @Autowired HeartbeatService beats;
    @Autowired WorkService work;
    @Autowired SessionTasks shared;
    @Autowired SessionTodoStore steps;
    @Autowired TodoService todos;
    @Autowired PersonalTodoTools tools;
    @Autowired cc.ginpika.rukksh.agent.chat.ChatToolDispatcher dispatcher;
    @Autowired cc.ginpika.rukksh.ai.core.tool.ToolRegistry registry;
    @Autowired WorkChatContext context;
    @Autowired WorkCoordinator coordinator;
    @Autowired cc.ginpika.rukksh.agent.chat.store.HubSessionStore sessions;
    @Autowired cc.ginpika.rukksh.agent.chat.ChatSessionService chats;
    @Autowired cc.ginpika.rukksh.agent.chat.ChatLiveStore live;
    @Autowired JdbcTemplate db;
    @MockitoBean OpenAiChatClient client;
    @MockitoSpyBean SettingsService settings;
    final String p=java.util.UUID.randomUUID().toString();
    final MockHttpServletRequest http=new MockHttpServletRequest();
    final ConcurrentLinkedQueue<String> answers=new ConcurrentLinkedQueue<>();

    @org.junit.jupiter.api.BeforeEach void setup() {
        http.setAttribute(SsoInterceptor.ATTR,SsoUser.dev());
        projects.insert(p,"local-dev","项目","software",false,"active","跨会话恢复");
        doReturn(new SettingsService.ResolvedModel("mock",new ModelTarget("http://fixture","key","model"),65536,4096))
                .when(settings).resolveChat(any());
        when(client.chatRaw(any(),any(),any(),anyString(),any())).thenAnswer(call ->
                new OpenAiChatClient.RawResult(new ObjectMapper().createObjectNode().put("content",answers.remove()),"{}"));
    }

    Work.Goal create(String mode,String session) {
        return api.create(http,new Work.Create(p,"builtin",mode,"长期跟进",null,null,null,session));
    }
    Work.Board board() { return api.boards(http,p).getFirst(); }
    void run(Work.Goal goal) {
        coordinator.prepare(new WorkService.Target("local-dev",goal.id(),goal.version()),false,new OpenAiChatClient.CallControl()).run();
    }

    @Test void turnStepsAndClientZoneReachOnlyTheIntendedTools() throws Exception {
        var json = new ObjectMapper();
        String chat = chats.create(p).id();
        var definitions = registry.toolsOf(cc.ginpika.rukksh.ai.core.tool.ToolSurface.CHAT).toString();
        assertTrue(definitions.contains("set_turn_steps"));
        assertFalse(definitions.contains("write_todos"));
        var call = json.createObjectNode();
        var fn = call.putObject("function");
        try (var ignored = UserScope.bind("local-dev")) {
            fn.put("name","read_personal_todos").put("arguments","{\"action\":\"overview\"}");
            var zone = java.time.ZoneId.of("Pacific/Auckland");
            var result = dispatcher.workResult(call, "local-dev", zone, basis -> true);
            assertEquals(zone.getId(), json.readTree(result.content()).path("zone").asText());
            for (var tool : List.of("write_todos", "set_turn_steps")) {
                var args = json.createObjectNode();
                args.putArray(tool.equals("write_todos") ? "todos" : "steps").addObject()
                        .put("content",tool).put("status","pending");
                fn.put("name",tool).put("arguments",args.toString());
                assertTrue(dispatcher.dispatch(call,null,chat).content().contains("临时执行步骤已更新"));
                assertEquals(tool,steps.list(chat,null).getFirst().content());
                assertTrue(shared.list("local-dev",chat).isEmpty());
            }
        }
    }

    @Test void sameIdAcrossChatsToolsAndBoardWithoutLeakingSteps() throws Exception {
        String a=chats.create(p).id(), b=chats.create(p).id();
        var json=new ObjectMapper();
        String owner="local-dev";
        Item task;
        try (var ignored=UserScope.bind(owner)) {
            var args=json.createObjectNode().put("action","create").put("title","共用事项");
            String created=MemoryScopeCtx.run(MemoryExec.chat("builtin",p,a,"turn",false),
                    ()->tools.execute("manage_personal_todos",args));
            task=json.readValue(created,Item.class);
        }
        assertEquals(p,task.projectId());
        assertEquals(task,shared.list(owner,a).getFirst());
        assertTrue(shared.list("other",a).isEmpty());
        assertThrows(DomainException.class,()->shared.attach("other",b,task.id()));
        shared.attach(owner,b,task.id());
        shared.attach(owner,b,task.id());
        assertEquals(1,shared.list(owner,b).size());
        assertEquals(2,todos.detail(owner,task.id()).sessions().size());
        var edited=todos.replace(owner,task.id(),new ItemRequest("改名","同一条",p,"2026-12-15",null,task.version()));
        assertEquals(edited,shared.list(owner,b).getFirst());
        assertThrows(DomainException.class,()->todos.transition(owner,task.id(),new TransitionRequest("complete",task.version())));
        var done=todos.transition(owner,task.id(),new TransitionRequest("complete",edited.version()));
        assertEquals(done,shared.list(owner,a).getFirst());
        assertTrue(db.queryForObject("SELECT count(*) FROM session_events WHERE hub_session_id=? AND kind='todo'",Integer.class,a)>=3);
        steps.replace(a,"builtin",List.of(new SessionTodoStore.TodoItem(0,"读文件","pending",null)));
        assertEquals(1,todos.list(owner,p,null,null,10,0).size());
        long step=shared.steps(owner,a).getFirst().id();
        var saved=shared.promote(owner,a,step);
        assertEquals(saved.id(),shared.promote(owner,a,step).id());
        steps.replace(a,"builtin",List.of());
        assertThrows(DomainException.class,()->shared.promote(owner,a,step));
        assertEquals(2,todos.list(owner,p,null,null,10,0).size());
        shared.detach(owner,a,task.id());
        assertEquals(saved,shared.list(owner,a).getFirst());
        sessions.setProject(b,null);
        assertTrue(shared.list(owner,b).isEmpty());
        assertTrue(todos.detail(owner,task.id()).sessions().isEmpty());
        chats.delete(a);
        assertEquals(saved,todos.get(owner,saved.id()));
        assertTrue(todos.detail(owner,saved.id()).sessions().isEmpty());
        assertEquals(done,todos.get(owner,task.id()));
        String temp=chats.create(null,true).id();
        assertThrows(DomainException.class,()->shared.attach(owner,temp,task.id()));
        assertThrows(DomainException.class,()->shared.create(owner,temp,new ItemRequest("临时","",null,null,null,null)));
    }

    @Test void delegationReusesOriginalTaskAndOnlyVerifiedDeliveryCompletesIt() {
        var id=chats.create(p).id();
        var task=shared.create("local-dev",id,new ItemRequest("检查恢复","资料",p,"2026-12-15",null,null));
        assertThrows(DomainException.class,()->api.create(http,new Work.Create(p,"builtin","A",task.title(),id,task.id(),null,id,9L)));
        var goal=api.create(http,new Work.Create(p,"builtin","A",task.title(),id,task.id(),null,id,task.version()));
        answers.addAll(List.of(ProjectWorkTest.PLAN,ProjectWorkTest.REPORT,ProjectWorkTest.FINISH));
        run(goal);
        assertEquals(task.id(),board().items().getFirst().todoId());
        var pending=shared.list("local-dev",id).getFirst();
        assertEquals(goal.id(),pending.activeGoalId());
        assertThrows(DomainException.class,()->todos.transition("local-dev",task.id(),new TransitionRequest("complete",pending.version())));
        var next=work.act("local-dev",goal.id(),new Work.Action(board().goal().version(),"approve",board().decisions().getFirst().id(),""));
        assertEquals("doing",todos.get("local-dev",task.id()).state());
        run(next);
        var items=todos.list("local-dev",p,null,null,10,0);
        assertEquals(1,items.size());
        var done=items.getFirst();
        assertEquals(done,shared.list("local-dev",id).getFirst());
        assertNull(done.activeGoalId());
        assertEquals(task.id(),done.id());
        assertEquals("done",done.state());
        assertEquals(task.plannedOn(),done.plannedOn());
        assertEquals("资料",done.note());
        assertEquals(0,done.spentMillis());
    }

    @Test void endingDelegationLeavesUserTaskOpenWhileAutonomousStagesCreateTheirOwnTasks() {
        var id=chats.create(p).id();
        var task=shared.create("local-dev",id,new ItemRequest("用户事项","",p,null,null,null));
        var goal=api.create(http,new Work.Create(p,"builtin","A",task.title(),id,task.id(),null,id,task.version()));
        work.act("local-dev",goal.id(),new Work.Action(goal.version(),"end",null,""));
        assertEquals("idea",todos.get("local-dev",task.id()).state());
        assertNull(todos.get("local-dev",task.id()).activeGoalId());
        var autonomous=create("D",id);
        answers.addAll(List.of(ProjectWorkTest.PLAN,ProjectWorkTest.REPORT,ProjectWorkTest.FINISH));
        run(autonomous);
        var linked=shared.list("local-dev",id);
        assertEquals(2,linked.size());
        assertTrue(linked.stream().anyMatch(t->"检查恢复".equals(t.title()) && "done".equals(t.state())));
    }

    @Test void deleteStopsWorkAndDetachesChatsAtomically() {
        var goal=create("A","new");
        String session=board().channel().sessionId();
        var group=groups.create("项目群",List.of("builtin"),p,null,null);
        answers.add(ProjectWorkTest.PLAN);
        run(goal);
        work.flushNotices();
        var card=api.messages(http,session).getFirst();
        assertTrue(card.active());
        long revision=sessions.contextScopeRevision(session);
        db.update("""
                INSERT INTO project_document(project_id,doc_key,version,kind,title,content,author,updated_at)
                VALUES(?,'overview',1,'overview','概述','记录','me',1)
                """,p);
        db.update("""
                INSERT INTO personal_todo(id,owner_id,title,project_id,project_name,state,created_at,updated_at)
                VALUES(?,'local-dev','个人待办',?,'项目','doing',1,1)
                """,p,p);
        projects.setMembers(p,List.of("builtin"));
        var turn=live.start(session,2,"继续讨论");
        try {
            assertEquals(409,assertThrows(DomainException.class,()->directory.delete(p,http)).statusCode());
            assertTrue(projects.findById(p).isPresent());
            assertEquals(1,db.queryForObject("SELECT count(*) FROM project_document WHERE project_id=?",Integer.class,p));
            assertTrue(api.messages(http,session).getFirst().active());
            assertEquals(p,groups.findById(group.id()).orElseThrow().projectId());
        } finally { live.finish(turn,"收到"); }
        assertEquals(1,directory.delete(p,http).changed());
        assertEquals(0,directory.delete(p,http).changed());
        assertTrue(projects.findById(p).isEmpty());
        assertTrue(projects.members(p).isEmpty());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM project_document WHERE project_id=?",Integer.class,p));
        assertEquals("doing",db.queryForObject("SELECT state FROM personal_todo WHERE id=?",String.class,p));
        assertNull(sessions.findById(session).orElseThrow().projectId());
        assertNull(groups.findById(group.id()).orElseThrow().projectId());
        assertEquals(revision+1,sessions.contextScopeRevision(session));
        assertEquals(card.messageId(),chats.messages(session).getFirst().id());
        assertTrue(api.messages(http,session).isEmpty());
        assertEquals("done",work.find("local-dev",goal.id()).phase());
        assertEquals("end",db.queryForObject("SELECT answer FROM work_decision WHERE goal_id=?",String.class,goal.id()));
        assertThrows(DomainException.class,()->api.action(http,goal.id(),new Work.Action(card.version(),"approve",
                card.decision().id(),"",session,card.messageId(),true)));
    }

    @Test void deletionHonorsOwnerAndSupportsLegacyProjects() {
        String legacy=p+"-legacy", other=p+"-other";
        projects.insert(legacy,null,"旧项目","other",false,"archived",null);
        projects.insert(other,"someone-else","私人项目","other",false,"active",null);
        assertFalse(directory.list(http).stream().anyMatch(project->other.equals(project.id())));
        assertEquals(403,assertThrows(DomainException.class,()->directory.delete(other,http)).statusCode());
        assertEquals(1,directory.delete(legacy,http).changed());
        assertTrue(projects.findById(other).isPresent());
        assertTrue(projects.findById(p).isPresent());
    }

    @Test void oneQuestionOneAnswerManualContinuationAndCompletion() throws Exception {
        var goal=create("A","new");
        var id=board().channel().sessionId();
        answers.addAll(List.of(ProjectWorkTest.PLAN,ProjectWorkTest.REPORT,ProjectWorkTest.FINISH));
        run(goal);
        work.flushNotices();
        assertTrue(sessions.findById(id).orElseThrow().unread(),board().toString());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM session_events WHERE hub_session_id=? AND kind='delivered'",Integer.class,id));
        var row=chats.messages(id).getFirst();
        assertEquals("project_work",row.kind());
        assertFalse(row.content().contains("检查恢复"));
        assertFalse(sessions.findById(id).orElseThrow().unread());
        var card=api.messages(http,id).getFirst();
        assertTrue(card.active());
        assertEquals(row.id(),card.messageId());
        assertEquals("检查恢复",card.report().title());
        assertTrue(work.notices("someone-else",id).isEmpty());
        var reply=new Work.Action(card.version(),"approve",card.decision().id(),"",id,row.id(),true);
        api.action(http,goal.id(),reply);
        api.action(http,goal.id(),reply);
        for (int i=0;i<300 && beats.running("builtin");i++) Thread.sleep(20);
        assertEquals("done",board().goal().phase(),board().toString());
        var notices=api.messages(http,id);
        assertEquals(2,notices.size());
        assertTrue(notices.getLast().report().delivered());
        assertTrue(notices.getLast().report().summary().contains("建议持久化"));
        assertEquals("approve",notices.getFirst().decision().answer());
        assertFalse(notices.getFirst().active());
        verify(client,times(3)).chatRaw(any(),any(),any(),anyString(),any());
    }

    @Test void activeTurnDefersDeliveryAndRebindingInvalidatesCard() {
        var id=chats.create(p).id();
        var goal=create("D",id);
        var active=live.start(id,1,"聊天中");
        answers.addAll(List.of(ProjectWorkTest.PLAN,ProjectWorkTest.REPORT,ProjectWorkTest.ASK));
        run(goal);
        assertTrue(api.messages(http,id).isEmpty());
        live.finish(active,"结束");
        work.flushNotices();
        var card=api.messages(http,id).getFirst();
        assertTrue(card.active() && card.report().delivered());
        assertEquals("下一步看提醒吗？",card.decision().question());
        assertThrows(DomainException.class,()->api.action(http,goal.id(),new Work.Action(card.version(),"approve",
                card.decision().id(),"","wrong",card.messageId(),true)));
        sessions.setProject(id,null);
        sessions.setProject(id,p);
        assertTrue(api.messages(http,id).isEmpty());
        assertFalse(board().channel().valid());
        assertThrows(DomainException.class,()->api.action(http,goal.id(),new Work.Action(card.version(),"approve",
                card.decision().id(),"",id,card.messageId(),true)));
        assertEquals("waiting",board().goal().phase());
        var moved=api.action(http,goal.id(),new Work.Action(card.version(),"route",null,null,"new",null,false));
        var to=board().channel().sessionId();
        var again=api.messages(http,to).getFirst();
        assertEquals(card.decision().id(),again.decision().id());
        var next=api.action(http,goal.id(),new Work.Action(moved.version(),"approve",again.decision().id(),
                "先检查跨设备提醒",to,again.messageId(),false));
        assertEquals("先检查跨设备提醒",next.direction());
        assertEquals("discover",next.phase());
        assertEquals("done",board().items().getFirst().status());
    }

    @Test void busyReplyRemainsDueAndOnlyTheBoundOwnerCanAskAboutTheCard() throws Exception {
        var goal=create("A","new");
        String id=board().channel().sessionId();
        answers.addAll(List.of(ProjectWorkTest.PLAN,ProjectWorkTest.REPORT,ProjectWorkTest.FINISH));
        run(goal);
        var card=api.messages(http,id).getFirst();
        var req=new cc.ginpika.rukksh.agent.context.ContextRequest("mock","",id,"builtin",p,null,false,
                "有什么依据？",5000,null,cc.ginpika.rukksh.agent.context.ContextRequest.Surface.CHAT,null,false);
        assertEquals("",context.systemSuffix(req));
        try(var ignored=cc.ginpika.rukksh.ai.core.UserScope.bind("other")) { assertEquals("",context.systemSuffix(req)); }
        try(var ignored=cc.ginpika.rukksh.ai.core.UserScope.bind("local-dev")) {
            assertTrue(context.systemSuffix(req).contains("检查恢复"));
        }
        // Simulate a process interruption between storing the answer and trying the immediate wake.
        work.act("local-dev",goal.id(),new Work.Action(card.version(),"approve",card.decision().id(),"",id,card.messageId(),true));
        assertEquals(1,work.continuations().size());
        ReflectionTestUtils.invokeMethod(beats,"scan");
        for (int i=0;i<300 && beats.running("builtin");i++) Thread.sleep(20);
        assertEquals("done",board().goal().phase());
        assertTrue(work.continuations().isEmpty());
    }

    @Test void noDeliveryAfterDeletionOrTemporaryModeAndNoImplicitTitleMatch() {
        var wrong=chats.create().id();
        assertThrows(DomainException.class,()->create("A",wrong));
        var id=chats.create(p,true).id();
        assertThrows(DomainException.class,()->create("A",id));
        sessions.setMemoryOff(id,false);
        sessions.updateConfig(id,null,null,"other",null,null,null,null);
        assertThrows(DomainException.class,()->create("A",id));
        sessions.updateConfig(id,null,null,"builtin",null,null,null,null);
        var goal=create("A",id);
        sessions.delete(id);
        sessions.insert("other-"+p,"项目进展",p);
        answers.add(ProjectWorkTest.PLAN);
        run(goal);
        assertFalse(board().channel().valid());
        assertEquals("waiting",board().goal().phase());
        assertTrue(chats.messages("other-"+p).isEmpty());
    }

    @Test void boardAnswerAndChatAnswerShareVersionAndHistory() {
        var goal=create("A","new");
        answers.add(ProjectWorkTest.PLAN);
        run(goal);
        var id=board().channel().sessionId();
        var card=api.messages(http,id).getFirst();
        api.action(http,goal.id(),new Work.Action(card.version(),"redirect",card.decision().id(),"检查恢复耗时"));
        assertEquals("检查恢复耗时",api.messages(http,id).getFirst().decision().note());
        assertThrows(DomainException.class,()->api.action(http,goal.id(),
                new Work.Action(card.version(),"approve",card.decision().id(),"",id,card.messageId(),true)));
        assertEquals("discover",board().goal().phase());
        verify(client,times(1)).chatRaw(any(),any(),any(),anyString(),any());
    }
}
