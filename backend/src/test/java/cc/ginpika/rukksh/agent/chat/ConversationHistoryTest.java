package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.*;
import cc.ginpika.rukksh.project.ConversationHistory;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.web.controller.ConversationHistoryController;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.junit.jupiter.api.*;

class ConversationHistoryTest {
    private ProjectWorkflowTest.Fixture f;
    private ConversationHistory history;
    private ConversationHistoryController ui;
    private ConversationToolExecutor tools;
    private MemoryExec exec;

    @BeforeEach void init() throws Exception {
        f=new ProjectWorkflowTest.Fixture();
        f.session("here","a",null);
        f.session("old","a",null);
        history=new ConversationHistory(f.jdbc,f.props);
        ui=new ConversationHistoryController(history);
        f.progress.setHistory(history);
        tools=new ConversationToolExecutor(history,f.om);
        exec=f.exec("here");
    }
    @AfterEach void close() { f.close(); }

    private JsonNode call(String name,String args) throws Exception {
        var json=f.om.readTree(args);
        return f.om.readTree(MemoryScopeCtx.run(exec,()->tools.run("here",name,json)));
    }

    @Test void findsOriginalInsideLongUnicodeTextAndReadsBothSides() throws Exception {
        f.pair("old","更早","之前");
        long reply=f.pair("old","🌟".repeat(7100)+"预算调整 100%_ ok","后来修改");
        var result=call(ConversationTools.SEARCH,"{\"query\":\"100%_ OK\",\"role\":\"user\"}");
        var hit=result.path("messages").get(0);
        assertEquals(reply-1,hit.get("messageId").asLong());
        var start=call(ConversationTools.READ,"{\"source_session_id\":\"old\",\"message_id\":"+(reply-1)+"}");
        assertEquals(6000,start.at("/messages/0/nextOffset").asInt());
        assertEquals(6000,start.at("/messages/0/content").asText().codePointCount(0,12000));
        assertTrue(hit.get("content").asText().contains("预算调整"));
        var read=call(ConversationTools.READ,"{\"source_session_id\":\"old\",\"message_id\":"+(reply-1)+",\"offset\":7100,\"around\":1}");
        assertEquals("之前",read.at("/messages/0/content").asText());
        assertEquals("预算调整 100%_ ok",read.at("/messages/1/content").asText());
        assertEquals("后来修改",read.at("/messages/2/content").asText());
        assertEquals(3,ui.state("here").visits().size());
        assertTrue(history.pins(exec).isEmpty());
        assertTrue(f.progress.visible(exec).isEmpty());
    }

    @Test void filtersBeforePaginationAndDoesNotExposePrivateSources() {
        f.session("other","b",null);
        var p=f.service.createProject("项目","other",null,null);
        f.session("project","a",p.id());
        for (var s:List.of("here","other","project")) f.pair(s,"秘密","秘密");
        for (int i=0;i<12;i++) f.pair("old","话题"+i,"答");
        assertTrue(ui.search("here","秘密",null).messages().isEmpty());
        assertEquals(1,ui.search("here","old",null).messages().size());
        var first=ui.search("here","话题",null);
        assertEquals(10,first.messages().size());
        assertEquals(2,ui.search("here","话题",first.nextBeforeId()).messages().size());
        assertTrue(history.search(exec,"话题",null,"user",0,10,Long.MAX_VALUE).messages().isEmpty());
        assertEquals(4,history.read(exec,"old",0,0,Long.MAX_VALUE,0).messages().size());
        assertThrows(DomainException.class,()->history.read(exec,"other",2,0,10,0));
        assertTrue(history.search(MemoryExec.chat("b",null,"here",null,false),"秘密",null,null,0,Long.MAX_VALUE,100).messages().isEmpty());
    }

    @Test void grantIsSpecificBoundedAndRevocable() {
        var p=f.service.createProject("作品","other",true,null);
        f.session("other","b",p.id());
        long id=f.pair("other","开场","创作");
        var grant=new ConversationHistory.Grant("other","b",p.id(),"a",null);
        assertThrows(DomainException.class,()->ui.read("here",id,"other",0));
        assertThrows(DomainException.class,()->ui.grant("here",new ConversationHistory.Grant("other","a",p.id(),"a",null)));
        assertEquals(1,ui.grant("here",grant).grants().size());
        assertTrue(ui.read("here",id,"other",0).messages().getLast().narrative());
        ui.pin("here",id,"other",0);
        assertTrue(f.progress.references(exec).getFirst().body().contains("虚构"));
        long later=f.pair("other","新内容","新回答");
        assertThrows(DomainException.class,()->ui.read("here",later,"other",0));
        assertTrue(ui.revoke("here","other").visits().isEmpty());
        assertThrows(DomainException.class,()->ui.pin("here",id,"other",0));
        ui.grant("here",grant);
        f.sessions.setProject("other",null);
        f.sessions.setProject("other",p.id());
        assertTrue(ui.state("here").grants().isEmpty());
    }

    @Test void respectsSwitchesTemporaryRewindCopiesAndMissingTurns() {
        long id=f.pair("old","普通","可见");
        f.session("copy","a",null);
        f.messages.copyUpTo("old","copy",id);
        f.messages.insert("old","assistant","无轮次",null,null,null,null,null);
        long scene=f.pair("old","场景","场景");
        f.jdbc.update("UPDATE chat_turn SET scene_id=1 WHERE reply_message_id=?",scene);
        assertEquals(2,history.read(exec,"old",0,0,100,0).messages().size());
        assertEquals(1,ui.search("here","可见",null).messages().size());
        ui.pin("here",id,"old",0);
        ui.enable("here",false,true);
        assertTrue(history.pins(exec).isEmpty());
        ui.enable("here",true,true);
        ui.enable("old",false,false);
        assertThrows(DomainException.class,()->ui.read("here",id,"old",0));
        ui.enable("old",true,false);
        assertTrue(history.pins(exec).isEmpty());
        ui.pin("here",id,"old",0);
        f.jdbc.update("INSERT INTO memory_retracted_source(ref,retracted_at) VALUES(?,1)","chat_message:"+id);
        assertTrue(history.pins(exec).isEmpty());
        f.sessions.setMemoryOff("old",true);
        assertTrue(ui.search("here","普通",null).messages().isEmpty());
        f.sessions.setMemoryOff("old",false);
        f.props.setEnabled(false);
        assertFalse(ui.state("here").available());
    }

    @Test void identicalTitlesPageOnceAndVisitsNeverJoinAnotherTarget() throws Exception {
        for (int i=0;i<12;i++) {
            String source="identical-"+i;
            f.session(source,"a",null);
            f.pair(source,"前文","后文");
            f.pair(source,"继续","结果");
        }
        f.jdbc.update("UPDATE hub_session SET title='同名' WHERE id LIKE 'identical-%'");
        var first=ui.search("here","同名",null);
        var last=ui.search("here","同名",first.nextBeforeId());
        assertEquals(10,first.messages().size());
        assertEquals(2,last.messages().size());
        assertNull(last.nextBeforeId());
        assertEquals(12,java.util.stream.Stream.concat(first.messages().stream(),last.messages().stream())
                .map(ConversationHistory.Hit::sourceId).distinct().count());
        call(ConversationTools.SEARCH,"{\"query\":\"同名\"}");
        assertEquals(10,ui.state("here").visits().size());
        assertTrue(ui.state("old").visits().isEmpty());
    }

    @Test void temporaryIntervalNeverBecomesSearchableAfterReturningToNormal() {
        f.pair("old","公开问题","公开答案");
        f.sessions.setMemoryOff("old",true);
        f.pair("old","临时问题","临时答案");
        f.sessions.setMemoryOff("old",false);
        f.pair("old","新问题","新答案");
        assertEquals(2,ui.search("here","公开",null).messages().size());
        assertEquals(2,ui.search("here","新",null).messages().size());
        assertTrue(ui.search("here","临时",null).messages().isEmpty());
    }

    @Test void rechecksAllToolResultsBeforeResubmissionAndHidesBrokenPairs() {
        long id=f.pair("old","问题","待撤回回答");
        var ids=List.of(id-1,id);
        assertTrue(history.stillVisible(exec,ids));
        ui.enable("here",false,true);
        assertFalse(history.stillVisible(exec,ids));
        ui.enable("here",true,true);
        f.jdbc.update("INSERT INTO memory_retracted_source(ref,retracted_at) VALUES(?,1)","chat_message:"+(id-1));
        assertFalse(history.stillVisible(exec,List.of(id)));
        assertTrue(ui.search("here","待撤回",null).messages().isEmpty());
        f.jdbc.update("DELETE FROM memory_retracted_source");
        f.jdbc.update("DELETE FROM chat_message WHERE id=?",id-1);
        assertFalse(history.stillVisible(exec,List.of(id)));
    }

    @Test void pinnedSegmentsAreBoundedAndRemovalFreesSpace() {
        for(int i=0;i<6;i++) ui.pin("here",f.pair("old","输入","🌻".repeat(500)+"片段"+i),"old",500);
        assertEquals(6,history.pins(exec).size());
        assertTrue(history.pins(exec).stream().allMatch(h->h.content().startsWith("片段")));
        long id=f.pair("old","输入","新消息");
        assertThrows(DomainException.class,()->ui.pin("here",id,"old",0));
        ui.remove("here",history.pins(exec).getFirst().messageId());
        ui.pin("here",id,"old",0);
        assertEquals(6,history.pins(exec).size());
    }

    @Test void rejectsInvalidScopesAndInvalidSelectors() {
        assertThrows(DomainException.class,()->history.search(MemoryExec.system("a"),"",null,null,0,100,100));
        assertThrows(DomainException.class,()->call(ConversationTools.READ,"{\"source_session_id\":\"old\",\"message_id\":-1}"));
        assertThrows(DomainException.class,()->call(ConversationTools.SEARCH,"{\"role\":\"system\"}"));
        assertThrows(DomainException.class,()->MemoryScopeCtx.run(exec,()->tools.run("old",ConversationTools.SEARCH,f.om.createObjectNode())));
        f.jdbc.update("UPDATE hub_session SET active_scene_id=3 WHERE id='here'");
        assertThrows(DomainException.class,()->call(ConversationTools.SEARCH,"{}"));
    }

    @Test void referencesSurviveContextRebuildAndAreRevalidatedAndRedacted() throws Exception {
        long id=f.pair("old","早期条件","需要保留的证据");
        for(int i=0;i<20;i++) f.pair("old","后续","继续");
        String args="{\"source_session_id\":\"old\",\"message_id\":"+id+"}";
        call(ConversationTools.REFERENCE,args);
        call(ConversationTools.REFERENCE,args);
        var snapshots=new MemorySnapshotStore(f.jdbc);
        var builder=new MemorySnapshotBuilder(mock(MemoryItemRecall.class),snapshots,mock(WorkingSetService.class),f.props);
        builder.setProgress(f.progress);
        var snap=builder.build(exec,"查看","turn");
        assertEquals(1,snap.progress().size());
        assertFalse(snapshots.find("turn").orElseThrow().contentJson().contains("需要保留的证据"));
        var reminder=MemoryLiveContext.chatReminder(MemoryLiveContext.EVIDENCE,snap,320);
        MemoryLiveContext.attach(reminder,snap);
        var messages=f.om.createArrayNode().add(reminder);
        MemoryLiveContext.begin(messages);
        var live=new MemoryLiveContext(mock(MemoryItemStore.class),mock(MemoryWorkStore.class));
        live.setProgress(f.progress);
        MemoryScopeCtx.runVoid(exec,()->live.refresh(messages));
        assertTrue(messages.toString().contains("需要保留的证据"));
        ui.remove("here",id);
        MemoryScopeCtx.runVoid(exec,()->live.refresh(messages));
        assertFalse(messages.toString().contains("需要保留的证据"));
        for (var name:List.of(ConversationTools.SEARCH,ConversationTools.READ,ConversationTools.REFERENCE)) {
            assertFalse(ChatContextSources.preservesToolResult(name));
            assertTrue(ChatToolPolicy.requiresMemory(name));
        }
    }
}
