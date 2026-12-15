package cc.ginpika.rukksh.agent.work;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.RukkshApplication;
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
class ProjectHeartbeatTest {
    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry properties) throws Exception {
        Path file = Files.createTempFile("rukksh-work-test-", ".db");
        file.toFile().deleteOnExit();
        properties.add("spring.datasource.url", () -> "jdbc:sqlite:" + file);
    }

    @Autowired ProjectWorkController api;
    @Autowired ProjectStore projects;
    @Autowired HeartbeatService heartbeats;
    @Autowired JdbcTemplate db;
    @MockitoBean OpenAiChatClient client;
    @MockitoSpyBean SettingsService settings;

    @Test void emptyRosterCanStartAndResumeOnlyAfterAuthenticatedDecision() throws Exception {
        var http = new MockHttpServletRequest();
        assertThrows(DomainException.class, () -> api.boards(http,null));
        http.setAttribute(SsoInterceptor.ATTR,SsoUser.dev());
        projects.insert("p","local-dev","项目","software",false,"active","跨会话恢复");
        var goal = api.create(http,new Work.Create("p","builtin","D","持续跟进",null,null));
        var answers = new ConcurrentLinkedQueue<>(List.of(ProjectWorkTest.PLAN,ProjectWorkTest.REPORT,ProjectWorkTest.ASK,
                ProjectWorkTest.PLAN.replace("检查恢复","分类提醒")));
        doReturn(new SettingsService.ResolvedModel("mock",new ModelTarget("http://fixture","key","model"),65536,4096))
                .when(settings).resolveChat("mock");
        when(client.chatRaw(any(),any(),any(),anyString(),any())).thenAnswer(call ->
                new OpenAiChatClient.RawResult(new ObjectMapper().createObjectNode().put("content",answers.remove()),"{}"));
        heartbeats.saveHeartbeat("builtin",null,"mock",true,5000L);
        try {
            for (String phase : List.of("execute","verify","waiting","waiting")) {
                tick();
                assertEquals(phase, api.boards(http,"p").getFirst().goal().phase());
            }
            assertEquals(1,answers.size());
            assertEquals("下一步看提醒吗？",api.inbox(http).getFirst().title());
            var board = api.boards(http,"p").getFirst();
            var reply = new Work.Action(board.goal().version(),"approve",board.decisions().getFirst().id(),"");
            api.action(http,goal.id(),reply);
            api.action(http,goal.id(),reply);
            tick();
            assertEquals(2,api.boards(http,"p").getFirst().items().size());
            assertTrue(answers.isEmpty());
        } finally { heartbeats.setHeartbeatEnabled("builtin",false); }
    }

    private void tick() throws InterruptedException {
        db.update("UPDATE heartbeat SET last_beat_at=NULL WHERE agent_id='builtin'");
        ReflectionTestUtils.invokeMethod(heartbeats,"scan");
        for (int n=0;n<300;n++) {
            if (!heartbeats.running("builtin") && db.queryForObject(
                    "SELECT count(*) FROM heartbeat_run WHERE agent_id='builtin' AND status='running'",Integer.class)==0) return;
            Thread.sleep(20);
        }
        fail("项目心跳未释放");
    }
}
