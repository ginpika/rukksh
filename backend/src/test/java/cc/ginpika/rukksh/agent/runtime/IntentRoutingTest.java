package cc.ginpika.rukksh.agent.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.ai.core.tool.*;
import cc.ginpika.rukksh.ai.core.tool.memory.ManageProjectTool;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.llm.EmbeddingRanker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IntentRoutingTest {
    final ObjectMapper json = new ObjectMapper();

    private JsonNode call(String args) {
        var call=json.createObjectNode();
        call.putObject("function").put("name","finish_turn").put("arguments",args);
        return call;
    }

    @Test void onlyASingleWellFormedActionCanEndItsOwnSurface() {
        var heartbeat = new TurnControl(TurnControl.Mode.HEARTBEAT, Set.of());
        var group = new TurnControl(TurnControl.Mode.GROUP, Set.of("peer"));
        var pass = call("{\"action\":\"pass\"}");
        var idle = call("{\"action\":\"no_action\"}");
        heartbeat.accept(List.of(pass));
        heartbeat.accept(List.of(idle,pass));
        group.accept(List.of(idle));
        group.accept(List.of(call("")));
        group.accept(List.of(call("{\"action\":\"handoff\",\"member_id\":\"outside\",\"message\":\"ok\"}")));
        assertNull(group.answer());
        assertNull(group.recipient());
        assertFalse(heartbeat.silent());
        heartbeat.accept(List.of(idle));
        assertTrue(heartbeat.silent());
        assertFalse(group.silent());
    }

    @Test void semanticLoadingNeverRanksHiddenOrAlreadyLoadedSchemas() {
        var registry = new ToolRegistry(List.of(new ManageProjectTool(),new NowTool()),json);
        var body=json.createObjectNode();
        var tools=body.putArray("tools");
        var embedding=mock(EmbeddingClient.class);
        when(embedding.configured()).thenReturn(true);
        when(embedding.embedBatch(anyList())).thenAnswer(inv -> {
            List<String> input = inv.getArgument(0);
            assertEquals(2,input.size());
            assertFalse(input.toString().contains("manage_project"));
            return List.of(new float[]{1,0},new float[]{1,0});
        });
        registry.setRanker(new EmbeddingRanker(embedding));
        registry.loadTools(tools,ToolSurface.CHAT,t -> t instanceof NowTool,List.of("manage_project"),"what hour is it");
        assertTrue(ToolRegistry.exposed(body,"now"));
        assertFalse(ToolRegistry.exposed(body,"manage_project"));
        registry.loadTools(tools,ToolSurface.CHAT,t -> t instanceof NowTool,null,"unrelated");
        verify(embedding,times(1)).embedBatch(anyList());
    }

    @Test void failedEmbeddingFallsBackToDirectorySearchOnly() {
        var registry=new ToolRegistry(List.of(new ManageProjectTool(),new NowTool()),json);
        var body=json.createObjectNode();
        var embedding=mock(EmbeddingClient.class);
        when(embedding.configured()).thenReturn(true);
        when(embedding.embedBatch(anyList())).thenThrow(new IllegalStateException());
        registry.setRanker(new EmbeddingRanker(embedding));
        registry.loadTools(body.putArray("tools"),ToolSurface.CHAT,t -> true,null,"续接");
        assertTrue(ToolRegistry.exposed(body,"manage_project"));
        assertFalse(ToolRegistry.exposed(body,"now"));
    }
}
