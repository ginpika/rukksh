package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatToolDetailsTest {
    private final ObjectMapper om = new ObjectMapper();

    @Test void sameNameCallsRemainIndependentAcrossReconnectResetAndFinish() {
        var live = new ChatLiveStore();
        var run = live.start("s", 42, "question");
        live.tool(run, "a", "read_file", "{\"path\":\"a\"}");
        live.tool(run, "b", "read_file", "{\"path\":\"b\"}");
        live.toolResult(run, new ChatDtos.ToolResult("b", "second"));
        var received = new ArrayList<ChatDtos.ToolResult>();
        assertTrue(live.attach("s", (name, data) -> {
            if ("snapshot".equals(name)) {
                var trace = ((ChatDtos.LiveRun) data).trace();
                assertNull(trace.getFirst().result());
                assertEquals("second", trace.getLast().result());
            }
            if ("tool_result".equals(name)) received.add((ChatDtos.ToolResult) data);
            return true;
        }));
        live.toolResult(run, new ChatDtos.ToolResult("a", "first"));
        assertEquals(List.of(new ChatDtos.ToolResult("a", "first")), received);
        live.round(run, 1);
        live.reset(run, 1);
        live.delta(run, null, "answer");
        var trace = live.finish(run, "answer").trace();
        assertEquals("first", trace.getFirst().result());
        assertEquals("second", trace.getLast().result());
        assertNotNull(trace.getLast().progressMs());
    }

    @Test void historyIsScopedToAssistantAndSessionAndPairsWithinEachBatch() throws Exception {
        String rounds = """
                [{"role":"assistant","tool_calls":[{"id":"a","function":{"name":"read_file"}},
                                                   {"id":"b","function":{"name":"read_file"}}]},
                 {"role":"tool","tool_call_id":"a","content":"first"},
                 {"role":"tool","tool_call_id":"b","content":"second"},
                 {"role":"assistant","tool_calls":[{"id":"a","function":{"name":"read_file"}}]},
                 {"role":"tool","tool_call_id":"a","content":"third"}]
                """;
        try (var f = new ChatSessionClearTest.Fixture()) {
            f.addAiSession("s", null, 0);
            f.addAiSession("other", null, 0);
            long id = f.messages.insert("s", "assistant", "answer", null, null, rounds, null, null);
            long user = f.messages.insert("s", "user", "question", null, null, rounds, null, null);
            assertEquals("first", f.service.toolResult("s", id, 0));
            assertEquals("second", f.service.toolResult("s", id, 1));
            assertEquals("third", f.service.toolResult("s", id, 2));
            assertNull(f.service.toolResult("s", id, 3));
            assertNull(f.service.toolResult("other", id, 0));
            assertNull(f.service.toolResult("s", user, 0));
        }
    }

    @Test void sensitiveAndIncompleteHistoryDoesNotExposeOtherResults() {
        String rounds = """
                [{"role":"assistant","tool_calls":[{"id":"a","function":{"name":"read_client_environment"}}]},
                 {"role":"tool","tool_call_id":"a","content":"private"}]
                """;
        assertTrue(ChatTraceCodec.readToolResult(om, rounds, 0).contains("隐藏"));
        assertTrue(ChatTraceCodec.readToolResult(om, rounds.replace("read_client_environment", "read_context_source"), 0).contains("隐藏"));
        assertNull(ChatTraceCodec.readToolResult(om, rounds.replace("\"id\":\"a\"", "\"id\":\"b\""), 0));
        assertNull(ChatTraceCodec.readToolResult(om, null, 0));
        assertNull(ChatTraceCodec.readToolResult(om, "[", 0));
        assertNull(ChatTraceCodec.readToolResult(om, rounds, -1));
    }
}
