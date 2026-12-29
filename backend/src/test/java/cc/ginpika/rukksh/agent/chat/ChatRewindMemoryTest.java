package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.shared.error.DomainException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.agent.chat.store.*;
import cc.ginpika.rukksh.agent.chat.turn.*;
import cc.ginpika.rukksh.agent.runtime.*;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.store.*;
import cc.ginpika.rukksh.config.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class ChatRewindMemoryTest {
    static final class Fixture implements AutoCloseable {
        final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        final JdbcTemplate jdbc = new JdbcTemplate(ds);
        final ChatMessageStore messages = new ChatMessageStore(jdbc);
        final HubSessionStore sessions = new HubSessionStore(jdbc);
        final TurnStore turns = new TurnStore(jdbc);
        final TaskStore tasks = new TaskStore(jdbc);
        final MemoryItemStore items = new MemoryItemStore(jdbc, new MemoryRevisionStore(jdbc));
        final MemoryCandidateStore candidates = new MemoryCandidateStore(jdbc);
        final MemoryEventStore events = new MemoryEventStore(jdbc);
        final MemoryWorkStore works = new MemoryWorkStore(jdbc);
        final ChatLiveStore live = new ChatLiveStore();
        final OpenAiChatClient client = mock(OpenAiChatClient.class);
        final MemoryRetractionStore retractions;
        final MemoryExtractor extractor;
        final MemoryIngest ingest;
        final ChatSessionService service;

        Fixture() throws Exception {
            ScriptUtils.executeSqlScript(ds.getConnection(), new ClassPathResource("schema.sql"));
            jdbc.execute("PRAGMA foreign_keys=ON");
            sessions.insert("s", "测试");
            sessions.insert("other", "其他会话");
            retractions = transactional(new MemoryRetractionStore(jdbc, items, candidates));
            var revocations = new MemoryRevocationStore(jdbc);
            var vectors = mock(MemoryItemEmbeddingWriter.class);
            var settings = mock(SettingsService.class);
            when(settings.chatModel()).thenReturn(new ModelTarget("http://localhost", "key", "model"));
            extractor = new MemoryExtractor(new MemoryProps(), settings, client, new ObjectMapper(), items,
                    vectors, new UserProfileService(candidates, revocations, items, vectors), revocations, retractions);
            ingest = new MemoryIngest(new MemoryProps(), extractor,new cc.ginpika.rukksh.ai.memory.store.MemoryIngestStore(jdbc,new cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore(jdbc)));
            service = transactional(new ChatSessionService(sessions, messages, live, mock(SessionTodoService.class),
                    new ObjectMapper(), turns, ingest, retractions, new TaskCheckpointService(tasks), tasks));
        }

        @SuppressWarnings("unchecked")
        <T> T transactional(T target) {
            var proxy = new ProxyFactory(target);
            proxy.setProxyTargetClass(true);
            var interceptor = new TransactionInterceptor();
            interceptor.setTransactionManager(new DataSourceTransactionManager(ds));
            interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
            proxy.addAdvice(interceptor);
            return (T) proxy.getProxy();
        }

        long pair(String session, String text) {
            long task = tasks.insert("session", null, text, session, "builtin", text);
            long user = messages.insert(session, "user", text, null, null, null, null, null);
            long turn = turns.begin(session, TurnTrigger.Source.USER_INPUT, user, task);
            long reply = messages.insert(session, "assistant", "答：" + text, null, null, null, null, null);
            turns.complete(turn, reply);
            events.append(scope(session, task), "chat_message:" + user, "chat", "user", null, text, "chat_message", user);
            events.append(scope(session, task), "chat_message:" + reply, "chat", "assistant", null, text, "chat_message", reply);
            tasks.setCheckpoint(task, "旧工作状态");
            return user;
        }

        long task(long message) {
            return jdbc.queryForObject("SELECT task_id FROM chat_turn WHERE trigger_message_id=?", Long.class, message);
        }
        MemoryExec scope(String session, Long task) {
            return MemoryExec.chat("builtin", null, session, task, null, MemoryIdentity.REAL);
        }
        long item(String session, String body, String refs) {
            return items.insert(new MemoryItemStore.Ownership(null, "AGENT", "AGENT", "L2", null, session, null, "builtin"),
                    new MemoryItemStore.Governance("builtin", "inferred", "inferred", "normal", MemoryIdentity.REAL),
                    "method", body, body, 0.9, "auto", null, refs);
        }
        String refs(long message) { return MemoryEvidence.ref("chat_message", message, "原话"); }
        public void close() { ds.destroy(); }
    }

    @Test void switchingAgentsKeepsTheOriginalPerReplyIdentity() throws Exception {
        try (var f = new Fixture()) {
            f.pair("s", "第一轮");
            f.sessions.updateConfig("s", null, null, "writer", null, null, null, null);
            long task = f.task(f.pair("s", "第二轮"));
            f.jdbc.update("UPDATE task SET agent_id='writer' WHERE id=?", task);
            var rows = f.service.messages("s");
            assertNull(rows.getFirst().agentId());
            assertEquals("builtin", rows.get(1).agentId());
            assertEquals("writer", rows.getLast().agentId());
        }
    }

    @Test void stoppedHistoryMarksThePartialReplyOrUnansweredQuestionOnly() throws Exception {
        try (var f = new Fixture()) {
            long task = f.tasks.insert("session", null, "等待", "s", "builtin", "等待");
            long user = f.messages.insert("s", "user", "等待", null, null, null, null, null);
            f.turns.begin("s", TurnTrigger.Source.USER_INPUT, user, task);
            f.tasks.setStatus(task, TaskStore.ST_CANCELLED);
            f.tasks.setStatus(f.task(f.pair("s", "部分回复")), TaskStore.ST_CANCELLED);
            f.tasks.setStatus(f.task(f.pair("s", "正常回复")), TaskStore.ST_DONE);
            f.tasks.setStatus(f.task(f.pair("other", "其他会话")), TaskStore.ST_CANCELLED);
            var rows = f.service.messages("s");
            assertEquals(List.of(true, false, true, false, false), rows.stream().map(m -> m.stopped()).toList());
            assertEquals("答：部分回复", rows.get(2).content());
        }
    }

    @Test void rewindRetractsDerivedMemoryAndKeepsEarlierAndOtherSessionMaterial() throws Exception {
        try (var f = new Fixture()) {
            long kept = f.pair("s", "保留内容");
            long removed = f.pair("s", "丢弃内容");
            long other = f.pair("other", "其他内容");
            long keptItem = f.item("s", "保留记忆", f.refs(kept));
            long removedItem = f.item("s", "丢弃记忆", f.refs(removed));
            long otherItem = f.item("other", "其他记忆", f.refs(other));
            long mixed = f.item("s", "混合摘要", MemoryEvidence.merge(f.refs(kept), f.refs(removed)));
            long event = f.events.byKey("chat_message:" + removed).id();
            long legacy = f.item("s", "旧格式记忆", "[" + event + "]");
            new MemoryEventEmbeddingStore(f.jdbc).save(event, "test", new float[]{1, 0});
            long keptWork = f.works.add("s", f.task(kept), "builtin", null, "progress", null, "保留工作", null, null, null);
            long lostWork = f.works.add("s", f.task(removed), "builtin", null, "progress", null, "丢弃工作", null, null, null);
            long distilled = f.item("s", "工作集蒸馏", MemoryEvidence.ref("memory_work", lostWork, "丢弃工作"));
            long candidate = f.candidates.upsertPending("candidate", null, "profile", null, "丢弃画像", "real", "explicit", f.refs(removed));
            new MemoryShareStore(f.jdbc).publish(removedItem, "AGENT", "builtin", null, "agent", "builtin", null);

            assertEquals(2, f.service.rewind("s", removed, null).removed());
            assertEquals(List.of(kept, kept + 1), f.messages.listBySession("s").stream().map(ChatMessageStore.MessageRow::id).toList());
            for (long id : List.of(removedItem, mixed, legacy, distilled)) {
                assertEquals("revoked", f.items.findById(id).orElseThrow().status());
            }
            assertEquals("active", f.items.findById(keptItem).orElseThrow().status());
            assertEquals("active", f.items.findById(otherItem).orElseThrow().status());
            assertEquals("open", f.works.findById(keptWork).orElseThrow().status());
            assertEquals("archived", f.works.findById(lostWork).orElseThrow().status());
            assertEquals("rejected", f.candidates.findById(candidate).orElseThrow().status());
            assertNull(f.tasks.checkpointOf(f.task(removed)));
            assertNotNull(f.tasks.checkpointOf(f.task(kept)));
            assertNull(f.events.byKey("chat_message:" + removed));
            assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM memory_event_embedding WHERE event_id=?", Integer.class, event));
            assertEquals(List.of(keptItem),
                    f.items.visible(f.scope("s", null), null, 100).stream().map(MemoryItemStore.ItemRow::id).toList());
            assertEquals(List.of(otherItem),
                    f.items.visible(f.scope("other", null), null, 100).stream().map(MemoryItemStore.ItemRow::id).toList());
            assertEquals(1, new ChatHistoryProvider(f.messages, f.turns, f.live, new ObjectMapper(), new ContextProps()).turns("s").size());
        }
    }

    @Test void extractionReturningAfterRewindCannotRestoreDiscardedMemoryAndResendCanLearn() throws Exception {
        try (var f = new Fixture()) {
            long removed = f.pair("s", "丢弃的习惯");
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            when(f.client.chat(any(), anyList(), anyString())).thenAnswer(call -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return new OpenAiChatClient.Completion("[{\"scope\":\"method\",\"body\":\"丢弃的习惯\",\"confidence\":0.9}]", null, null);
            });
            var pending = f.extractor.extractConversationAsync(f.scope("s", f.task(removed)), "丢弃的习惯", false, f.refs(removed));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try { f.service.rewind("s", null, 0); }
            finally { release.countDown(); }
            assertFalse(pending.get(5, TimeUnit.SECONDS));
            assertTrue(f.items.listAll().isEmpty());
            long resent = f.pair("s", "丢弃的习惯");
            assertTrue(f.extractor.extractConversationAsync(f.scope("s", f.task(resent)), "丢弃的习惯", false, f.refs(resent)).get(5, TimeUnit.SECONDS));
            assertEquals(1, f.items.visible(f.scope("s", null), null, 100).size());
            assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM memory_revocation", Integer.class));
        }
    }

    @Test void rewindRetractsDelegatedTaskSourcesAndFencesQueuedOrLateMemory() throws Exception {
        try (var f = new Fixture()) {
            long kept = f.pair("s", "保留轮次");
            long removed = f.pair("s", "撤回轮次");
            long keepChild = f.tasks.insert(TaskStore.KIND_SUBAGENT, f.task(kept), "保留", "s", "builtin", null);
            long child = f.tasks.insert(TaskStore.KIND_SUBAGENT, f.task(removed), "撤回", "s", "builtin", null);
            long grandchild = f.tasks.insert(TaskStore.KIND_SUBAGENT, child, "继续调查", "s", "builtin", null);
            f.tasks.addArtifact(child, child, TaskStore.ART_TEXT, "报告", "完整报告", null);
            String childRef = MemoryEvidence.ref("task", child, "完整报告");
            String grandchildRef = MemoryEvidence.ref("task", grandchild, "调查详情");
            long derived = f.item("s", "由子报告派生", childRef);
            var jobs = new MemoryIngestStore(f.jdbc, new cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore(f.jdbc));
            var childScope = MemoryExec.background(MemorySurface.SUBAGENT, "builtin", null, "s",
                    grandchild, "task:" + grandchild, MemoryIdentity.REAL);
            String group = jobs.enqueue(childScope, "调查详情", grandchildRef, false, 0);

            f.service.rewind("s", removed, null);

            assertEquals("完整报告", f.tasks.artifactsOf(child).getFirst().content());
            assertEquals("revoked", f.items.findById(derived).orElseThrow().status());
            assertFalse(f.retractions.current(childRef));
            assertFalse(f.retractions.current(grandchildRef));
            assertTrue(f.retractions.current(MemoryEvidence.ref("task", keepChild, null)));
            assertFalse(f.events.sourceAllowed(MemoryWriter.REF_TASK, grandchild));
            assertEquals("retracted", f.jdbc.queryForObject(
                    "SELECT state FROM graph_ingest_job WHERE group_key=?", String.class, group));
            assertTrue(jobs.claim(group, 2).isEmpty());
            assertEquals("", jobs.enqueue(childScope, "晚到结果", grandchildRef, false, 0));
            assertFalse(f.extractor.extractConversationAsync(childScope, "晚到结果", false, grandchildRef)
                    .get(5, TimeUnit.SECONDS));
            verifyNoInteractions(f.client);
        }
    }

    @Test void failedRewindRollsBackMessagesAndMemoryTogether() throws Exception {
        try (var f = new Fixture()) {
            long removed = f.pair("s", "保留至操作成功");
            long item = f.item("s", "原记忆", f.refs(removed));
            f.jdbc.execute("CREATE TRIGGER prevent_delete BEFORE DELETE ON chat_message BEGIN SELECT RAISE(ABORT, 'test failure'); END");
            assertThrows(RuntimeException.class, () -> f.service.rewind("s", removed, null));
            assertEquals(2, f.messages.listBySession("s").size());
            assertEquals("active", f.items.findById(item).orElseThrow().status());
            assertTrue(f.retractions.current(f.refs(removed)));
            assertNotNull(f.events.byKey("chat_message:" + removed));
        }
    }

    @Test void memoryRewrittenByDiscardedTurnCannotLeakThroughItsOlderSource() throws Exception {
        try (var f = new Fixture()) {
            long kept = f.pair("s", "旧输入");
            long item = f.item("s", "旧方法", f.refs(kept));
            long removed = f.pair("s", "改成错误的方法");
            String turn = f.jdbc.queryForObject("SELECT id FROM chat_turn WHERE trigger_message_id=?", String.class, removed);
            var scope = MemoryExec.chat("builtin", null, "s", f.task(removed), turn, MemoryIdentity.REAL);
            MemoryScopeCtx.runVoid(scope, () -> f.items.updateContentCas(item, "错误方法", "丢弃轮次改写的正文", 0, "auto"));
            f.service.rewind("s", removed, null);
            assertTrue(f.items.visible(f.scope("s", null), null, 100).isEmpty());
            assertEquals("revoked", f.items.findById(item).orElseThrow().status());
        }
    }

    @Test void invalidPositionsAndRunningTurnCannotRewind() throws Exception {
        try (var f = new Fixture()) {
            long input = f.pair("s", "原对话");
            long other = f.pair("other", "其他对话");
            assertThrows(DomainException.class, () -> f.service.rewind("s", input + 1, null));
            assertThrows(DomainException.class, () -> f.service.rewind("s", other, null));
            f.live.start("s", input, "原对话");
            assertEquals(409, assertThrows(DomainException.class, () -> f.service.rewind("s", input, null)).statusCode());
            assertEquals(2, f.messages.listBySession("s").size());
        }
    }

    @Test void revokingAShareAndClosingWorkInvalidateTheNextAttemptWithoutRevision() throws Exception {
        try (var f = new Fixture()) {
            var scope = MemoryExec.chat("peer", null, "s", "turn", false);
            var shares = new MemoryShareStore(f.jdbc);
            long item = f.item("other", "临时共享", null);
            long grant = shares.publish(item, "AGENT", "builtin", null, "agent", "peer", null);
            long work = f.works.add("s", null, "peer", null, "progress", null, "旧状态", null, null, null);
            var store = new MemorySnapshotStore(f.jdbc);
            var live = new MemoryLiveContext(f.items, f.works);
            var initial = new MemorySnapshot("turn", scope, store.watermark(),
                    List.of(f.items.visibleById(scope, item).orElseThrow()),
                    List.of(f.works.findById(work).orElseThrow()), 1, 0);
            assertTrue(initial.watermark() > 0);
            assertEquals(1, live.revalidate(initial, scope).items().size());
            assertEquals(1, live.revalidate(initial, scope).work().size());
            shares.revoke(grant);
            f.works.setStatus(work, "archived");
            assertEquals(initial.watermark(), store.watermark());
            var refreshed = live.revalidate(initial, scope);
            assertTrue(refreshed.items().isEmpty() && refreshed.work().isEmpty());
        }
    }

    @Test void legacyEventLookupMustMatchGraphProjectAndIdentity() throws Exception {
        try (var f = new Fixture()) {
            var origin = f.scope("s", null);
            f.events.append(origin, "chat_message:7", "chat", "user", null, "私有", "chat_message", 7);
            var project = MemoryExec.chat("builtin", "project", "s", null, false);
            assertTrue(f.events.window(project, null, null, null, null, List.of(), 10).isEmpty());
            f.jdbc.update("UPDATE memory_event SET identity=NULL");
            assertTrue(f.events.window(origin, null, null, null, null, List.of(), 10).isEmpty());
        }
    }

    @Test void heartbeatCannotReuseTemporaryOrGroupConversationByTitleOrId() throws Exception {
        try (var f = new Fixture()) {
            var threads = new ChatThreads(f.sessions, f.messages, f.turns);
            f.sessions.setMemoryOff("s", true);
            f.jdbc.update("UPDATE hub_session SET mode='group', title='测试' WHERE id='other'");
            String target = threads.openOrCreate("测试");
            assertFalse(List.of("s", "other").contains(target));
            assertEquals(target, threads.openOrCreate("测试"));
            assertTrue(threads.appendAssistantMessage("s", "通知").isEmpty());
            assertTrue(threads.appendAssistantMessage("other", "通知").isEmpty());
            assertTrue(threads.appendAssistantMessage(target, "通知").isPresent());
        }
    }
}
