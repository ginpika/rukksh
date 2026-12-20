package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.RukkshApplication;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.web.controller.ConversationHistoryController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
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

@SpringBootTest(classes=RukkshApplication.class,webEnvironment=SpringBootTest.WebEnvironment.NONE,
        properties="rukksh.heartbeat.initial-delay-ms=3600000")
class ConversationHistoryIntegrationTest {
    @TempDir static Path root;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url",()->"jdbc:sqlite:"+root.resolve("history.db"));
        p.add("rukksh.coding.data-dir",()->root.resolve("ide").toString());
    }

    @Autowired ChatTurnRunner runner;
    @Autowired HubSessionStore sessions;
    @Autowired ChatMessageStore messages;
    @Autowired TurnStore turns;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper om;
    @Autowired ConversationHistoryController api;
    @MockitoBean OpenAiChatClient client;
    @MockitoSpyBean SettingsService settings;

    @Test void modelChoosesToolsAndReceivesEvidenceOnlyInScope() {
        sessions.insert("old","决策记录");
        sessions.insert("current","当前工作");
        String evidence="指示灯编号Y-308";
        long question=messages.insert("old","user","选型时核实过"+evidence,null,null,null,null,null);
        long reply=messages.insert("old","assistant","当时的助手建议",null,null,null,null,null);
        turns.complete(turns.begin("old",TurnTrigger.Source.USER_INPUT,question,null),reply);
        var model=new ModelTarget("http://fixture","key","model");
        doReturn(new SettingsService.ResolvedModel("fixture",model,64000,null)).when(settings).resolveChat(nullable(String.class));
        var calls=new AtomicInteger();
        when(client.chatRaw(any(),any(),any(),any(),any(),any())).thenAnswer(inv-> {
            ObjectNode body=inv.getArgument(1);
            OpenAiChatClient.SubmissionListener listener=inv.getArgument(5);
            listener.submitted(body,1000);
            int round=calls.getAndIncrement();
            String sent=body.path("messages").toString();
            assertEquals(round<6,ToolRegistry.exposed(body,ConversationTools.SEARCH));
            assertEquals(round>=1 && round<=4,sent.contains(evidence),"round "+round);
            if (round==0) return call("search",ConversationTools.SEARCH,om.createObjectNode().put("query","选型"));
            var args=om.createObjectNode().put("source_session_id","old").put("message_id",question);
            if (round==1) return call("read",ConversationTools.READ,args.put("around",1));
            if (round==2) {
                assertTrue(sent.contains("当时的助手建议"));
                return call("pin",ConversationTools.REFERENCE,args);
            }
            if (round==4) assertTrue(sent.contains("历史原文引用"));
            return new OpenAiChatClient.RawResult(om.createObjectNode().put("content","已核对"),"fixture","stop");
        });
        try (var ignored=UserScope.bind("local-dev")) {
            assertEquals("已核对",runner.chat("current","请核对方案",null,null,null,"local-dev").message());
            assertTrue(api.state("current").visits().stream().anyMatch(h->h.messageId()==question && h.pinned()));
            runner.chat("current","继续",null,null,null,"local-dev");
            api.remove("current",question);
            runner.chat("current","再来一次",null,null,null,"local-dev");
            api.enable("current",false,true);
            runner.chat("current","帮我找以前聊过的原文",null,null,null,"local-dev");
            api.enable("current",true,true);
        }
        assertEquals(7,calls.get());
        assertFalse(jdbc.queryForList("SELECT result FROM tool_execution").toString().contains(evidence));
        assertFalse(jdbc.queryForList("SELECT tool_rounds,trace,context FROM chat_message WHERE session_id='current'").toString().contains(evidence));
    }

    @Test void revokingAccessMidTurnPreventsResubmittingTheReadResult() {
        sessions.insert("source","来源");
        sessions.insert("target","目标");
        long question=messages.insert("source","user","唯一标记K29",null,null,null,null,null);
        long reply=messages.insert("source","assistant","收到",null,null,null,null,null);
        turns.complete(turns.begin("source",TurnTrigger.Source.USER_INPUT,question,null),reply);
        var model=new ModelTarget("http://fixture","key","model");
        doReturn(new SettingsService.ResolvedModel("fixture",model,64000,null)).when(settings).resolveChat(nullable(String.class));
        var calls=new AtomicInteger();
        when(client.chatRaw(any(),any(),any(),any(),any(),any())).thenAnswer(inv-> {
            ObjectNode body=inv.getArgument(1);
            OpenAiChatClient.SubmissionListener listener=inv.getArgument(5);
            listener.submitted(body,1000);
            int round=calls.getAndIncrement();
            if (round==0) return call("first",ConversationTools.SEARCH,om.createObjectNode().put("query","唯一标记"));
            assertEquals(1,round);
            assertTrue(body.path("messages").toString().contains("唯一标记K29"));
            api.enable("source",false,false);
            return call("second",ConversationTools.SEARCH,om.createObjectNode().put("query","其他"));
        });
        try (var ignored=UserScope.bind("local-dev")) {
            var failure=assertThrows(cc.ginpika.rukksh.shared.error.DomainException.class,
                    ()->runner.chat("target","核对",null,null,null,"local-dev"));
            assertEquals(409,failure.statusCode());
            assertEquals(2,calls.get());
        }
    }

    private OpenAiChatClient.RawResult call(String id,String name,ObjectNode args) {
        var msg=om.createObjectNode();
        msg.putArray("tool_calls").addObject().put("id",id).put("type","function")
                .putObject("function").put("name",name).put("arguments",args.toString());
        return new OpenAiChatClient.RawResult(msg,"fixture","tool_calls");
    }
}
