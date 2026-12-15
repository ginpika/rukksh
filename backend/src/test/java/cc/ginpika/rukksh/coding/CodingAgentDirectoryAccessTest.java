package cc.ginpika.rukksh.coding;

import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.ai.runtime.AgentActivitySource;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.web.advice.WebExceptionAdvice;
import cc.ginpika.rukksh.web.controller.AgentController;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CodingAgentDirectoryAccessTest {
    private final AgentDirectory directory=mock(AgentDirectory.class);
    private final TaskStore tasks=mock(TaskStore.class);
    private final AgentActivitySource activity = mock(AgentActivitySource.class);
    private final CodingService coding=mock(CodingService.class);
    private MockMvc mvc;

    @BeforeEach void setup(){
        var row=new AgentStore.AgentRow(BuiltinAgents.CORE,"默认助手",true,null,"model",0,null,null,null,0,0,null,null);
        when(directory.peer(BuiltinAgents.CORE)).thenReturn(Optional.of(row));when(directory.peers()).thenReturn(List.of(row));
        when(directory.declaredTerminals(row)).thenReturn(List.of());
        when(tasks.recent(BuiltinAgents.CORE,null,100)).thenReturn(List.of(task(1,"coding","r1"),task(2,"coding","r2"),task(3,"agent",null)));
        when(coding.ownsTask("alice",1)).thenReturn(true);
        var controller=new AgentController(directory,null,null,new ObjectMapper(),null,null,null,null,tasks,null,null,List.of(activity));
        controller.setCoding(coding);mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new WebExceptionAdvice()).build();
    }
    private TaskStore.TaskRow task(long id,String origin,String payload){return new TaskStore.TaskRow(id,null,"coding".equals(origin)?"code":"subagent","pending","task "+id,null,BuiltinAgents.CORE,null,"p1",null,payload,origin,0,0);}

    @Test void workingCombinesTasksAndScopedActivityWithoutDisclosingTaskDetails() throws Exception {
        when(tasks.workingAgentIds()).thenReturn(List.of("chat"));
        when(activity.activities("alice", null)).thenReturn(List.of(
                new AgentActivitySource.Activity("chat", 0, 1, 0),
                new AgentActivitySource.Activity("idle", 0, 0, 1),
                new AgentActivitySource.Activity(BuiltinAgents.CORE, 1, 0, 0)));
        mvc.perform(get("/api/agents/working")
                        .requestAttr(SsoInterceptor.ATTR,new SsoUser("alice","alice","alice","","user","")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0]").value("chat")).andExpect(jsonPath("$[1]").value(BuiltinAgents.CORE));
        mvc.perform(get("/api/agents/working")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0]").value("chat"));
    }

    @Test void defaultAgentRemainsAChatIdentityWhileOwningCodingTasks() throws Exception {
        mvc.perform(get("/api/agents/peers")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(BuiltinAgents.CORE))
                .andExpect(jsonPath("$[0].builtin").value(true)).andExpect(jsonPath("$[0].executionKind").value("CHAT"));
    }
    @Test void actionLogLinksOwnedCodingTasksAndHidesAnotherUsersTasks() throws Exception {
        mvc.perform(get("/api/agents/"+BuiltinAgents.CORE+"/tasks")
                        .requestAttr(SsoInterceptor.ATTR,new SsoUser("alice","alice","alice","","user","")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].codingRunId").value("r1")).andExpect(jsonPath("$[0].execId").doesNotExist())
                .andExpect(jsonPath("$[1].id").value(3));
    }
    @Test void missingActorDoesNotRevealCodingTasksThroughTheGenericLog() throws Exception {
        mvc.perform(get("/api/agents/"+BuiltinAgents.CORE+"/tasks"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(3));
    }
}
