package cc.ginpika.rukksh.agent.chat;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.shared.error.DomainException;
import org.junit.jupiter.api.Test;

class ChatSessionActionsTest {

    @Test
    void renameUpdatesTitleWithoutMovingOrderAndValidatesInput() throws Exception {
        try (var f = new ChatSessionClearTest.Fixture()) {
            f.addAiSession("s1", null, 2);
            f.addGroupSession("g1");
            long beforeInteraction = f.service.list().getFirst().lastInteractionAt();

            ChatDtos.SessionItem renamed = f.service.rename("s1", "  重构侧边栏交互  ");
            assertEquals("重构侧边栏交互", renamed.title());
            assertEquals(beforeInteraction, renamed.lastInteractionAt());
            assertEquals("重构侧边栏交互", f.sessions.findById("s1").orElseThrow().title());

            var blank = assertThrows(DomainException.class, () -> f.service.rename("s1", "   "));
            assertEquals(DomainException.ErrorKind.BAD_REQUEST, blank.kind());

            var tooLong = assertThrows(DomainException.class, () -> f.service.rename("s1", "a".repeat(121)));
            assertEquals(DomainException.ErrorKind.BAD_REQUEST, tooLong.kind());

            var groupErr = assertThrows(DomainException.class, () -> f.service.rename("g1", "新群名"));
            assertEquals(DomainException.ErrorKind.CONFLICT, groupErr.kind());

            var missing = assertThrows(DomainException.class, () -> f.service.rename("missing", "新名称"));
            assertEquals(DomainException.ErrorKind.NOT_FOUND, missing.kind());
        }
    }

    @Test
    void pinAndUnpinPersistAndBlockArchivedOrGroupSessions() throws Exception {
        try (var f = new ChatSessionClearTest.Fixture()) {
            f.addAiSession("s1", null, 1);
            f.addGroupSession("g1");

            ChatDtos.SessionItem pinned = f.service.setPinned("s1", true);
            assertTrue(pinned.pinned());
            assertNotNull(pinned.pinnedAt());
            long firstPinnedAt = pinned.pinnedAt();

            // Re-pinning preserves original pinnedAt timestamp.
            ChatDtos.SessionItem repinned = f.service.setPinned("s1", true);
            assertTrue(repinned.pinned());
            assertEquals(firstPinnedAt, repinned.pinnedAt());

            ChatDtos.SessionItem unpinned = f.service.setPinned("s1", false);
            assertFalse(unpinned.pinned());
            assertNull(unpinned.pinnedAt());

            var groupErr = assertThrows(DomainException.class, () -> f.service.setPinned("g1", true));
            assertEquals(DomainException.ErrorKind.CONFLICT, groupErr.kind());

            f.service.setArchived("s1", true);
            var archivedErr = assertThrows(DomainException.class, () -> f.service.setPinned("s1", true));
            assertEquals(DomainException.ErrorKind.CONFLICT, archivedErr.kind());
        }
    }

    @Test
    void archiveHidesFromDefaultListClearsPinBlocksRunningAndRestores() throws Exception {
        try (var f = new ChatSessionClearTest.Fixture()) {
            f.addAiSession("s1", null, 2);
            f.addAiSession("s2", null, 2);
            f.service.setPinned("s1", true);

            // Running sessions cannot be archived until stopped.
            var run = f.live.start("s1", 1L, "生成中");
            var runningErr = assertThrows(DomainException.class, () -> f.service.setArchived("s1", true));
            assertEquals(DomainException.ErrorKind.CONFLICT, runningErr.kind());
            f.live.finish(run, "完成");

            ChatDtos.SessionItem archived = f.service.setArchived("s1", true);
            assertTrue(archived.archived());
            assertNotNull(archived.archivedAt());
            assertFalse(archived.pinned());
            assertNull(archived.pinnedAt());

            assertEquals(1, f.service.list().size());
            assertEquals("s2", f.service.list().getFirst().id());
            assertEquals(2, f.service.list(true).size());
            assertEquals("s2", f.sessions.latest().orElseThrow().id());
            assertTrue(f.sessions.findByTitle("标题-s1").isEmpty());

            // Bulk clearing active agent history preserves archived sessions.
            ChatDtos.SessionsCleared cleared = f.service.clearByAgent(null);
            assertEquals(1, cleared.deletedSessions());
            assertTrue(f.sessions.findById("s1").isPresent());

            // Restoring makes the session active again.
            ChatDtos.SessionItem restored = f.service.setArchived("s1", false);
            assertFalse(restored.archived());
            assertNull(restored.archivedAt());
            assertEquals(1, f.service.list().size());
            assertEquals("s1", f.service.list().getFirst().id());
        }
    }
}
