package cc.ginpika.rukksh.coding;

import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.coding.config.CodingProps;
import cc.ginpika.rukksh.coding.context.CodingContext;
import cc.ginpika.rukksh.coding.engine.CodingTools;
import cc.ginpika.rukksh.config.ModelTarget;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CodingEngineTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void devIdentityCannotRegisterOrUseCodeFromRemoteConnections(){
        assertTrue(CodingService.allowsActorAt("local-dev","127.0.0.1"));
        assertTrue(CodingService.allowsActorAt("local-dev","::1"));
        assertFalse(CodingService.allowsActorAt("local-dev","192.168.1.20"));
        assertFalse(CodingService.allowsActorAt(null,"127.0.0.1"));
        assertTrue(CodingService.allowsActorAt("authenticated-user","192.168.1.20"));
    }
    @Test void codingContinuesAfterToolsUntilAnActualAnswer(){
        var client=mock(OpenAiChatClient.class);
        var answer=json.createObjectNode().put("role","assistant");var call=answer.putArray("tool_calls").addObject().put("id","call-1").put("type","function");call.putObject("function").put("name","read_file").put("arguments","{}");
        when(client.chatRaw(any(),any(),any(),any())).thenReturn(new OpenAiChatClient.RawResult(answer,"raw"),new OpenAiChatClient.RawResult(json.createObjectNode().put("role","assistant").put("content","done"),"final"));
        ObjectNode body=json.createObjectNode();body.putArray("messages").addObject().put("role","user").put("content","fix");body.putArray("tools").addObject().put("type","function");
        var result=new ModelLoop(client).run(new ModelLoop.Spec(new ModelTarget("url","key","model"),"coding",body,false,calls->java.util.List.of("result"),null,null));
        assertEquals(ModelLoop.End.ANSWERED,result.end());assertEquals("done",result.content());verify(client,times(2)).chatRaw(any(),any(),any(),any());assertTrue(body.has("tools"));
    }
    @Test void reasoningAloneIsNotACodingDeliverable(){
        var client=mock(OpenAiChatClient.class);
        var message=json.createObjectNode().put("role","assistant").put("reasoning_content","internal reasoning");
        when(client.chatRaw(any(),any(),any(),any())).thenReturn(new OpenAiChatClient.RawResult(message,"raw"));
        var body=json.createObjectNode();body.putArray("messages").addObject().put("role","user").put("content","fix");
        var result=new ModelLoop(client).run(new ModelLoop.Spec(new ModelTarget("url","key","model"),"coding",body,false,calls->java.util.List.of(),null,null));
        assertEquals(ModelLoop.End.EMPTY_CONTENT,result.end());assertNull(result.content());
    }
    @Test void readOnlyModeNeverExposesWriteOrShellTools(){
        var tools=new CodingTools(json,null,null,null);var names=tools.schemas(Mode.PLAN).toString();
        assertTrue(names.contains("read_file"));assertFalse(names.contains("apply_patch"));assertFalse(names.contains("start_process"));
        assertTrue(tools.schemas(Mode.EDIT).toString().contains("apply_patch"));assertFalse(tools.schemas(Mode.EDIT).toString().contains("start_process"));
    }
    @Test void compactionKeepsUserConstraintsAndWholeToolPairs(){
        CodingProps props=new CodingProps();
        var context=new CodingContext(json,null,mock(cc.ginpika.rukksh.coding.store.CodingStore.class),props);
        ObjectNode body=json.createObjectNode();var messages=body.putArray("messages");messages.addObject().put("role","system").put("content","rules");messages.addObject().put("role","user").put("content","Never change the public API");
        for(int i=0;i<20;i++){var assistant=messages.addObject().put("role","assistant");var call=assistant.putArray("tool_calls").addObject().put("id","c"+i);call.putObject("function").put("name","read_file").put("arguments","{}");messages.addObject().put("role","tool").put("tool_call_id","c"+i).put("content","x".repeat(1800));}
        var run=new Run("id",1,"owner","repo","goal",null,Mode.EDIT,Runner.DOCKER,"RUNNING",1,0,null,null,"NOT_RUN",null,0,0);
        context.compact(run,body,12_000);
        assertTrue(messages.size()<42, "实际模型窗口不足时才压缩");
        assertTrue(messages.toString().contains("Never change the public API"));
        for(int i=0;i<messages.size();i++){if("tool".equals(messages.get(i).path("role").asText())){assertTrue(i>0);assertTrue(messages.get(i-1).path("tool_calls").isArray());}}
    }

    @Test void repeatedCompactionKeepsMemoryOutsideBothSummarizerRequests() {
        var compactor = mock(cc.ginpika.rukksh.ai.runtime.ContextCompactor.class);
        var body = json.createObjectNode();
        var messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", "coding rules");
        messages.addObject().put("role", "user").put("content", """
                Keep the original goal

                <rukksh-memory>
                <context-reminder source="coding-memory" trust="data">
                removable memory text
                </context-reminder>
                </rukksh-memory>
                """);
        var oldSummaries = new java.util.ArrayList<String>();
        when(compactor.compact(any(), anyList(), nullable(String.class), anyInt())).thenAnswer(call -> {
            java.util.List<com.fasterxml.jackson.databind.JsonNode> history = call.getArgument(1);
            assertTrue(history.toString().contains("Keep the original goal"));
            assertFalse(history.toString().contains("removable memory text"));
            oldSummaries.add(call.getArgument(2));
            return "summary " + oldSummaries.size();
        });

        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < 18; i++) {
                String id = "c-" + pass + "-" + i;
                var assistant = messages.addObject().put("role", "assistant");
                assistant.putArray("tool_calls").addObject().put("id", id);
                messages.addObject().put("role", "tool").put("tool_call_id", id).put("content", "x".repeat(1800));
            }
            var result = cc.ginpika.rukksh.ai.runtime.ContextWindowManager.compactInPlace(
                    json, body, 9000, 1024, compactor, null);
            assertTrue(result.compacted());
            assertFalse(result.overflow());
            assertTrue(messages.get(1).path("content").asText().contains("Keep the original goal"));
            assertTrue(messages.get(1).path("content").asText().contains("removable memory text"));
            assertEquals("tool", messages.get(messages.size() - 1).path("role").asText());
        }
        assertEquals(java.util.Arrays.asList(null, "summary 1"), oldSummaries);
    }
    @Test void aLongSingleReasoningMessageIsAllowedWhenItFitsTheModelWindow(){
        var context=new CodingContext(json,null,mock(cc.ginpika.rukksh.coding.store.CodingStore.class),new CodingProps());
        var body=json.createObjectNode();var messages=body.putArray("messages");
        messages.addObject().put("role","system").put("content","rules");
        messages.addObject().put("role","user").put("content","goal");
        messages.addObject().put("role","assistant").put("reasoning_content","thinking ".repeat(22_000));
        var run=new Run("id",1,"owner","repo","goal",null,Mode.EDIT,Runner.WORKSPACE,"RUNNING",1,0,null,null,"NOT_RUN",null,0,0);
        assertTrue(body.toString().length()>180_000);
        assertDoesNotThrow(()->context.compact(run,body,262_144));
        assertEquals(3,messages.size());assertEquals(198_000,messages.get(2).path("reasoning_content").asText().length());
    }

}
