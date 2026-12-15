package cc.ginpika.rukksh.coding;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.coding.config.CodingProps;
import cc.ginpika.rukksh.coding.context.CodingContext;
import cc.ginpika.rukksh.coding.engine.CodingTools;
import cc.ginpika.rukksh.coding.integration.CodingAgent;
import cc.ginpika.rukksh.coding.repository.CodingWorkspace;
import cc.ginpika.rukksh.coding.runner.CodingProcesses;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.coding.workspace.WorkspaceProjects;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CodingAgentGatewayTest {
    private final ObjectMapper json=new ObjectMapper();
    private final CodingStore store=mock(CodingStore.class);
    private final CodingWorkspace files=mock(CodingWorkspace.class);
    private final CodingContext context=mock(CodingContext.class);
    private final ModelLoop loop=mock(ModelLoop.class);
    private final SettingsService settings=mock(SettingsService.class);
    private final WorkspaceProjects projects=mock(WorkspaceProjects.class);
    private final CodingAgent agent=mock(CodingAgent.class);
    private final CodingTools tools=mock(CodingTools.class);

    @Test void collaborationWithoutWorkspaceCannotListOrStartAnExistingRepository() {
        when(projectWorkspaces.scope("collaboration")).thenReturn(new cc.ginpika.rukksh.project.ProjectWorkspaceStore.Scope(true,"project",null));
        assertTrue(facade.assistantTool("alice",json.createObjectNode().put("action","list"),"key","collaboration").contains("未绑定"));
        assertTrue(facade.assistantTool("alice",json.createObjectNode().put("action","start").put("repositoryId","p1").put("prompt","goal"),"key","collaboration").contains("未绑定"));
        verifyNoInteractions(projects); verify(store,never()).repositories(anyString());
    }

    @Test void collaborationListsOnlyItsExplicitRepositoryAndRejectsOtherProjectsAndRuns() throws Exception {
        when(projectWorkspaces.scope("collaboration")).thenReturn(new cc.ginpika.rukksh.project.ProjectWorkspaceStore.Scope(true,"project","p1"));
        when(agent.toolProfile("builtin")).thenReturn(new Agent("coding","编码 Agent",null));
        when(projects.projects("alice")).thenReturn(List.of(new CodingProject("p1","本项目","w","工作空间","ssh","new-app",null,true,0),new CodingProject("p2","其他现有项目","w","工作空间","ssh","old-app",null,true,0)));
        when(store.repositories("alice")).thenReturn(List.of(new Repository("p1","alice","本项目","workspace://w/new-app",null,null,0),new Repository("p2","alice","其他现有项目","workspace://w/old-app",null,null,0)));
        String listed=facade.assistantTool("alice",json.createObjectNode().put("action","list"),"key","collaboration");
        assertTrue(listed.contains("new-app")); assertFalse(listed.contains("old-app"));
        assertTrue(facade.assistantTool("alice",json.createObjectNode().put("action","start").put("repositoryId","p2").put("prompt","goal"),"key","collaboration").contains("只能在当前"));
        doReturn(new Run("foreign",1,"alice","p2","goal",null,Mode.PLAN,Runner.DOCKER,"COMPLETED",1,0,null,null,"NONE",null,0,0)).when(facade).require("alice","foreign");
        assertTrue(facade.assistantTool("alice",json.createObjectNode().put("action","resume").put("runId","foreign"),"key","collaboration").contains("不属于当前"));
        verify(facade,never()).submit(anyString(),any(),anyString());
    }
    private final cc.ginpika.rukksh.project.ProjectWorkspaceStore projectWorkspaces=mock(cc.ginpika.rukksh.project.ProjectWorkspaceStore.class);
    private final CodingService facade=spy(new CodingService(new CodingProps(),store,files,mock(CodingProcesses.class),
            tools,context,loop,settings,json,projects,agent,projectWorkspaces));
    private final Run run=new Run("r1",1,"alice","p1","goal","agent-model",Mode.PLAN,Runner.WORKSPACE,"QUEUED",1,0,null,null,"NOT_RUN",null,0,0);

    @AfterEach void close(){facade.close();}
    @Test void studioSubmissionUsesSharedAgentModelIdentityAndAuthenticatedWorkerScope() throws Exception {
        when(store.repository("p1","alice")).thenReturn(new Repository("p1","alice","project","workspace://w1/app",null,null,0));
        when(projects.binding("p1")).thenReturn(new WorkspaceProjects.Binding("p1","w1","app","/workspace/app","fingerprint"));
        when(projects.project("alice","p1")).thenReturn(new CodingProject("p1","project","w1","workspace","ssh","app",null,true,0));
        when(agent.modelId("builtin",null)).thenReturn("agent-model");when(agent.instructions("builtin")).thenReturn("shared identity");
        when(settings.resolveChatModel("agent-model")).thenReturn(new ModelTarget("fixture","key","model"));
        when(settings.chatContextWindow("agent-model")).thenReturn(32000);
        when(store.create(eq("alice"),any(),anyInt(),eq("request-1"),isNull(),eq("shared identity"))).thenReturn(run);
        when(store.profile("r1")).thenReturn(new CodingStore.Profile(BuiltinAgents.CORE,null,"shared identity"));
        when(store.run("r1","alice")).thenReturn(run);
        when(projects.bound(run)).thenReturn(true);
        when(context.messages(eq(run),any(),isNull(),eq("shared identity"))).thenReturn(json.createArrayNode());
        when(files.diff("r1")).thenReturn(new Diff("hash",List.of(),"",false));
        CountDownLatch completed=new CountDownLatch(1);
        OpenAiChatClient client=mock(OpenAiChatClient.class);
        var truncated=json.createObjectNode().put("role","assistant").put("reasoning_content","先检查当前项目入口");
        truncated.putArray("tool_calls").addObject().putObject("function").put("name","apply_patch").put("arguments","{\"patches\":[");
        var complete=json.createObjectNode().put("role","assistant");
        complete.putArray("tool_calls").addObject().put("id","complete-read").put("type","function").putObject("function").put("name","read_file").put("arguments","{\"path\":\"README.md\"}");
        when(client.chatRaw(any(),any(),any(),anyString(),any())).thenReturn(
                new OpenAiChatClient.RawResult(truncated,"raw","length"),
                new OpenAiChatClient.RawResult(complete,"raw","tool_calls"),
                new OpenAiChatClient.RawResult(json.createObjectNode().put("role","assistant").put("content","answer"),"raw","stop"));
        when(tools.execute(eq(run),any(),anyList(),any())).thenReturn(List.of("file read result"));
        when(loop.run(any())).thenAnswer(inv->{
            assertEquals(BuiltinAgents.CORE,AgentScope.get());assertEquals("alice",UserScope.get());
            ModelLoop.Spec spec=inv.getArgument(0);
            assertFalse(spec.body().has("max_tokens"),"Unknown provider output capability must not be forced to 8192");
            return new ModelLoop(client).run(spec);
        });
        doAnswer(inv->{if("REVIEWABLE".equals(inv.getArgument(1))){completed.countDown();}return null;}).when(store).phase(anyString(),anyString(),any());
        assertEquals(run,facade.submit("alice",new StartRun("p1","goal",null,Mode.PLAN,Runner.DOCKER,10),"request-1"));
        assertTrue(completed.await(3,TimeUnit.SECONDS),"Mocked coding worker must finish without network or filesystem operations");
        verify(store).create("alice",new StartRun("p1","goal","agent-model",Mode.PLAN,Runner.WORKSPACE,0),0,"request-1",null,"shared identity");
        verify(client,times(3)).chatRaw(any(),any(),any(),anyString(),any());
        verify(tools,times(1)).execute(eq(run),any(),argThat(calls->calls.size()==1 && calls.getFirst().path("id").asText().equals("complete-read")),any());
        verify(store).event(eq("r1"),eq("response.truncated"),any());
        verify(store).event(eq("r1"),eq("reasoning.finished"),argThat(payload->payload instanceof java.util.Map<?,?> row && "先检查当前项目入口".equals(row.get("text"))));
        assertNull(AgentScope.get());assertNull(UserScope.get());
    }

    @Test void repeatedDefaultModelRequestReturnsOriginalTaskAfterAgentConfigChanges(){
        when(store.request("alice","same-key")).thenReturn(run);when(store.requestedModel("r1")).thenReturn(null);
        when(projects.binding("p1")).thenReturn(new WorkspaceProjects.Binding("p1","w1","app","/workspace/app","fingerprint"));
        assertEquals(run,facade.submit("alice",new StartRun("p1","goal",null,Mode.PLAN,Runner.DOCKER,null),"same-key"));
        verify(agent,never()).modelId(any(),any());verify(store,never()).create(anyString(),any(),anyInt(),any(),any(),any());
    }
    @Test void unsetAgentModelResolvesTheSavedGlobalModelBeforeTaskCreation(){
        when(store.repository("p1","alice")).thenReturn(new Repository("p1","alice","project","/fixture",null,null,0));
        when(settings.chatModelId(null)).thenReturn("saved-default");
        when(settings.resolveChatModel("saved-default")).thenReturn(new ModelTarget("fixture","","not-configured"));
        assertThrows(DomainException.class,()->facade.submit("alice",new StartRun("p1","goal",null,Mode.PLAN,Runner.DOCKER,10)));
        verify(settings).resolveChatModel("saved-default");verify(store,never()).create(anyString(),any(),anyInt(),any(),any(),any());
    }

    @Test void agentStartLinksTheSameRunToItsOriginatingConversation() throws Exception {
        doReturn(run).when(facade).submit(eq("alice"),any(StartRun.class),eq("gateway-request"));
        when(agent.toolProfile("planner")).thenReturn(new Agent("planner","编码 Agent","agent-model"));
        String result=AgentScope.run("planner",()->facade.assistantTool("alice",json.createObjectNode()
                .put("action","start").put("repositoryId","p1").put("prompt","goal"),"gateway-request","chat-session"));
        assertEquals("r1",json.readTree(result).path("run").path("id").asText());
        assertEquals("#/coding?project=p1&run=r1",json.readTree(result).path("url").asText());
        verify(facade).submit("alice",new StartRun("p1","goal",null,Mode.PLAN,Runner.DOCKER,null,null,true,
                "planner","chat-session"),"gateway-request");
        assertEquals("planner",json.readTree(result).path("agent").path("id").asText());
    }

    @Test void missingUserAndCommandModeAreRejectedByTheGateway(){
        assertTrue(facade.assistantTool(null,json.createObjectNode().put("action","list"),null).contains("已认证用户"));
        assertTrue(facade.assistantTool("alice",json.createObjectNode().put("action","start").put("mode","EXECUTE").put("repositoryId","p1").put("prompt","goal"),null).contains("仅支持 PLAN/EDIT"));
        verify(store,never()).create(anyString(),any(),anyInt(),any(),any(),any());
    }

    @Test void continuingACommandTaskCannotBypassWorkbenchAuthorization(){
        Run command=new Run("r1",1,"alice","p1","goal",null,Mode.EXECUTE,Runner.WORKSPACE,"PAUSED",1,0,null,null,"NOT_RUN",null,0,0);
        when(store.run("r1","alice")).thenReturn(command);
        assertTrue(facade.assistantTool("alice",json.createObjectNode().put("action","resume").put("runId","r1"),null).contains("工作台操作"));
        verify(store,never()).nextAttempt(anyString());
    }
    @Test void readingAnotherUsersTaskDoesNotExposeIt(){
        assertTrue(facade.assistantTool("bob",json.createObjectNode().put("action","read").put("runId","r1"),null).contains("不存在"));
        verify(store).run("r1","bob");
    }
    @Test void readingAnActiveTaskWaitsForItsCompletionInsteadOfReturningImmediately() throws Exception {
        when(store.repository("p1","alice")).thenReturn(new Repository("p1","alice","project","workspace://w1/app",null,null,0));
        when(projects.binding("p1")).thenReturn(new WorkspaceProjects.Binding("p1","w1","app","/workspace/app","fingerprint"));
        when(projects.project("alice","p1")).thenReturn(new CodingProject("p1","project","w1","workspace","ssh","app",null,true,0));
        when(agent.modelId("builtin",null)).thenReturn("agent-model");when(agent.instructions("builtin")).thenReturn("identity");
        when(settings.resolveChatModel("agent-model")).thenReturn(new ModelTarget("fixture","key","model"));
        when(settings.chatContextWindow("agent-model")).thenReturn(32000);
        when(store.profile("r1")).thenReturn(new CodingStore.Profile(BuiltinAgents.CORE,null,"identity"));
        when(store.create(eq("alice"),any(),eq(0),eq("wait-test"),isNull(),eq("identity"))).thenReturn(run);
        when(store.run("r1","alice")).thenReturn(run);
        when(context.messages(eq(run),any(),isNull(),any())).thenReturn(json.createArrayNode());
        when(files.diff("r1")).thenReturn(new Diff("hash",List.of(),"",false));
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        when(loop.run(any())).thenAnswer(inv->{
            entered.countDown();assertTrue(release.await(3,TimeUnit.SECONDS));
            return new ModelLoop.Result("done","raw",ModelLoop.End.ANSWERED,256,json.createObjectNode().put("role","assistant").put("content","done"));
        });
        facade.submit("alice",new StartRun("p1","goal",null,Mode.PLAN,Runner.WORKSPACE,1),"wait-test");
        assertTrue(entered.await(2,TimeUnit.SECONDS));
        var reading=java.util.concurrent.CompletableFuture.supplyAsync(()->facade.assistantTool("alice",json.createObjectNode().put("action","read").put("runId","r1"),null));
        try {
            assertThrows(java.util.concurrent.TimeoutException.class,()->reading.get(100,TimeUnit.MILLISECONDS));
        } finally {release.countDown();}
        assertEquals("r1",json.readTree(reading.get(2,TimeUnit.SECONDS)).path("id").asText());
        verify(loop,times(1)).run(any());
    }


    @Test void interactiveCommandsWaitForTheOwnerAndNeverGrantTheRestOfTheBatch() throws Exception {
        var interactive=new Run("r1",1,"alice","p1","goal","agent-model",Mode.INTERACTIVE,Runner.WORKSPACE,
                "RUNNING",1,0,null,null,"NOT_RUN",null,0,0);
        var repo=new Repository("p1","alice","project","workspace://w1/app",null,"npm test",0);
        var runner=mock(CodingProcesses.class);
        var realTools=new CodingTools(json,files,runner,store);
        when(files.mutex("r1")).thenReturn(new Object());
        when(files.diff("r1")).thenReturn(new Diff("hash",List.of(),"",false));
        when(store.repository("p1","alice")).thenReturn(repo);
        when(store.run("r1","alice")).thenReturn(interactive);
        when(store.create(eq("alice"),any(),anyInt(),eq("ask"),isNull(),any())).thenReturn(interactive);
        when(projects.binding("p1")).thenReturn(new WorkspaceProjects.Binding("p1","w1","app","/workspace/app","fingerprint"));
        when(projects.project("alice","p1")).thenReturn(new CodingProject("p1","project","w1","workspace","ssh","app",null,true,0));
        when(projects.bound(interactive)).thenReturn(true);
        when(agent.modelId("builtin",null)).thenReturn("agent-model");
        when(settings.resolveChatModel("agent-model")).thenReturn(new ModelTarget("fixture","key","model"));
        when(settings.chatContextWindow("agent-model")).thenReturn(32000);
        when(context.messages(eq(interactive),any(),isNull(),any())).thenReturn(json.createArrayNode());
        var requests=new java.util.concurrent.LinkedBlockingQueue<com.fasterxml.jackson.databind.JsonNode>();
        doAnswer(inv->{requests.add(json.valueToTree((Object)inv.getArgument(2)));return 1L;})
                .when(store).event(eq("r1"),eq("command.requested"),any());
        var validation=json.createObjectNode().put("id","one");
        validation.putObject("function").put("name","run_validation").put("arguments","{\"command\":\"other\"}");
        var process=json.createObjectNode().put("id","two");
        process.putObject("function").put("name","start_process").put("arguments","{\"command\":\"npm run build\"}");
        var results=new java.util.concurrent.CompletableFuture<List<String>>();
        when(loop.run(any())).thenAnswer(inv->{
            ModelLoop.Spec spec=inv.getArgument(0);
            results.complete(spec.dispatch().execute(List.of(validation,process)));
            return new ModelLoop.Result("done","raw",ModelLoop.End.ANSWERED,1,json.createObjectNode().put("role","assistant").put("content","done"));
        });
        var service=new CodingService(new CodingProps(),store,files,runner,realTools,context,loop,settings,json,projects,agent,projectWorkspaces);
        try {
            service.submitFromUser("alice",new StartRun("p1","goal",null,Mode.INTERACTIVE,Runner.WORKSPACE,null),"ask");
            var first=requests.poll(3,TimeUnit.SECONDS);
            assertNotNull(first);
            assertEquals("npm test",first.path("command").asText());
            String key=first.path("requestId").asText();
            assertThrows(DomainException.class,()->service.decideCommand("bob","r1",new CommandDecision(key,true)));
            assertThrows(DomainException.class,()->service.decideCommand("alice","r1",new CommandDecision("wrong",true)));
            service.decideCommand("alice","r1",new CommandDecision(key,false));
            var second=requests.poll(3,TimeUnit.SECONDS);
            assertNotNull(second);
            assertEquals("npm run build",second.path("command").asText());
            assertThrows(DomainException.class,()->service.decideCommand("alice","r1",new CommandDecision(key,true)));
            verify(runner,never()).start(any(),any(),anyInt());
            service.decideCommand("alice","r1",new CommandDecision(second.path("requestId").asText(),true));
            assertTrue(results.get(3,TimeUnit.SECONDS).getFirst().contains("DENIED"));
            verify(store,timeout(3000)).phase("r1","COMPLETED",null);
            verify(runner).start(any(),eq("npm run build"),anyInt());
            verify(runner,times(1)).start(any(),any(),anyInt());
            verify(store,never()).phase("r1","REVIEWABLE",null);
            verify(store,never()).mode(any(),any());
        } finally {service.close();}
    }

    @Test void interactiveCommandsCannotBypassApprovalViaNormalToolDispatch() {
        var runner=mock(CodingProcesses.class);
        var realTools=new CodingTools(json,files,runner,store);
        when(files.mutex("r1")).thenReturn(new Object());
        var interactive=new Run("r1",1,"alice","p1","goal","agent-model",Mode.INTERACTIVE,Runner.WORKSPACE,
                "RUNNING",1,0,null,null,"NOT_RUN",null,0,0);
        var repo=new Repository("p1","alice","project","workspace://w1/app",null,null,0);
        for(String name:CodingTools.COMMANDS){
            var call=json.createObjectNode().put("id","one");
            call.putObject("function").put("name",name).put("arguments","{\"command\":\"npm test\"}");
            var stopped=new java.util.concurrent.atomic.AtomicBoolean();
            assertTrue(realTools.execute(interactive,repo,List.of(call),stopped).getFirst().contains("DENIED"));
            assertThrows(java.util.concurrent.CancellationException.class,()->realTools.interactiveCommand(
                    interactive,repo,call,stopped,cmd->{stopped.set(true);return true;}));
        }
        verifyNoInteractions(runner);
    }
}
