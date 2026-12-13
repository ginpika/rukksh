package cc.ginpika.rukksh.agent.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.ai.core.tool.ToolValidator;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class AgentRunnerLifecycleTest {
    private final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(ds);
    private final ObjectMapper json = new ObjectMapper();
    private final TaskStore tasks = new TaskStore(jdbc);
    private final SettingsService settings = mock(SettingsService.class);
    private final OpenAiChatClient client = mock(OpenAiChatClient.class);
    private final MemoryIngest ingest = mock(MemoryIngest.class);
    private final MemoryWriter memory = mock(MemoryWriter.class);
    private final AgentRunner runner = new AgentRunner(settings, new AgentRuntime(client), new ExecStore(jdbc), tasks,
            mock(ChangeSetStore.class), json, memory, ingest, mock(ToolValidator.class));

    @BeforeEach void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        when(settings.resolveChatModel(any())).thenReturn(new ModelTarget("http://fixture", "key", "model"));
        when(client.chatRaw(any(), any(), any(), anyString())).thenReturn(
                new OpenAiChatClient.RawResult(json.createObjectNode().put("content", "完成"), "{}"));
    }

    @AfterEach void close() { ds.destroy(); }

    private AgentRunner.Request request(String origin) {
        var messages = json.createArrayNode();
        messages.addObject().put("role", "user").put("content", "测试");
        return new AgentRunner.Request(null, origin, null, "任务", null, messages,
                json.createArrayNode(), null, null, "s", "builtin", "{}");
    }

    @Test void retractedTaskCannotStartAnotherSubmission() {
        var request = request(ExecStore.KIND_AGENT);
        long id = runner.openExec(request);
        jdbc.update("INSERT INTO memory_retracted_source VALUES(?,1)", "task:" + id);
        assertThrows(CancellationException.class, () -> runner.run(request, id));
        assertEquals(TaskStore.ST_CANCELLED, tasks.task(id).orElseThrow().status());
        verifyNoInteractions(client, memory, ingest);
    }

    @Test void failedResolutionCannotLeaveRunningTask() {
        var request = request(ExecStore.KIND_AGENT);
        long id = runner.openExec(request);
        when(settings.resolveChatModel(any())).thenThrow(new IllegalStateException("missing model"));
        assertThrows(IllegalStateException.class, () -> runner.run(request, id));
        assertEquals(TaskStore.ST_FAILED, tasks.task(id).orElseThrow().status());
    }

    @Test void memberMessagesCannotBecomeGlobalMemoriesOfRecipient() {
        var result = runner.run(request(ExecStore.KIND_AGENT_MESSAGE));
        assertEquals(TaskStore.ST_DONE, result.status());
        assertEquals("完成", tasks.artifactsOf(result.execId()).getFirst().content());
        verifyNoInteractions(memory, ingest);
    }

    @Test void failedExtractionDoesNotReverseSuccess() {
        doThrow(new IllegalStateException("queue unavailable")).when(ingest).tapExec(anyString(), anyString());
        var result = runner.run(request(ExecStore.KIND_AGENT));
        assertEquals(TaskStore.ST_DONE, result.status());
        assertEquals(TaskStore.ST_DONE, tasks.task(result.execId()).orElseThrow().status());
        verify(ingest).tapExec("任务", "完成");
    }
}
