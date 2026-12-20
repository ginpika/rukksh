package cc.ginpika.rukksh.agent.group;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ModelTarget;
import java.util.List;
import org.junit.jupiter.api.Test;


class GroupRewindTest {
    String group(GroupChatServiceTest.Fixture f) {
        return f.store.create("test", List.of("arch", "qa"), null, null, "all").id();
    }
    long add(GroupChatServiceTest.Fixture f, String id, String text) {
        return f.store.insertMessage(id, "user", null, null, text, null, null, null, null, null);
    }

    @Test void staleSelectionCannotRemoveOtherTimeline() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String a = group(f), b = group(f);
            long old = add(f, a, "A1");
            add(f, b, "B1");
            add(f, b, "B2");
            assertThrows(RuntimeException.class, () -> f.service.rewind(b, old));
            long first = f.store.listMessages(b).getFirst().id();
            assertThrows(RuntimeException.class, () -> f.service.rewind(b, first, first));
            assertEquals(2, f.store.listMessages(b).size());
            assertEquals(1, f.store.listMessages(a).size());
        }
    }

    @Test void retractionFailurePreservesMessages() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            long first = add(f, id, "example");
            var retractions = mock(MemoryRetractionStore.class);
            doThrow(new IllegalStateException("injected")).when(retractions)
                    .retractChat(eq(id), anyList(), anyList(), anyList(), anyLong());
            f.service.setMemoryRetractions(retractions);
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(f.ds));
            var initial = f.jdbc.queryForMap("SELECT context_scope_revision,context_stage FROM hub_session WHERE id=?",id);
            assertThrows(IllegalStateException.class, () ->
                    tx.execute(status -> f.service.rewind(id, first)));
            assertEquals(initial, f.jdbc.queryForMap("SELECT context_scope_revision,context_stage FROM hub_session WHERE id=?",id));
            verify(retractions).retractChat(eq(id), anyList(), anyList(), anyList(), anyLong());
            assertEquals(1, f.store.listMessages(id).size());
        }
    }

    @Test void sameTailReadsTheSamePayloadWithSmallAndLargeArchives() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            // Collect elapsed time and allocation as diagnostics only. Timing assertions are not portable.
            var bean = java.lang.management.ManagementFactory.getThreadMXBean();
            var allocations = bean instanceof com.sun.management.ThreadMXBean mx
                    && mx.isThreadAllocatedMemoryEnabled() ? mx : null;
            for (int archived : List.of(100,5000)) {
                String id = group(f);
                f.jdbc.update("""
                        WITH RECURSIVE history(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM history WHERE n<?)
                        INSERT INTO chat_message(session_id,role,content,context,created_at)
                        SELECT ?,'user','旧消息',?,n FROM history
                        """,archived,id,"x".repeat(2048));
                long cutoff = f.store.page(id,null,1).getFirst().id();
                for (int i=0;i<12;i++) add(f,id,"当前消息");
                for (int i=0;i<20;i++) f.store.timeline(id,cutoff);
                long[] elapsed = new long[100];
                long start = allocations==null ? 0 : allocations.getCurrentThreadAllocatedBytes();
                for (int i=0;i<elapsed.length;i++) {
                    long then=System.nanoTime();
                    var tail=f.store.timeline(id,cutoff);
                    elapsed[i]=System.nanoTime()-then;
                    assertEquals(12,tail.size());
                }
                long allocated=allocations==null ? -1 : (allocations.getCurrentThreadAllocatedBytes()-start)/elapsed.length;
                java.util.Arrays.sort(elapsed);
                int bytes = f.store.timeline(id,cutoff).stream()
                        .mapToInt(r->r.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();
                assertEquals(144,bytes);
                System.out.printf("Group timeline archived=%d contentBytes=%d allocatedBytesPerRead=%d p95Micros=%d%n",
                        archived,bytes,allocated,elapsed[94]/1000);
            }
        }
    }

    @Test void temporaryGroupDoesNotCreateSnapshots() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            var group = f.service.createGroup(new GroupDtos.CreateGroupRequest(
                    "临时",List.of("arch","qa"),null,null,"all",true));
            assertTrue(group.memoryOff());
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenReturn(f.textReply("ok"));
            f.service.sendMessage(group.id(),new GroupDtos.SendRequest("临时消息",null,"all",2),null);
            assertEquals(3,f.store.listMessages(group.id()).size());
            assertEquals(0,f.jdbc.queryForObject("SELECT count(*) FROM memory_snapshot WHERE session_id=?",Integer.class,group.id()));
        }
    }

    @Test void pagesAreDisjointAndTimelineOnlyReadsActiveContent() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            for (int i=0; i<120; i++) add(f,id,"历史" + i);
            var first = f.store.page(id,null,60);
            var older = f.store.page(id,first.getFirst().id(),60);
            assertEquals(60,first.size());
            assertEquals(60,older.size());
            assertEquals("历史59",older.getLast().content());
            assertEquals("历史60",first.getFirst().content());
            long peer = f.store.insertMessage(id,"peer","qa","审阅者","回答","过程",null,"[]",null,"原始请求");
            var tail = f.store.timeline(id,first.getLast().id());
            assertEquals(1,tail.size());
            assertNull(tail.getFirst().reasoning());
            assertNull(tail.getFirst().context());
            assertEquals("原始请求",f.store.messageContext(id,peer).orElseThrow());
            assertThrows(RuntimeException.class,() -> f.service.rewind(id,peer,peer));
            assertEquals(2,f.service.rewind(id,first.getLast().id(),peer));
            assertThrows(RuntimeException.class,() -> f.service.rewind(id,first.getLast().id(),peer));
        }
    }

    @Test void rewindRemovesGroupSpeakerSnapshots() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            f.service.setMemoryRetractions(new MemoryRetractionStore(f.jdbc, f.items,
                    new MemoryCandidateStore(f.jdbc)));
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenReturn(f.textReply("ok"));
            f.service.sendMessage(id, new GroupDtos.SendRequest("example", null, "all", 2), null);
            String sql = "SELECT count(*) FROM memory_snapshot WHERE session_id=?";
            assertEquals(2, f.jdbc.queryForObject(sql, Integer.class, id));
            assertEquals(3, f.service.rewind(id, f.store.listMessages(id).getFirst().id()));
            assertEquals(0, f.jdbc.queryForObject(sql, Integer.class, id));
        }
    }

    @Test void lateCompactionCannotReintroduceDeletedText() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            long first = add(f, id, "REMOVED_TOKEN");
            for (int i = 0; i < 7; i++) add(f, id, "row" + i);
            var compactor = mock(ContextCompactor.class);
            var assembler = new GroupContextAssembler(f.om, f.prompts, f.tools, f.projects,
                    f.snapshotBuilder, compactor, f.contextProps, f.memoryProps);
            var service = new GroupChatService(f.store, f.agents, f.scheduler, assembler,
                    f.runtime, f.dispatcher, f.tools, f.terminal, f.settings, f.llm, f.om, new cc.ginpika.rukksh.agent.runtime.TaskStore(f.jdbc));
            // 确定性地安排「读历史 → 回退 → 摘要返回」，不依赖线程时序。
            when(compactor.compactHistory(any(), anyList(), isNull(), anyInt(), anyInt(), any())).thenAnswer(inv -> {
                assertTrue(inv.getArgument(1).toString().contains("REMOVED_TOKEN"));
                assertEquals(8, service.rewind(id, first));
                return "REMOVED_TOKEN";
            });
            service.compact(id, null);
            assertTrue(f.store.listMessages(id).isEmpty());
            add(f, id, "new");
            var row = f.store.findById(id).orElseThrow();
            var assembled = assembler.assemble(row, f.architect, List.of(f.architect, f.qa),
                    f.store.listMessages(id), f.store.readStage(row.contextStage()),
                    new ModelTarget("http://mock.local", "key", "mock-model"), "new", "next", 32000);
            assertFalse(assembled.prepare(1, assembled.body()).body().toString().contains("REMOVED_TOKEN"));
        }
    }

    @Test void aNewSpeakerCanAnswerAfterLongUnbrokenHistory() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            add(f, id, "历史".repeat(20000));
            add(f, id, "只回答新问题");
            f.store.insertMessage(id, "peer", "qa", "QA", "同事的补充", null, null, null, null, null);
            var turn = f.assembler.assemble(f.store.findById(id).orElseThrow(), f.architect,
                    List.of(f.architect, f.qa), f.store.listMessages(id), null,
                    new ModelTarget("http://mock.local", "key", "model"), "只回答新问题", "test", 16384);
            String sent = turn.prepare(0, turn.body()).body().toString();
            assertTrue(sent.contains("只回答新问题"));
            assertTrue(sent.contains("同事的补充"));
            assertFalse(sent.contains("历史".repeat(5000)));
        }
    }

    @Test void delayedMemberDeliveryCannotUndoRewind() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            long first = add(f, id, "撤回");
            String turn = "group:" + id + ":" + first + ":arch:uuid";
            f.store.linkTurn(id, first, turn);
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(f.ds));
            var sessions = new cc.ginpika.rukksh.agent.chat.store.HubSessionStore(f.jdbc);
            var delivery = new cc.ginpika.rukksh.agent.peer.AgentMessageDelivery(sessions, null,
                    new cc.ginpika.rukksh.agent.chat.turn.TurnStore(f.jdbc), f.jdbc,
                    mock(cc.ginpika.rukksh.agent.chat.SessionEventBus.class),
                    mock(cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus.class), tx);
            var outcome = new cc.ginpika.rukksh.agent.runtime.AgentRunner.Outcome(42, "done", "回报", null);
            delivery.deliver(id, "qa", "QA", outcome, turn);
            assertEquals(2, f.store.listMessages(id).size());
            f.service.rewind(id, first);
            delivery.deliver(id, "qa", "QA", outcome, turn);
            assertTrue(f.store.listMessages(id).isEmpty());
        }
    }

    @Test void rewindFencesOnlyDelegationsOfDiscardedSpeakers() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            f.service.setMemoryRetractions(new MemoryRetractionStore(f.jdbc, f.items, new MemoryCandidateStore(f.jdbc)));
            long first = add(f, id, "保留"), last = add(f, id, "撤销");
            var tasks = new cc.ginpika.rukksh.agent.runtime.TaskStore(f.jdbc);
            var pad = new cc.ginpika.rukksh.agent.subagent.ScratchpadStore(f.jdbc);
            var execs = new cc.ginpika.rukksh.agent.runtime.ExecStore(f.jdbc);
            var access = new cc.ginpika.rukksh.ai.core.MemoryAccess(f.jdbc, f.memoryProps);
            for (long trigger : List.of(first, last)) {
                String turn = "group:" + id + ":" + trigger + ":arch:uuid";
                f.store.linkTurn(id, trigger, turn);
                String payload = f.om.createObjectNode().put("turn_key", "turn:" + turn)
                        .put("sender_id", "arch").put("message", "消息").toString();
                long task = tasks.beginExec("agent", null, null, null, id, "arch", "任务", payload, "[]");
                tasks.beginExec("agent_message", null, null, null, id, "qa", "实名", payload, "[]");
                pad.append(id, "arch", task, "工作" + trigger);
            }
            var ids = f.jdbc.queryForList("SELECT id FROM task ORDER BY id", Long.class);
            assertEquals(2, execs.agentMessageExchanges(id, ids.get(1)).size());
            assertEquals(1, f.service.rewind(id, last));
            assertEquals(ids.subList(2, 4), ids.stream().filter(tasks::retracted).toList());
            assertEquals(1, execs.agentMessageExchanges(id, ids.get(1)).size());
            assertTrue(execs.agentMessageExchanges(id, ids.getLast()).isEmpty());
            assertEquals(0, tasks.setCheckpoint(ids.get(2), "迟到的检查点"));
            assertNull(tasks.checkpointOf(ids.get(2)));
            pad.append(id, "arch", ids.get(2), "迟到");
            assertEquals(List.of("工作" + first), pad.recent(id, 10).stream().map(e -> e.content()).toList());
            assertFalse(access.allowed(cc.ginpika.rukksh.ai.core.MemoryExec.chat("arch", null, id,
                    ids.get(2), null, cc.ginpika.rukksh.ai.core.MemoryIdentity.REAL)));
        }
    }
}
