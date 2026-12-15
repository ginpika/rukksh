package cc.ginpika.rukksh.agent.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class GroupSessionStoreTest {

    @Test
    void sidebarTimesIgnoreConfigurationChangesAndNonMessageEvents() throws Exception {
        try (var f = new Fixture()) {
            f.insertSession("single", "ai");
            f.insertSession("group", GroupSessionStore.MODE);
            f.jdbc.update("UPDATE hub_session SET updated_at = 100");
            f.jdbc.update("""
                    INSERT INTO chat_message (session_id, role, content, created_at)
                    VALUES ('single', 'assistant', 'answer', 3), ('group', 'peer', 'speech', 5),
                           ('single', 'event', 'event', 8), ('group', 'event', 'event', 9)
                    """);
            var single = new HubSessionStore(f.jdbc).listWithActivity().getFirst();
            assertEquals(3, single.lastInteractionAt());
            var group = f.store.findById("group").orElseThrow();
            assertEquals(new GroupSessionStore.MessageStats(2, 5), f.store.messageStats(group));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {GroupSessionStore.MODE, GroupSessionStore.LEGACY_MODE})
    void deletesGroupWithTurnAndLegacyChildren(String mode) throws Exception {
        try (var f = new Fixture()) {
            f.insertSession("group", mode);
            f.insertSession("parent", GroupSessionStore.LEGACY_MODE);
            f.insertSession("issue", GroupSessionStore.LEGACY_MODE);
            f.insertTopic("group-topic", "group");
            f.insertTopic("parent-topic", "parent");
            f.insertIssue("group-as-parent", "group", "issue");
            f.insertIssue("group-as-issue", "parent", "group");
            f.insertIssue("unrelated-issue", "issue", "parent");
            f.jdbc.update("INSERT INTO chat_scene (session_id, created_at, updated_at) VALUES ('group', 1, 1)");
            f.jdbc.update("INSERT INTO roundtable_todo (id, session_id, title, status, seq, created_at, updated_at) "
                    + "VALUES ('parent-work', 'parent', 'Work', 'done', 1, 1, 1)");
            f.jdbc.update("INSERT INTO collaboration_issue_work (issue_id, todo_id) "
                    + "VALUES ('group-as-issue', 'parent-work')");

            assertTrue(f.store.delete("group"));
            assertFalse(f.store.delete("group"));

            assertEquals(2, f.count("hub_session"));
            assertEquals(2, f.count("chat_message"));
            assertEquals(2, f.count("chat_turn"));
            assertEquals(0, f.count("chat_scene"));
            assertEquals(1, f.count("roundtable_topic"));
            assertEquals("parent-topic", f.jdbc.queryForObject("SELECT topic_id FROM roundtable_topic_event", String.class));
            assertEquals("unrelated-issue", f.jdbc.queryForObject("SELECT id FROM collaboration_issue", String.class));
            assertEquals(0, f.count("collaboration_issue_work"));
            assertEquals(1, f.count("roundtable_todo"));
            assertTrue(f.jdbc.queryForList("PRAGMA foreign_key_check").isEmpty());
        }
    }

    @Test
    void hubSessionStoreAlsoClearsLegacyRelations() throws Exception {
        try (var f = new Fixture()) {
            f.jdbc.update("INSERT INTO hub_session (id, mode, created_at) VALUES ('single', 'ai', 1)");
            f.insertSession("issue", GroupSessionStore.LEGACY_MODE);
            f.insertTopic("single-topic", "single");
            f.insertIssue("single-as-parent", "single", "issue");

            assertEquals(1, new HubSessionStore(f.jdbc).delete("single"));

            assertEquals(1, f.count("hub_session"));
            assertEquals(0, f.count("roundtable_topic"));
            assertEquals(0, f.count("roundtable_topic_event"));
            assertEquals(0, f.count("collaboration_issue"));
            assertTrue(f.jdbc.queryForList("PRAGMA foreign_key_check").isEmpty());
        }
    }

    @Test
    void rejectsSingleChatBeforeDeletingItsMessages() throws Exception {
        try (var f = new Fixture()) {
            f.insertSession("single", "ai");

            assertFalse(f.store.delete("single"));

            assertEquals(1, f.count("hub_session"));
            assertEquals(1, f.count("chat_message"));
            assertEquals(1, f.count("chat_turn"));
        }
    }

    @Test
    void rollsBackChildrenWhenTheSessionDeleteFails() throws Exception {
        try (var f = new Fixture()) {
            f.insertSession("group", GroupSessionStore.MODE);
            f.insertTopic("group-topic", "group");
            f.jdbc.execute("CREATE TRIGGER prevent_delete BEFORE DELETE ON hub_session "
                    + "BEGIN SELECT RAISE(ABORT, 'test failure'); END");

            var failure = assertThrows(DataAccessException.class, () -> f.store.delete("group"));
            assertTrue(failure.getMostSpecificCause().getMessage().contains("test failure"));

            assertEquals(1, f.count("hub_session"));
            assertEquals(1, f.count("chat_message"));
            assertEquals(1, f.count("chat_turn"));
            assertEquals(1, f.count("roundtable_topic"));
            assertEquals(1, f.count("roundtable_topic_event"));
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        private final JdbcTemplate jdbc = new JdbcTemplate(ds);
        private final GroupSessionStore store;

        private Fixture() throws Exception {
            try (var connection = ds.getConnection()) {
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("schema.sql"));
            }
            assertEquals(1, jdbc.queryForObject("PRAGMA foreign_keys", Integer.class));

            var proxy = new ProxyFactory(new GroupSessionStore(jdbc, new ObjectMapper()));
            proxy.setProxyTargetClass(true);
            var interceptor = new TransactionInterceptor();
            interceptor.setTransactionManager(new DataSourceTransactionManager(ds));
            interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
            proxy.addAdvice(interceptor);
            store = (GroupSessionStore) proxy.getProxy();
        }

        private void insertSession(String id, String mode) {
            jdbc.update("INSERT INTO hub_session (id, mode, created_at) VALUES (?, ?, 1)", id, mode);
            jdbc.update("INSERT INTO chat_message (session_id, role, content, created_at) VALUES (?, 'user', 'hello', 1)", id);
            jdbc.update("INSERT INTO chat_turn (session_id, trigger_source, created_at, updated_at) "
                    + "VALUES (?, 'SUBAGENT_REPORT', 1, 1)", id);
        }

        private void insertTopic(String topicId, String sessionId) {
            jdbc.update("INSERT INTO roundtable_topic (id, session_id, origin, status, created_at) "
                    + "VALUES (?, ?, 'user', 'closed', 1)", topicId, sessionId);
            jdbc.update("INSERT INTO roundtable_topic_event (topic_id, seq, actor, kind, created_at) "
                    + "VALUES (?, 1, 'user', 'topic_open', 1)", topicId);
        }

        private void insertIssue(String id, String parentId, String sessionId) {
            jdbc.update("INSERT INTO collaboration_issue (id, parent_session_id, session_id, title, message_id, created_at) "
                    + "VALUES (?, ?, ?, 'Issue', 1, 1)", id, parentId, sessionId);
        }

        private int count(String table) {
            return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        }

        @Override
        public void close() {
            ds.destroy();
        }
    }
}
