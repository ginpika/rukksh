package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import cc.ginpika.rukksh.agent.chat.store.*;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.*;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.project.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/** Real SQLite/schema tests for continuation authorization and newest material. */
class ProjectWorkflowTest {
    static class Fixture implements AutoCloseable {
        final SingleConnectionDataSource ds=new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
        final JdbcTemplate jdbc=new JdbcTemplate(ds);
        final ObjectMapper om=new ObjectMapper();
        final HubSessionStore sessions=new HubSessionStore(jdbc);
        final ChatMessageStore messages=new ChatMessageStore(jdbc);
        final ProjectStore projects=new ProjectStore(jdbc);
        final cc.ginpika.rukksh.config.MemoryProps props=new cc.ginpika.rukksh.config.MemoryProps();
        final ProjectProgressStore progress=new ProjectProgressStore(jdbc,props);
        final ProjectWorkflowService service=new ProjectWorkflowService(projects,sessions,progress,jdbc,om);
        Fixture() throws Exception {
            ScriptUtils.executeSqlScript(ds.getConnection(),new ClassPathResource("schema.sql"));
            ScriptUtils.executeSqlScript(ds.getConnection(),new ClassPathResource("todo/schema.sql"));
            service.setTransactions(new DataSourceTransactionManager(ds));
        }
        void session(String id,String agent,String project) {
            sessions.insert(id,id,project);
            sessions.updateConfig(id,null,null,agent,true,false,30,false);
        }
        long pair(String id,String question,String answer) {
            long trigger=messages.insert(id,"user",question,null,null,null,null,null);
            long reply=messages.insert(id,"assistant",answer,null,null,null,null,null);
            jdbc.update("INSERT INTO chat_turn(session_id,trigger_source,trigger_message_id,reply_message_id,created_at,updated_at) "
                    +"VALUES(?,'USER_INPUT',?,?,1,1)",id,trigger,reply);
            return reply;
        }
        MemoryExec exec(String id) {
            var s=sessions.findById(id).orElseThrow();
            return MemoryExec.chat(s.agentId(),s.projectId(),id,null,projects.isNarrative(s.projectId()));
        }
        public void close() { ds.destroy(); MemoryLiveContext.clear(); }
    }

    @Test void projectProgressAndContextUseThePersonalTodoSchema() throws Exception {
        try (var f = new Fixture()) {
            var project = f.service.createProject("待办项目", "software", false, null);
            f.session("s", "agent", project.id());
            f.jdbc.update("""
                    INSERT INTO personal_todo(id,owner_id,title,note,project_id,state,created_at,updated_at)
                    VALUES('open','alice','当前任务','待验证',?,'doing',1,4),
                          ('done','alice','完成任务','',?,'done',1,3),
                          ('dropped','alice','已丢弃任务','',?,'dropped',1,2),
                          ('other','bob','其他项目任务','','elsewhere','ready',1,1)
                    """, project.id(), project.id(), project.id());
            var knowledge = new ProjectKnowledgeStore(f.jdbc);

            var progress = knowledge.progress(project.id(), 0, 10);
            assertEquals(1, progress.completedSessions());
            assertEquals(1, progress.openTodos());
            var work = progress.work().items().getFirst();
            assertEquals("doing", work.status());
            assertEquals("alice", work.owner());
            assertEquals("待验证", work.result());
            assertTrue(knowledge.progress(project.id(), 1, 10).work().items().isEmpty());
            String context = knowledge.context("s");
            assertTrue(context.contains("当前任务"));
            assertFalse(context.contains("已丢弃任务"));
            assertFalse(context.contains("其他项目任务"));
        }
    }

    @Test void groupChatHistoryCanJoinAProjectWithoutMovingOrRewritingItsMessages() throws Exception {
        try (var f = new Fixture()) {
            String id = "group-session-1";
            long now = System.currentTimeMillis();
            f.jdbc.update("INSERT INTO hub_session(id, title, mode, member_ids, created_at, updated_at) "
                    + "VALUES(?, ?, 'group', ?, ?, ?)", id, "群聊讨论", "[\"a\",\"b\"]", now, now);
            f.pair(id, "历史目标", "已留存的发言");
            var project = f.service.createProject("协作项目", "software", false, null);
            f.service.organizeExisting(id, project.id());
            assertEquals(project.id(), f.sessions.findById(id).orElseThrow().projectId());
            assertEquals("group", f.sessions.findById(id).orElseThrow().mode());
            assertEquals("已留存的发言", f.jdbc.queryForObject(
                    "SELECT content FROM chat_message WHERE session_id=? AND role='assistant'", String.class, id));
            assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM hub_session", Integer.class));
        }
    }

    @Test void newContinuationPreservesAgentAndReadsLatestBeforeExtraction() throws Exception {
        try(var f=new Fixture()) {
            f.session("source","agent",null);
            long latest=f.pair("source","最新章节进度","第一幕已完成，下一步准备第二幕。");
            var next=f.service.continueInNewSession("source");
            assertEquals("agent",next.agentId());
            var material=f.progress.visible(f.exec(next.id()));
            assertEquals(1,material.size());
            assertTrue(material.get(0).messageIds().contains(latest));
            assertTrue(material.get(0).body().contains("下一步准备第二幕"));
            assertEquals(0,f.jdbc.queryForObject("SELECT COUNT(*) FROM graph_claim",Integer.class));
            f.pair("source","新进展","第二幕也已经完成");
            assertTrue(f.progress.visible(f.exec(next.id())).get(0).body().contains("第二幕也已经完成"));
        }
    }

    @Test void sameProjectAndAgentCanContinueButOtherAgentsAndProjectsCannot() throws Exception {
        try(var f=new Fixture()) {
            var p=f.service.createProject("作品","story",null,null);
            var q=f.service.createProject("研究","research",null,null);
            f.session("source","a",p.id()); f.pair("source","进度","最后一段的新进展");
            f.session("same","a",p.id()); f.session("otherAgent","b",p.id()); f.session("otherProject","a",q.id());
            assertFalse(f.progress.allowed(f.exec("same"),"source"));
            f.jdbc.update("INSERT INTO session_continuation VALUES('same','source','a',0,'granted')");
            assertTrue(f.progress.visible(f.exec("same")).isEmpty());
            assertThrows(Exception.class,()->f.service.confirmSource("same","source","a",null));
            f.service.confirmSource("same","source","a",p.id());
            assertTrue(f.progress.allowed(f.exec("same"),"source"));
            assertFalse(f.progress.allowed(f.exec("otherAgent"),"source"));
            assertFalse(f.progress.allowed(f.exec("otherProject"),"source"));
            assertTrue(f.progress.visible(f.exec("same")).get(0).body().contains("虚构设定"));
            assertThrows(Exception.class,()->f.service.link("otherProject","source","a"));
        }
    }

    @Test void organizingOldSessionDoesNotRewriteHistoricalMemoryOrCreateSharedAuthority() throws Exception {
        try(var f=new Fixture()) {
            f.session("old","a",null); f.pair("old","写作进度","最后一段");
            var items=new MemoryItemStore(f.jdbc,new MemoryRevisionStore(f.jdbc));
            long memory=items.insert(new MemoryItemStore.Ownership(null,"TASK","TASK_EPISODIC","L3",null,"old",9L,"a"),
                    new MemoryItemStore.Governance("a","inferred","inferred","normal",MemoryIdentity.REAL),
                    "decision","进度","保留旧归属",0.9,"auto",null,null);
            var p=f.service.organize("old","作品","novel",null);
            assertTrue(p.narrative());
            assertEquals(p.id(),f.sessions.findById("old").orElseThrow().projectId());
            var original=items.findById(memory).orElseThrow();
            assertEquals("L3",original.layer()); assertNull(original.projectId()); assertEquals("old",original.sessionId());
            var target=f.service.continueInNewSession("old");
            assertTrue(items.visible(f.exec(target.id()),null,50).isEmpty());
            assertTrue(f.progress.visible(f.exec(target.id())).get(0).body().contains("最后一段"));
        }
    }

    @Test void revocationMemoryOffAndRebindingTakeEffectOnEveryRead() throws Exception {
        try(var f=new Fixture()) {
            var p=f.service.createProject("项目","other",null,null);
            f.session("source","a",p.id()); f.pair("source","状态","进度");
            var target=f.service.continueInNewSession("source"); var exec=f.exec(target.id());
            f.progress.revoke(target.id(),"source","a");
            assertFalse(f.progress.allowed(exec,"source"));
            f.service.link(target.id(),"source","a"); assertTrue(f.progress.allowed(exec,"source"));
            f.sessions.setMemoryOff("source",true); assertFalse(f.progress.allowed(exec,"source"));
            assertThrows(Exception.class,()->f.service.continueInNewSession("source"));
            f.sessions.setMemoryOff("source",false);
            assertFalse(f.progress.allowed(exec,"source"));
            f.service.confirmSource(target.id(),"source","a",p.id());
            f.service.bind(target.id(),null); assertFalse(f.progress.allowed(exec,"source"));
        }
    }

    @Test void stoppingAllContinuationCanRestoreOnlySelectedSource() throws Exception {
        try(var f=new Fixture()) {
            var p=f.service.createProject("项目","other",null,null);
            for(String id:List.of("s1","s2","target")) { f.session(id,"a",p.id()); f.pair(id,"问题","进度"); }
            f.service.revokeAll("target");
            assertTrue(f.progress.visible(f.exec("target")).isEmpty());
            f.service.link("target","s1","a");
            assertTrue(f.progress.allowed(f.exec("target"),"s1"));
            assertFalse(f.progress.allowed(f.exec("target"),"s2"));
        }
    }

    @Test void freeTextCannotChangeScopeOrDiscoverPrivateSources() throws Exception {
        try(var f=new Fixture()) {
            f.session("chat","a",null);
            f.session("unlinked","a",null);
            f.pair("unlinked","秘密","其他会话内容");
            for (String text:java.util.List.of("继续","继续吧","别接着说了","创建项目","不要取消续接","ok")) {
                f.pair("chat",text,"建议");
                for (String action:java.util.List.of("suggest","create","bind","continue","revoke","list")) {
                    var args=f.om.createObjectNode().put("action",action).put("name","作品").put("source_session_id","unlinked");
                    String result=MemoryScopeCtx.run(f.exec("chat"),()->f.service.runTool("chat",args));
                    assertFalse(result.contains("unlinked"));
                    assertFalse(result.contains("其他会话内容"));
                }
                assertTrue(f.projects.list().isEmpty());
                assertTrue(f.progress.visible(f.exec("chat")).isEmpty());
            }
        }
    }

    @Test void snapshotRecordsTailAndLiveRevocationRemovesItBeforeNextModelRequest() throws Exception {
        try(var f=new Fixture()) {
            f.session("source","a",null);
            f.pair("source","进度","开头信息"+"很长的正文".repeat(1400)+"最后关键进度");
            var target=f.service.continueInNewSession("source"); var exec=f.exec(target.id());
            var snapshots=new MemorySnapshotStore(f.jdbc);
            var recall=mock(MemoryItemRecall.class);
            when(recall.recall(any(),anyString(),isNull(),anyInt())).thenReturn(List.of());
            var working=mock(WorkingSetService.class);
            when(working.open(any(),anyInt())).thenReturn(List.of());
            var builder=new MemorySnapshotBuilder(recall,snapshots,working,new MemoryProps()); builder.setProgress(f.progress);
            var snap=builder.build(exec,"继续","turn");
            assertFalse(snap.progress().isEmpty());
            assertTrue(snap.progress().get(0).body().contains("最后关键进度"));
            var stored=snapshots.find("turn").orElseThrow();
            assertTrue(stored.contentJson().contains("最后关键进度"));
            var restored=f.om.readValue(stored.contentJson(),MemorySnapshot.class);
            assertEquals(snap.progress(),restored.progress());
            var message=f.om.createObjectNode(); message.put("role","system"); message.put("content",MemoryLiveContext.START+"\n"+MemoryLiveContext.END);
            message.set("_rukksh_memory",f.om.valueToTree(snap));
            var messages=f.om.createArrayNode().add(message); MemoryLiveContext.begin(messages);
            var live=new MemoryLiveContext(new MemoryItemStore(f.jdbc,new MemoryRevisionStore(f.jdbc)),new MemoryWorkStore(f.jdbc));
            live.setProgress(f.progress);
            MemoryScopeCtx.runVoid(exec,()->live.refresh(messages));
            assertTrue(messages.toString().contains("最后关键进度"));
            f.service.revokeAll(target.id()); MemoryScopeCtx.runVoid(exec,()->live.refresh(messages));
            assertFalse(messages.toString().contains("最后关键进度"));
        }
    }

    @Test void rebindEitherEndRemovesGrantEvenAfterReturning() throws Exception {
        try(var f=new Fixture()) {
            f.session("source","a",null); f.session("target","a",null);
            var p=f.service.createProject("test","other",null,null);
            f.service.confirmSource("target","source","a",null);
            f.service.bind("source",p.id());
            f.service.bind("source",null);
            assertFalse(f.progress.allowed(f.exec("target"),"source"));
        }
    }

    @Test void toolCannotReadUnlinkedSourceOrAnotherSessionsMessageAndCanPageLongMessage() throws Exception {
        try(var f=new Fixture()) {
            f.session("source","a",null); long message=f.pair("source","进度","前文".repeat(6000)+"结尾线索");
            f.session("target","a",null); f.session("secret","a",null); long secret=f.pair("secret","秘密","不应读取");
            var read=f.om.readTree("{\"action\":\"read\",\"source_session_id\":\"source\",\"message_id\":"+message+",\"offset\":12000}");
            assertTrue(MemoryScopeCtx.run(f.exec("target"),()->f.service.runTool("target",read)).contains("尚未授权"));
            f.service.link("target","source","a");
            assertTrue(MemoryScopeCtx.run(f.exec("target"),()->f.service.runTool("target",read)).contains("结尾线索"));
            var illegal=read.deepCopy(); ((com.fasterxml.jackson.databind.node.ObjectNode)illegal).put("message_id",secret);
            assertTrue(MemoryScopeCtx.run(f.exec("target"),()->f.service.runTool("target",illegal)).contains("不存在这条消息"));
            f.sessions.setMemoryOff("target",true);
            assertTrue(MemoryScopeCtx.run(f.exec("target"),()->f.service.runTool("target",read)).contains("尚未授权"));
        }
    }

    @Test void progressAndToolPagesExcludeRetractedAndCopiedMessages() throws Exception {
        try(var f=new Fixture()) {
            for (var id : java.util.List.of("source","target","original")) f.session(id,"a",null);
            long copied=f.pair("original","外部输入","外部回复");
            f.messages.copyUpTo("original","source",copied);
            assertEquals(2,f.jdbc.queryForObject("SELECT COUNT(*) FROM chat_message_origin",Integer.class));
            long legacy=f.messages.insert("source","assistant","无来源副本",null,null,null,null,null);
            long hidden=f.pair("source","本地输入","已撤回");
            long scene=f.pair("source","任务段问题","任务段内容");
            f.jdbc.update("UPDATE chat_turn SET scene_id=99 WHERE reply_message_id=?",scene);
            f.jdbc.update("INSERT INTO memory_retracted_source(ref,retracted_at) VALUES(?,1)","chat_message:"+hidden);
            f.pair("source","继续","可见材料");
            f.progress.revoke("target","*","a");
            f.service.confirmSource("target","source","a",null);
            var read=f.om.createObjectNode().put("action","read").put("source_session_id","source");
            var page=MemoryScopeCtx.run(f.exec("target"),()->f.service.runTool("target",read));
            for (var text:java.util.List.of(page,f.progress.visible(f.exec("target")).getFirst().body())) {
                assertTrue(text.contains("可见材料"));
                assertFalse(text.contains("外部回复"));
                assertFalse(text.contains("已撤回"));
                assertFalse(text.contains("任务段"));
                assertFalse(text.contains("无来源副本"));
            }
            for (long id : new long[]{hidden,scene,legacy}) {
                read.put("message_id",id);
                assertTrue(MemoryScopeCtx.run(f.exec("target"),()->f.service.runTool("target",read)).contains("不存在这条消息"));
            }
        }
    }

    @Test void memorySwitchBlocksExistingContinuationAndDirectReads() throws Exception {
        try(var f=new Fixture()) {
            f.session("source","a",null);
            f.pair("source","进度","不应展示");
            var target=f.service.continueInNewSession("source");
            var exec=f.exec(target.id());
            assertTrue(f.progress.allowed(exec,"source"));
            f.props.setEnabled(false);
            assertFalse(f.progress.allowed(exec,"source"));
            assertTrue(f.progress.visible(exec).isEmpty());
            var read=f.om.createObjectNode().put("action","read").put("source_session_id","source");
            assertTrue(MemoryScopeCtx.run(exec,()->f.service.runTool(target.id(),read)).contains("记忆已关闭"));
        }
    }

    @Test void archivedProjectAndDeletedSourceInvalidateExistingGrants() throws Exception {
        try(var f=new Fixture()) {
            var p=f.service.createProject("项目","other",null,null);
            f.session("source","a",p.id()); f.pair("source","问题","最新进度");
            var target=f.service.continueInNewSession("source");
            f.projects.update(p.id(),null,null,null,"archived",null);
            assertFalse(f.progress.allowed(f.exec(target.id()),"source"));
            f.projects.update(p.id(),null,null,null,"active",null);
            f.jdbc.update("DELETE FROM chat_turn WHERE session_id='source'");
            f.messages.deleteBySession("source");
            f.sessions.delete("source");
            assertTrue(f.progress.visible(f.exec(target.id())).isEmpty());
        }
    }

    @Test void toolCannotCreateProjectEvenWhenAsked() throws Exception {
        try(var f=new Fixture()) {
            f.session("chat","a",null); f.pair("chat","创建一个项目","好的");
            f.jdbc.execute("CREATE TRIGGER reject_binding BEFORE UPDATE OF project_id ON hub_session BEGIN SELECT RAISE(ABORT,'binding failed'); END");
            var request=f.om.readTree("{\"action\":\"create\",\"name\":\"项目\"}");
            String result=MemoryScopeCtx.run(f.exec("chat"),()->f.service.runTool("chat",request));
            assertEquals("denied",f.om.readTree(result).path("status").asText());
            assertTrue(f.projects.list().isEmpty());
            assertNull(f.sessions.findById("chat").orElseThrow().projectId());
        }
    }
}
