package cc.ginpika.rukksh.persistence.migration;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

class MemoryMigrationTest {
    @Test void v4PreservesUnknownHistoryAndDemotesUnconfirmedSharedFacts() throws Exception {
        var ds = new SingleConnectionDataSource("jdbc:sqlite::memory:",true);
        try {
            ScriptUtils.executeSqlScript(ds.getConnection(),new ClassPathResource("schema.sql"));
            var jdbc = new JdbcTemplate(ds);
            jdbc.update("UPDATE _schema SET version=3");
            jdbc.update("INSERT INTO graph_claim(scope,body,source,valid_from,created_at,updated_at,owner,domain,layer,project_id,session_id,status,version) "
                    + "VALUES('fact','模型假设','auto',1,1,1,'PROJECT','PROJECT','L1','p','s','active',0)");
            jdbc.update("INSERT INTO memory_event(event_key,kind,actor,ref_type,ref_id,created_at) VALUES('legacy','chat','user','chat_message',1,1)");
            var migration = new SchemaMigrations(jdbc,new TransactionTemplate(new DataSourceTransactionManager(ds)),"jdbc:sqlite::memory:");
            migration.apply(); migration.apply();
            assertEquals(9,jdbc.queryForObject("SELECT version FROM _schema",Integer.class));
            assertEquals("L3",jdbc.queryForObject("SELECT layer FROM graph_claim",String.class));
            assertNull(jdbc.queryForObject("SELECT agent_id FROM memory_event",String.class));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM memory_event",Integer.class));
        } finally { ds.destroy(); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 8})
    void migrationRestoresManualRulesAndClosesDetachedScenes(int version) {
        var ds = cc.ginpika.rukksh.TestSqliteDb.dataSource();
        try {
            var jdbc = new JdbcTemplate(ds);
            jdbc.update("UPDATE _schema SET version = ?", version);
            for (String source : java.util.List.of("manual", "explicit", "auto")) {
                jdbc.update("""
                        INSERT INTO graph_claim(scope, body, source, owner, domain, layer, source_kind,
                            evidence_level, identity, status, valid_from, created_at, updated_at)
                        VALUES ('directive', ?, ?, 'USER', 'USER_PROFILE', 'L1', 'inferred',
                            'explicit', 'REAL', ?, 1, 1, 1)
                        """, source, source, version == 1 ? null : "active");
            }
            jdbc.update("INSERT INTO hub_session(id, mode, created_at) VALUES ('s', 'ai', 1)");
            jdbc.update("""
                    INSERT INTO chat_scene(id, session_id, status, stage, created_at, updated_at)
                    VALUES (1, 's', 'active', '{}', 1, 1), (2, 's', 'active', '{}', 1, 1)
                    """);
            jdbc.update("UPDATE hub_session SET active_scene_id = 2 WHERE id = 's'");
            var migration = new SchemaMigrations(jdbc,
                    new TransactionTemplate(new DataSourceTransactionManager(ds)), "jdbc:sqlite::memory:");
            migration.apply();
            migration.apply();

            var items = new cc.ginpika.rukksh.ai.memory.store.MemoryItemStore(jdbc);
            var confirmed = items.listAll().stream().filter(item -> item.isConfirmedDirective())
                    .map(item -> item.source()).toList();
            assertEquals(java.util.List.of("manual"), confirmed);
            assertEquals("ended", jdbc.queryForObject("SELECT status FROM chat_scene WHERE id = 1", String.class));
            assertNull(jdbc.queryForObject("SELECT stage FROM chat_scene WHERE id = 1", String.class));
            assertEquals("active", jdbc.queryForObject("SELECT status FROM chat_scene WHERE id = 2", String.class));
        } finally {
            ds.destroy();
        }
    }

    @Test void v7PreservesScopeOfExistingSubagentTasks() throws Exception {
        var source = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        try {
            ScriptUtils.executeSqlScript(source.getConnection(), new ClassPathResource("schema.sql"));
            var jdbc = new JdbcTemplate(source);
            jdbc.update("UPDATE _schema SET version=6");
            jdbc.update("INSERT INTO task(id,kind,status,created_at,updated_at,payload) VALUES(1,'subagent','done',1,1,?)",
                    """
                    {"task":"keep this","_minis_context":{"parent_task_id":24,"refs":["message:5"]}}
                    """);
            jdbc.update("INSERT INTO task(id,kind,status,created_at,updated_at,payload) VALUES(2,'subagent','done',1,1,'plain text')");
            var migration = new SchemaMigrations(jdbc,
                    new TransactionTemplate(new DataSourceTransactionManager(source)), "jdbc:sqlite::memory:");
            migration.apply();
            migration.apply();
            assertEquals(24, jdbc.queryForObject(
                    "SELECT json_extract(payload, '$._rukksh_context.parent_task_id') FROM task WHERE id=1", Integer.class));
            assertEquals("message:5", jdbc.queryForObject(
                    "SELECT json_extract(payload, '$._rukksh_context.refs[0]') FROM task WHERE id=1", String.class));
            assertEquals("keep this", jdbc.queryForObject(
                    "SELECT json_extract(payload, '$.task') FROM task WHERE id=1", String.class));
            assertNull(jdbc.queryForObject(
                    "SELECT json_type(payload, '$._minis_context') FROM task WHERE id=1", String.class));
            assertEquals("plain text", jdbc.queryForObject("SELECT payload FROM task WHERE id=2", String.class));
        } finally {
            source.destroy();
        }
    }
}
