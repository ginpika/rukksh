package cc.ginpika.rukksh.agent.chat.store;

import org.springframework.jdbc.core.JdbcTemplate;

/** Clears non-cascading legacy relations within the caller's session-deletion transaction. */
public final class LegacySessionCleanup {

    private LegacySessionCleanup() {
    }

    public static void deleteForSession(JdbcTemplate jdbc, String sessionId) {
        jdbc.update("DELETE FROM memory_work WHERE session_id=? AND kind='recent_input'", sessionId);
        jdbc.update("""
                DELETE FROM roundtable_topic_event
                WHERE topic_id IN (SELECT id FROM roundtable_topic WHERE session_id = ?)
                """, sessionId);
        jdbc.update("DELETE FROM roundtable_topic WHERE session_id = ?", sessionId);
        jdbc.update("DELETE FROM collaboration_issue WHERE parent_session_id = ? OR session_id = ?",
                sessionId, sessionId);
    }
}
