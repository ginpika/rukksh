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

/** 只在仓库既有的内存 SQLite fixture 里复现，断言描述评审时的异常行为。 */
class GroupRewindProbeTest {
    String group(GroupChatServiceTest.Fixture f) {
        return f.store.create("test", List.of("arch", "qa"), null, null, "all").id();
    }
    long add(GroupChatServiceTest.Fixture f, String id, String text) {
        return f.store.insertMessage(id, "user", null, null, text, null, null, null, null, null);
    }

    @Test void staleSelectionCanRemoveWholeOtherTimeline() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String a = group(f), b = group(f);
            long old = add(f, a, "A1");
            add(f, b, "B1");
            add(f, b, "B2");
            assertEquals(2, f.service.rewind(b, old));
            assertTrue(f.store.listMessages(b).isEmpty());
            assertEquals(1, f.store.listMessages(a).size());
        }
    }

    @Test void retractionFailureStillReturnsSuccess() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            long first = add(f, id, "example");
            var retractions = mock(MemoryRetractionStore.class);
            doThrow(new IllegalStateException("injected")).when(retractions)
                    .retractChat(eq(id), anyList(), anyList(), anyList(), anyLong());
            f.service.setMemoryRetractions(retractions);
            assertEquals(1, f.service.rewind(id, first));
            verify(retractions).retractChat(eq(id), anyList(), anyList(), anyList(), anyLong());
            assertTrue(f.store.listMessages(id).isEmpty());
        }
    }

    @Test void rewindLeavesGroupSpeakerSnapshots() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            f.service.setMemoryRetractions(new MemoryRetractionStore(f.jdbc, f.items,
                    new MemoryCandidateStore(f.jdbc)));
            when(f.llm.chatRaw(any(), any(), any(), anyString(), any())).thenReturn(f.textReply("ok"));
            f.service.sendMessage(id, new GroupDtos.SendRequest("example", null, "all", 2), null);
            String sql = "SELECT count(*) FROM memory_snapshot WHERE session_id=?";
            assertEquals(2, f.jdbc.queryForObject(sql, Integer.class, id));
            assertEquals(3, f.service.rewind(id, f.store.listMessages(id).getFirst().id()));
            assertEquals(2, f.jdbc.queryForObject(sql, Integer.class, id));
        }
    }

    @Test void compactionFinishingAfterRewindReintroducesDeletedText() throws Exception {
        try (var f = new GroupChatServiceTest.Fixture()) {
            String id = group(f);
            long first = add(f, id, "REMOVED_TOKEN");
            for (int i = 0; i < 7; i++) add(f, id, "row" + i);
            var compactor = mock(ContextCompactor.class);
            var assembler = new GroupContextAssembler(f.om, f.prompts, f.tools, f.projects,
                    f.snapshotBuilder, compactor, f.contextProps, f.memoryProps);
            var service = new GroupChatService(f.store, f.agents, f.scheduler, assembler,
                    f.runtime, f.dispatcher, f.tools, f.terminal, f.settings, f.llm, f.om);
            // 确定性地安排「读历史 → 回退 → 摘要返回」，不依赖线程时序。
            when(compactor.compact(any(), anyList(), isNull(), anyInt())).thenAnswer(inv -> {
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
            assertTrue(assembled.prepare(1, assembled.body()).body().toString().contains("REMOVED_TOKEN"));
        }
    }
}
