package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.RukkshApplication;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.knowledge.dto.SearchDtos.WebResult;
import cc.ginpika.rukksh.ai.knowledge.web.DeepSeekWebClient;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.config.DeepSeekWebSettings;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(classes = RukkshApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "rukksh.heartbeat.initial-delay-ms=3600000")
class ChatWebToolsIntegrationTest {
    @TempDir static Path root;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", () -> "jdbc:sqlite:" + root.resolve("web.db"));
        p.add("rukksh.coding.data-dir", () -> root.resolve("ide").toString());
    }

    @Autowired ChatTurnRunner runner;
    @Autowired HubSessionStore sessions;
    @Autowired DeepSeekWebSettings webSettings;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper om;
    @MockitoBean OpenAiChatClient model;
    @MockitoBean DeepSeekWebClient web;
    @MockitoSpyBean SettingsService settings;

    @Test void onlyExplicitToolCallsSendQueriesAndAddWebEvidence() {
        webSettings.save(new DeepSeekWebSettings.Draft("https://api.deepseek.com", "fixture", true, true, true, 5, 2));
        var config = webSettings.resolve();
        var target = new ModelTarget("http://fixture", "key", "model");
        doReturn(new SettingsService.ResolvedModel("fixture", target, 64000, null))
                .when(settings).resolveChat(nullable(String.class));
        sessions.insert("chat", "按需联网");
        String url = "https://example.com/news";
        when(web.search(config, "发布公告", 5, true)).thenReturn(List.of(
                new WebResult("公告", url, "", "", "检索摘要A123", "", "", 0, 0)));
        when(web.fetch(config, url)).thenReturn(new DeepSeekWebClient.Page("公告", url, "完整正文B456"));
        var calls = new AtomicInteger();
        when(model.chatRaw(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            ObjectNode body = inv.getArgument(1);
            OpenAiChatClient.SubmissionListener listener = inv.getArgument(5);
            listener.submitted(body, 1000);
            int round = calls.getAndIncrement();
            String messages = body.path("messages").toString();
            if (round < 2) {
                verifyNoInteractions(web);
                assertTrue(ToolRegistry.exposed(body, "search_web"));
                assertTrue(ToolRegistry.exposed(body, "fetch_web"));
                assertFalse(messages.contains("web_knowledge"));
                assertFalse(messages.contains("<rukksh-web-search"));
            }
            if (round == 1) return call("search_web", "query", "发布公告");
            if (round == 2) {
                assertTrue(messages.contains("检索摘要A123"));
                return call("fetch_web", "url", url);
            }
            if (round == 3) assertTrue(messages.contains("完整正文B456"));
            return new OpenAiChatClient.RawResult(om.createObjectNode().put("content", "收到"), "fixture", "stop");
        });
        try (var ignored = UserScope.bind("local-dev")) {
            runner.chat("chat", "你是谁", null, null, null, "local-dev");
            verifyNoInteractions(web);
            runner.chat("chat", "请联网查一下新版本的发布公告并阅读全文", null, null, null, "local-dev");
        }
        assertEquals(4, calls.get());
        verify(web).search(config, "发布公告", 5, true);
        verify(web).fetch(config, url);
        verifyNoMoreInteractions(web);
        assertEquals(List.of("search_web", "fetch_web"),
                jdbc.queryForList("SELECT tool FROM rag_recall WHERE channel='web' ORDER BY id", String.class));
    }

    private OpenAiChatClient.RawResult call(String tool, String key, String value) {
        var msg = om.createObjectNode();
        msg.putArray("tool_calls").addObject().put("id", "call_" + tool).put("type", "function")
                .putObject("function").put("name", tool).put("arguments", om.createObjectNode().put(key, value).toString());
        return new OpenAiChatClient.RawResult(msg, "fixture", "tool_calls");
    }
}
