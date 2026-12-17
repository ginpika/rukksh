package cc.ginpika.rukksh.agent.work;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.RukkshApplication;
import cc.ginpika.rukksh.agent.heartbeat.HeartbeatService;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.core.AgentScope;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.prompt.dto.PromptDtos.ContentRequest;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.context.CodingProgressProvider;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.coding.repository.CodingWorkspace;
import cc.ginpika.rukksh.coding.runner.WorkspaceCommands;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.coding.workspace.WorkspaceProjects;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.project.ProjectWorkspaceStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.web.controller.ProjectWorkController;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(classes=RukkshApplication.class, webEnvironment=SpringBootTest.WebEnvironment.NONE,
        properties="rukksh.heartbeat.initial-delay-ms=3600000")
class ProjectCodingTest {
    @TempDir static Path root;
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url",()->"jdbc:sqlite:"+root.resolve("test.db"));
        p.add("rukksh.coding.data-dir",()->root.resolve("ide").toString());
    }
    @Autowired ProjectWorkController api;
    @Autowired ProjectStore projects;
    @Autowired ProjectDeletionService deletion;
    @Autowired ProjectWorkspaceStore bindings;
    @Autowired WorkCoordinator coordinator;
    @Autowired WorkService work;
    @Autowired WorkCoding coding;
    @Autowired WorkContext context;
    @Autowired HeartbeatService beats;
    @Autowired JdbcTemplate db;
    @Autowired cc.ginpika.rukksh.coding.CodingService ide;
    @Autowired CodingStore store;
    @Autowired AgentPromptService prompts;
    @Autowired CodingProgressProvider progress;
    @Autowired CodingWorkspace files;
    @Autowired ObjectMapper json;
    @MockitoBean OpenAiChatClient client;
    @MockitoSpyBean SettingsService settings;
    @MockitoBean WorkspaceProjects workspace;
    @MockitoBean WorkspaceCommands commands;

    final String p=UUID.randomUUID().toString();
    final String owner="local-dev";
    final String command="grep -qx fixed result.txt";
    final MockHttpServletRequest http=new MockHttpServletRequest();
    final ConcurrentLinkedQueue<OpenAiChatClient.RawResult> answers=new ConcurrentLinkedQueue<>();
    Repository repo;
    Path source;

    @BeforeEach void setup(@TempDir Path temp) throws Exception {
        http.setRemoteAddr("127.0.0.1");
        http.setAttribute(SsoInterceptor.ATTR,SsoUser.dev());
        projects.insert(p,owner,"代码","software",false,"active","修复输出");
        source=temp;
        Files.writeString(temp.resolve("result.txt"),"old\n");
        for (String[] args : List.of(new String[]{"git","init","-q"},new String[]{"git","add","result.txt"},
                new String[]{"git","-c","user.name=fixture","-c","user.email=test@localhost","commit","-qm","input"}))
            assertEquals(0,new ProcessBuilder(args).directory(temp.toFile()).start().waitFor());
        repo=store.register(owner,p,temp.toString(),null,null);
        bindings.bind(p,repo.id());
        when(workspace.binding(repo.id())).thenReturn(new WorkspaceProjects.Binding(repo.id(),"test","app","/app","test"));
        when(workspace.project(owner,repo.id())).thenReturn(new CodingProject(repo.id(),p,"test","test","docker","app",null,true,0));
        // Substitute the remote transport only. Use real IDE snapshots, tool dispatch, test command and acceptance.
        when(workspace.bound(any())).thenReturn(true);
        doAnswer(inv->{Run r=inv.getArgument(0);files.prepare(r.id(),repo);return null;}).when(workspace).prepare(any());
        when(workspace.accept(any(),anyString())).thenAnswer(inv->files.accept(((Run)inv.getArgument(0)).id(),repo,inv.getArgument(1)));
        when(commands.start(any(),eq(command),anyInt())).thenReturn(Map.of("processId","fixture"));
        when(commands.await(any(),eq("fixture"),any())).thenAnswer(inv->{
            Run r=inv.getArgument(0);
            var test=new ProcessBuilder("grep","-qx","fixed","result.txt").directory(files.checkout(r.id()).toFile()).start();
            return Map.of("exitCode",test.waitFor());
        });
        var target=new ModelTarget("http://fixture","key","model");
        doReturn("mock").when(settings).chatModelId(any());
        doReturn(target).when(settings).resolveChatModel(any());
        doReturn(new SettingsService.ResolvedModel("mock",target,65536,4096)).when(settings).resolveChat(any());
        when(client.chatRaw(any(),any(),any(),anyString(),any())).thenAnswer(inv->answers.remove());
    }

    @Test @Timeout(20)
    void discardAndUndoAreBoundToTheReviewedState() throws Exception {
        String chat="chat-"+p;
        db.update("INSERT INTO hub_session(id,agent_id,project_id,created_at) VALUES(?,'builtin',?,1)",chat,p);
        when(workspace.deliver(any(),anyString(),eq(true))).thenAnswer(inv ->
                files.deliver(((Run)inv.getArgument(0)).id(),repo,inv.getArgument(1),true));
        for (boolean apply : List.of(false,true)) {
            tool("read_file",Map.of("path","result.txt"));
            tool("apply_patch",Map.of("patches",List.of(Map.of("path","result.txt","expectedHash",CodingWorkspace.hash("old\n".getBytes()),
                    "oldText","old","newText","fixed"))));
            answer("副本已修改");
            Run run=ide.submitFromUser(owner,new StartRun(repo.id(),"修改",null,Mode.EDIT,Runner.WORKSPACE,
                    null,null,false,"builtin",chat),null);
            ide.assistantTool(owner,json.createObjectNode().put("action","read").put("runId",run.id()),null,chat);
            String hash=ide.require(owner,run.id()).artifactHash();
            assertNotNull(hash);
            if (apply) {
                ide.accept(owner,run.id(),hash);
                assertThrows(DomainException.class,()->ide.undo(owner,run.id(),new UndoChanges(hash,"REVIEWABLE")));
                assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
            }
            var undo=new UndoChanges(hash, apply ? "COMPLETED" : "REVIEWABLE");
            assertEquals("REVERTED",ide.undo(owner,run.id(),undo).status());
            assertEquals("REVERTED",ide.undo(owner,run.id(),undo).status());
            assertEquals("old\n",Files.readString(source.resolve("result.txt")));
            assertThrows(DomainException.class,()->ide.accept(owner,run.id(),hash));
        }
    }

    @Test @Timeout(20)
    void memberChatAndStudioShareAReviewedCopyAndFrozenIdentity() throws Exception {
        String member="member-"+p, chat="chat-"+p;
        db.update("INSERT INTO agent(id,name,model_id,created_at,updated_at) VALUES(?,?,?,1,1)",member,"开发成员","member-model");
        db.update("INSERT INTO hub_session(id,agent_id,project_id,created_at) VALUES(?,?,?,1)",chat,member,p);
        prompts.saveContent(member,"coding_skill",new ContentRequest("member-rule-v1"));
        var actors=new ConcurrentLinkedQueue<String>();
        doAnswer(inv -> {
            actors.add(AgentScope.get());
            return answers.remove();
        }).when(client).chatRaw(any(),any(),any(),anyString(),any());
        tool("read_file",Map.of("path","result.txt"));
        tool("apply_patch",Map.of("patches",List.of(Map.of("path","result.txt","expectedHash",CodingWorkspace.hash("old\n".getBytes()),
                "oldText","old","newText","fixed"))));
        answer("已修改副本");
        tool("git_diff",Map.of());
        answer("已核对变更");
        var start=json.createObjectNode().put("action","start").put("prompt","修复输出").put("mode","EDIT").put("repositoryId",repo.id());
        db.update("INSERT INTO chat_message(session_id,role,content,created_at) VALUES(?,'assistant','修改说明',1)",chat);
        long reply=db.queryForObject("SELECT id FROM chat_message WHERE session_id=?",Long.class,chat);
        db.update("INSERT INTO chat_turn(session_id,trigger_source,reply_message_id,created_at,updated_at) VALUES(?,'USER_INPUT',?,1,1)",chat,reply);
        long turn=db.queryForObject("SELECT id FROM chat_turn WHERE session_id=?",Long.class,chat);
        String key="chat:"+chat+":"+turn+":call1";
        String result=AgentScope.run(member,()->ide.assistantTool(owner,start,key,chat));
        String id=json.readTree(result).path("run").path("id").asText();
        assertFalse(id.isBlank(),result);
        var read=json.createObjectNode().put("action","read").put("runId",id);
        AgentScope.run(member,()->ide.assistantTool(owner,read,null,chat));
        var run=ide.require(owner,id);
        assertEquals("REVIEWABLE",run.status(),run.error());
        assertEquals(member,run.agentId());
        assertEquals(chat,run.chatSessionId());
        assertEquals("member-model",run.modelId());
        assertEquals(5,actors.size());
        assertTrue(actors.stream().allMatch(member::equals));
        assertEquals(List.of(member,member),db.queryForList("SELECT agent_id FROM task WHERE id=? OR parent_id=?",String.class,run.taskId(),run.taskId()));
        var card=ide.chatChanges(owner,member,chat).getFirst();
        assertEquals(reply,card.messageId());
        assertEquals(List.of(new FileChange("result.txt","modified",false,1,1)),card.files());
        assertTrue(card.canUndo());
        assertTrue(ide.chatChanges("other",member,chat).isEmpty());
        assertTrue(ide.chatChanges(owner,"builtin",chat).isEmpty());
        assertThrows(DomainException.class,()->ide.undo(owner,id,new UndoChanges("stale","REVIEWABLE")));
        assertEquals(1,ide.memberRuns(owner,member).size());
        assertEquals(id,ide.progress(owner,member,chat).getFirst().id());
        assertTrue(ide.progress("other",member,chat).isEmpty());
        assertTrue(ide.progress(owner,"builtin",chat).isEmpty());
        assertEquals("old\n",Files.readString(source.resolve("result.txt")));
        assertTrue(ide.assistantTool(owner,read,null,chat).contains("不属于"));
        assertTrue(AgentScope.run(member,()->ide.assistantTool(owner,read,null,chat+"other")).contains("不属于"));
        assertTrue(AgentScope.run(member,()->ide.assistantTool(owner,start.deepCopy().put("repositoryId","other"),null,chat)).contains("只能在当前"));
        assertTrue(AgentScope.run(member,()->ide.assistantTool(owner,start,key,chat)).contains(id));
        assertTrue(ide.assistantTool(owner,start,key,chat).contains("幂等键"));
        assertThrows(DomainException.class,()->ide.accept(owner,id,"stale"));
        prompts.saveContent(member,"coding_skill",new ContentRequest("member-rule-v2"));
        answer("继续审阅");
        ide.resume(owner,id,new ResumeRun("核对输出",false,Mode.EDIT,false));
        AgentScope.run(member,()->ide.assistantTool(owner,read,null,chat));
        assertTrue(store.messages(id).contains("member-rule-v1"));
        assertFalse(store.messages(id).contains("member-rule-v2"));
        ide.accept(owner,id,ide.diff(owner,id).artifactHash());
        assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
        assertThrows(DomainException.class,()->ide.submit(owner,new StartRun(repo.id(),"换人",null,Mode.PLAN,Runner.WORKSPACE,null,run.sessionId())));
        answer("第二轮");
        Run next=ide.submitFromUser(owner,new StartRun(repo.id(),"接续",null,Mode.PLAN,Runner.WORKSPACE,null,run.sessionId(),true,member,null),"next:"+p);
        AgentScope.run(member,()->ide.assistantTool(owner,read.deepCopy().put("runId",next.id()),null,chat));
        assertTrue(store.messages(next.id()).contains("member-rule-v2"));
        assertEquals(chat,next.chatSessionId());
        assertEquals(2,ide.sessionRuns(owner,run.sessionId()).size());
        var saved=ide.chatChanges(owner,member,chat).getFirst();
        assertEquals(reply,saved.messageId());
        assertFalse(saved.canUndo());
        assertEquals("COMPLETED",saved.status());
        assertThrows(DomainException.class,()->ide.undo(owner,id,new UndoChanges(saved.artifactHash(),"COMPLETED")));
        assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
        var req=new ContextRequest("m","",chat,member,p,null,false,"",4096,null,ContextRequest.Surface.CHAT,null);
        try(var ignored=UserScope.bind(owner)) {
            assertTrue(progress.systemSuffix(req).contains("runId="+next.id()));
            assertFalse(progress.systemSuffix(req).contains("runId="+id));
        }
        db.update("UPDATE hub_session SET memory_off=1 WHERE id=?",chat);
        assertTrue(ide.progress(owner,member,chat).isEmpty());
        assertTrue(ide.chatChanges(owner,member,chat).isEmpty());
        assertThrows(DomainException.class,()->ide.submitFromUser(owner,new StartRun(repo.id(),"临时",null,Mode.PLAN,Runner.WORKSPACE,null,null,true,member,chat),null));
        assertNull(AgentScope.get());
    }

    @Test @Timeout(20)
    void listDistinguishesDirectoriesFromBoardBindingsAndStartsTheNextTurn() throws Exception {
        String chat = "chat-" + p;
        db.update("INSERT INTO hub_session(id,agent_id,created_at) VALUES(?,'builtin',1)", chat);
        var directory = workspace.project(owner, repo.id());
        when(workspace.projects(owner)).thenReturn(List.of(directory));
        var list = json.createObjectNode().put("action", "list");
        db.update("DELETE FROM project_workspace WHERE project_id=?", p);
        var empty = json.readTree(ide.assistantTool(owner, list, null, chat));
        assertEquals(repo.id(), empty.at("/projects/0/repositoryId").asText(), empty.toString());
        var entry = empty.path("repositories").findParents("codingProjectId").getFirst();
        assertEquals(repo.id(), entry.path("codingProjectId").asText());
        assertTrue(entry.path("workProjectIds").isArray() && entry.path("workProjectIds").isEmpty());
        assertTrue(empty.path("sessions").isArray() && empty.path("sessions").isEmpty());
        assertTrue(empty.has("sessionHint"));

        bindings.bind(p, repo.id());
        projects.insert("second-"+p,owner,"第二个","software",false,"active","");
        projects.insert("private-"+p,"other","其他用户","software",false,"active","");
        bindings.bind("second-"+p,repo.id());
        bindings.bind("private-"+p,repo.id());
        var shared=json.readTree(ide.assistantTool(owner,list,null,chat));
        var sharedEntry=shared.path("repositories").findParents("codingProjectId").getFirst();
        assertEquals(json.valueToTree(List.of(p,"second-"+p)), sharedEntry.path("workProjectIds"));
        assertTrue(sharedEntry.path("projectId").isNull());
        assertFalse(shared.toString().contains("private-"+p));
        db.update("UPDATE hub_session SET project_id=? WHERE id=?",p,chat);

        var previous = store.create(owner, new StartRun(repo.id(),"先规划",null,Mode.PLAN,Runner.WORKSPACE,
                null,null,true,"builtin",chat),0);
        store.phase(previous.id(),"REVIEWABLE",null);
        var linked = json.readTree(ide.assistantTool(owner,list,null,chat));
        assertEquals(p,linked.at("/repositories/0/projectId").asText());
        assertEquals(json.valueToTree(List.of(p)),linked.at("/repositories/0/workProjectIds"));
        var session=linked.at("/sessions/0");
        assertTrue(session.path("canContinue").asBoolean(),linked.toString());
        assertEquals(previous.sessionId(),session.path("sessionId").asText());
        assertEquals(previous.id(),session.path("lastRunId").asText());
        assertEquals(previous.sessionId(),linked.at("/runs/0/sessionId").asText());
        assertEquals("先规划",session.path("title").asText());
        var start=json.createObjectNode().put("action","start").put("prompt","继续规划")
                .put("sessionId",session.path("sessionId").asText()).put("repositoryId",session.path("repositoryId").asText());
        assertTrue(ide.assistantTool(owner,start,null,"other-"+chat).contains("不匹配"));
        answer("第二轮规划");
        var result=json.readTree(ide.assistantTool(owner,start,null,chat));
        assertEquals(previous.sessionId(),result.at("/run/sessionId").asText(),result.toString());
        var nextId=result.at("/run/id").asText();
        ide.assistantTool(owner,json.createObjectNode().put("action","read").put("runId",nextId),null,chat);
        var updated=json.readTree(ide.assistantTool(owner,list,null,chat));
        assertEquals(1,updated.path("sessions").size());
        assertEquals(nextId,updated.at("/sessions/0/lastRunId").asText());
        assertEquals(2,ide.sessionRuns(owner,previous.sessionId()).size());
    }

    @Test void listPaginatesSessionHeadsAndExcludesOtherSources() throws Exception {
        String chat="chat-"+p;
        db.update("INSERT INTO hub_session(id,agent_id,project_id,created_at) VALUES(?,'builtin',?,1)",chat,p);
        var request = new StartRun(repo.id(),"待审",null,Mode.EDIT,Runner.WORKSPACE,null,null,true,"builtin",chat);
        for (int i=0; i<11; i++) {
            var run=store.create(owner,request,0);
            store.phase(run.id(),"REVIEWABLE",null);
        }
        var managed=store.create(owner,request,0,"work:"+p);
        var list=json.createObjectNode().put("action","list");
        var first=json.readTree(ide.assistantTool(owner,list,null,chat));
        assertEquals(10,first.path("sessions").size(),first.toString());
        assertFalse(first.toString().contains(managed.id()));
        assertTrue(first.at("/sessions/0/canContinue").isBoolean());
        assertFalse(first.at("/sessions/0/canContinue").asBoolean());
        assertEquals(5,ide.progress(owner,"builtin",chat).size());
        assertEquals(10,first.path("nextSessionOffset").asInt());
        var last=json.readTree(ide.assistantTool(owner,list.deepCopy().put("sessionOffset",10),null,chat));
        assertEquals(1,last.path("sessions").size());
        assertFalse(first.toString().contains(last.at("/sessions/0/sessionId").asText()));
        assertFalse(last.has("nextSessionOffset"));
        assertTrue(json.readTree(ide.assistantTool(owner,list.deepCopy().put("sessionOffset",-1),null,chat)).has("error"));
        assertTrue(json.readTree(ide.assistantTool(owner,list,null,"another")).path("sessions").isEmpty());
        db.update("UPDATE hub_session SET memory_off=1 WHERE id=?",chat);
        assertTrue(json.readTree(ide.assistantTool(owner,list,null,chat)).path("sessions").isEmpty());
    }

    private Work.Goal create(String mode,boolean auto) {
        return api.create(http,new Work.Create(p,"builtin",mode,"修复输出",null,null,new Work.Coding(repo.id(),command,auto)));
    }

    private void tool(String name,Map<String,?> args) {
        var message=json.createObjectNode().put("role","assistant");
        message.putArray("tool_calls").addObject().put("id",UUID.randomUUID().toString()).put("type","function")
                .putObject("function").put("name",name).put("arguments",json.valueToTree(args).toString());
        answers.add(new OpenAiChatClient.RawResult(message,"{}","tool_calls"));
    }

    private void answer(String text) {
        answers.add(new OpenAiChatClient.RawResult(json.createObjectNode().put("role","assistant").put("content",text),"{}"));
    }

    private void plan() {
        tool("read_file",Map.of("path","result.txt"));
        answer(ProjectWorkTest.PLAN);
    }
    private void develop(String output,String verdict,String next) {
        tool("start_process",Map.of("command","forbidden"));
        tool("apply_patch",Map.of("patches",List.of(Map.of("path","result.txt","expectedHash",CodingWorkspace.hash("old\n".getBytes()),
                "oldText","old","newText",output))));
        answer("修改 result.txt");
        tool("git_diff",Map.of());
        answer("{\"verdict\":\""+verdict+"\",\"review\":\"已逐行审阅\",\"next\":\""+next+"\",\"question\":\"是否继续？\",\"recommendation\":\"确认范围\"}");
    }

    private Work.Board board(){return api.boards(http,p).getFirst();}
    private Work.Board advance(Work.Goal goal,boolean auto) {
        coordinator.prepare(new WorkService.Target(owner,goal.id(),goal.version()),auto,new OpenAiChatClient.CallControl()).run();
        return board();
    }

    @Test void verifiedDDeliveryAndNextDecision() throws Exception {
        plan();
        develop("fixed","pass","ask");
        var g=create("D",true);
        beats.saveHeartbeat("builtin",null,"mock",true,5000L);
        try {
            for (String phase:List.of("execute","verify","waiting")) {
                var b=advance(g,true);
                g=b.goal();
                assertEquals(phase,g.phase(),b.toString());
                if (!"waiting".equals(phase)) assertEquals("old\n",Files.readString(source.resolve("result.txt")));
            }
            assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
            assertEquals("done",board().items().getFirst().status());
            assertEquals("next",board().decisions().getFirst().kind());
            assertThrows(DomainException.class,()->advance(board().goal(),true));
            verify(commands,times(1)).start(any(),eq(command),anyInt());
            verify(commands,never()).start(any(),eq("forbidden"),anyInt());
            assertTrue(answers.isEmpty());
        } finally { beats.setHeartbeatEnabled("builtin",false); }
    }

    @Test void continuousGoalDeliversTwoStagesThenWaitsWithNoThirdRun() throws Exception {
        plan();
        develop("fixed","pass","continue");
        var first=advance(create("D",true),false);
        assertEquals("discover",first.goal().phase(),first.toString());
        assertEquals("done",first.items().getFirst().status());
        tool("read_file",Map.of("path","result.txt"));
        answer(ProjectWorkTest.PLAN.replace("检查恢复","增加使用说明"));
        tool("apply_patch",Map.of("patches",List.of(Map.of("path","README.md","expectedHash","MISSING",
                "oldText","","newText","Expected output is fixed."))));
        answer("文档已补充");
        tool("git_diff",Map.of());
        answer("""
                {"verdict":"pass","review":"已核对预期值","next":"ask","question":"是否支持其他输出？","recommendation":"先保持兼容"}
                """);
        var second=advance(first.goal(),false);
        assertEquals("waiting",second.goal().phase(),second.toString());
        assertEquals(2,second.items().stream().filter(i->"done".equals(i.status())).count());
        assertEquals("Expected output is fixed.",Files.readString(source.resolve("README.md")));
        assertEquals("是否支持其他输出？",second.decisions().getFirst().question());
        assertThrows(DomainException.class,()->advance(second.goal(),false));
        verify(workspace,times(2)).accept(any(),any());
        var reply=new Work.Action(second.goal().version(),"redirect",second.decisions().getFirst().id(),"检查性能");
        var next=api.action(http,second.goal().id(),reply);
        assertEquals("discover",next.phase());
        assertEquals("检查性能",next.direction());
    }

    @Test void changesInSourceAfterReviewCannotBeOverwritten() throws Exception {
        plan();
        develop("fixed","pass","finish");
        var b=advance(create("C",false),false);
        Files.writeString(source.resolve("result.txt"),"someone else's change");
        api.action(http,b.goal().id(),new Work.Action(b.goal().version(),"approve",b.decisions().getFirst().id(),""));
        for (int i=0;i<300 && beats.running("builtin");i++) Thread.sleep(20);
        assertTrue(board().goal().paused(),board().toString());
        assertEquals("someone else's change",Files.readString(source.resolve("result.txt")));
        assertNotEquals("done",board().items().getFirst().status());
    }

    @Test void cApprovalAppliesOnlyOnceWithoutHeartbeat() throws Exception {
        plan();
        develop("fixed","pass","finish");
        var b=advance(create("C",false),false);
        assertEquals("waiting",b.goal().phase(),b.toString());
        assertEquals("old\n",Files.readString(source.resolve("result.txt")));
        assertEquals("apply",b.decisions().getFirst().kind());
        var run=b.runs().getFirst();
        assertTrue(ide.permissions(owner,run.runId()).get("projectManaged"));
        assertThrows(DomainException.class,()->ide.accept(owner,run.runId(),run.artifactHash()));
        var action=new Work.Action(b.goal().version(),"approve",b.decisions().getFirst().id(),"");
        api.action(http,b.goal().id(),action);
        for(int i=0;i<300 && beats.running("builtin");i++) Thread.sleep(20);
        api.action(http,b.goal().id(),action);
        assertEquals("done",board().goal().phase(),board().toString());
        assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
        verify(workspace,times(1)).accept(any(),eq(b.runs().getFirst().artifactHash()));
    }

    @Test void chatApprovalIsBoundToReviewAndDeliversReceiptToSameConversation() throws Exception {
        plan();
        develop("fixed","pass","finish");
        var g=api.create(http,new Work.Create(p,"builtin","C","修复输出",null,null,
                new Work.Coding(repo.id(),command,false),"new"));
        var b=advance(g,false);
        var session=b.channel().sessionId();
        var question=api.messages(http,session).getFirst();
        assertTrue(question.active() && question.coding());
        assertEquals("apply",question.decision().kind());
        assertEquals(b.runs().getFirst().runId(),question.report().runId());
        assertTrue(question.report().evidence().contains(b.runs().getFirst().artifactHash()));
        assertEquals("old\n",Files.readString(source.resolve("result.txt")));
        var reply=new Work.Action(question.version(),"approve",question.decision().id(),"",session,question.messageId(),true);
        api.action(http,g.id(),reply);
        for(int i=0;i<300 && beats.running("builtin");i++) Thread.sleep(20);
        assertEquals("done",board().goal().phase());
        var cards=api.messages(http,session);
        assertEquals(2,cards.size());
        assertTrue(cards.getLast().report().delivered());
        assertFalse(cards.getFirst().active());
        assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
        verify(workspace,times(1)).accept(any(),eq(b.runs().getFirst().artifactHash()));
    }

    @Test void failedTestAndReviewNeverApply() throws Exception {
        plan();
        develop("wrong","pass","finish");
        develop("fixed","revise","finish");
        var b=advance(create("D",true),false);
        assertEquals("waiting",b.goal().phase(),b.toString());
        assertEquals(2,b.items().getFirst().revisions());
        assertEquals("FAILED",b.runs().get(1).validation());
        assertEquals("old\n",Files.readString(source.resolve("result.txt")));
        verify(workspace,never()).accept(any(),any());
    }

    @Test void changedArtifactAfterApprovalCannotBeDelivered() throws Exception {
        plan();
        develop("fixed","pass","finish");
        var b=advance(create("D",false),false);
        assertEquals("waiting",b.goal().phase(),b.toString());
        Files.writeString(files.checkout(b.runs().getFirst().runId()).resolve("result.txt"),"changed");
        api.action(http,b.goal().id(),new Work.Action(b.goal().version(),"approve",b.decisions().getFirst().id(),""));
        for(int i=0;i<300 && beats.running("builtin");i++) Thread.sleep(20);
        assertTrue(board().goal().paused(),board().toString());
        verify(workspace,never()).accept(any(),any());
    }

    @Test void expiredLeaseRecoversCompletedDiscoveryAndInterruptedDeliveryWithoutRepeatingModelCalls() throws Exception {
        plan();
        var g=create("D",true);
        var job=work.claim(new WorkService.Target(owner,g.id(),g.version()),false);
        coding.advance(job,context.read(owner,g),coding.config(g.id()),work,false,new OpenAiChatClient.CallControl());
        assertEquals(1,board().runs().size());
        db.update("UPDATE work_goal SET lease_until=0 WHERE id=?",g.id());
        beats.saveHeartbeat("builtin",null,"mock",true,5000L);
        try {
            var planned=advance(board().goal(),true);
            assertEquals("execute",planned.goal().phase(),planned.toString());
            assertEquals(1,planned.runs().size());
            develop("fixed","pass","finish");
            var approved=advance(planned.goal(),true);
            assertEquals("verify",approved.goal().phase(),approved.toString());
            String id=approved.runs().getFirst().runId();
            db.update("UPDATE work_item SET status='applying' WHERE goal_id=?",g.id());
            store.phase(id,"ACCEPTING",null);
            store.recover();
            assertEquals("INTERRUPTED",store.run(id,owner).status());
            var delivered=advance(approved.goal(),true);
            assertEquals("done",delivered.goal().phase(),delivered.toString());
            assertEquals("fixed\n",Files.readString(source.resolve("result.txt")));
            verify(client,times(7)).chatRaw(any(),any(),any(),anyString(),any());
        } finally { beats.setHeartbeatEnabled("builtin",false); }
    }

    @Test void developerCanStopForDecisionBeforeTestsAndResumeAfterDirection() throws Exception {
        plan();
        answer("""
                {"action":"ask","question":"是否保留旧格式？","recommendation":"保留旧格式并提供选项"}
                """);
        var b=advance(create("D",true),false);
        assertEquals("waiting",b.goal().phase(),b.toString());
        assertEquals("是否保留旧格式？",b.decisions().getFirst().question());
        verify(commands,never()).start(any(),any(),anyInt());
        var next=api.action(http,b.goal().id(),new Work.Action(b.goal().version(),"approve",b.decisions().getFirst().id(),""));
        assertEquals("execute",next.phase());
        assertEquals("保留旧格式并提供选项",next.direction());
        develop("fixed","pass","finish");
        var done=advance(next,false);
        assertEquals("done",done.goal().phase(),done.toString());
        assertEquals(1,done.items().size());
    }

    @Test void reviewerMustReadDiffAndCannotPassWithOnlyText() throws Exception {
        plan();
        develop("fixed","pass","finish");
        answers.removeIf(raw->raw.message().toString().contains("git_diff"));
        var b=advance(create("D",true),false);
        assertTrue(b.goal().paused(),b.toString());
        assertTrue(b.goal().error().contains("差异审查"));
        verify(workspace,never()).accept(any(),any());
        var replanned=api.action(http,b.goal().id(),new Work.Action(b.goal().version(),"replan",null,null));
        assertEquals("discover",replanned.phase());
        assertFalse(replanned.paused());
        assertEquals("dropped",board().items().getFirst().status());
    }

    @Test void pauseInvalidatesTheGrantEvenDuringARequest() throws Exception {
        var g=create("D",true);
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        plan();
        doAnswer(inv->{
            entered.countDown();
            release.await(5,java.util.concurrent.TimeUnit.SECONDS);
            return answers.remove();
        }).when(client).chatRaw(any(),any(),any(),anyString(),any());
        var thread=Thread.startVirtualThread(()->advance(g,false));
        try {
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            var b=board();
            api.action(http,g.id(),new Work.Action(b.goal().version(),"pause",null,null));
        } finally { release.countDown(); }
        thread.join(6000);
        assertFalse(thread.isAlive());
        assertTrue(board().goal().paused());
        assertTrue(board().items().isEmpty());
        verify(client,times(1)).chatRaw(any(),any(),any(),anyString(),any());
        verify(workspace,never()).accept(any(),any());
    }

    @Test void deletionWaitsForCriticalWriteAndKeepsRepository() throws Exception {
        plan();
        develop("fixed","pass","finish");
        var review=advance(create("C",false),false);
        var goal=work.act(owner,review.goal().id(),new Work.Action(review.goal().version(),"approve",
                review.decisions().getFirst().id(),""));
        assertEquals("verify",goal.phase());
        var job=work.claim(new WorkService.Target(owner,goal.id(),goal.version()),false);
        db.update("UPDATE work_item SET status='applying' WHERE goal_id=?",goal.id());
        assertEquals(409,assertThrows(DomainException.class,()->deletion.delete(p,owner)).statusCode());
        assertEquals(repo.id(),bindings.find(p).orElseThrow().repositoryId());
        work.authorized(job,false);
        db.update("UPDATE work_item SET status='approved' WHERE goal_id=?",goal.id());
        assertEquals(1,deletion.delete(p,owner));
        assertTrue(bindings.find(p).isEmpty());
        assertThrows(DomainException.class,()->work.authorized(job,false));
        assertEquals("old\n",Files.readString(source.resolve("result.txt")));
        assertTrue(Files.isDirectory(source.resolve(".git")));
        verify(workspace,never()).accept(any(),any());
    }

    @Test void refusesEscalationAndRebinding() {
        assertThrows(DomainException.class,()->create("B",false));
        assertThrows(DomainException.class,()->create("C",true));
        http.setRemoteAddr("203.0.113.1");
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->create("D",true));
        http.setRemoteAddr("127.0.0.1");
        var g=create("C",false);
        db.update("DELETE FROM project_workspace WHERE project_id=?",p);
        assertTrue(advance(g,false).goal().paused());
        verifyNoInteractions(client);
    }
}
