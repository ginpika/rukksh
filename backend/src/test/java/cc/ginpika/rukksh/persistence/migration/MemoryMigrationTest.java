package cc.ginpika.rukksh.persistence.migration;

import static org.junit.jupiter.api.Assertions.*;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.memory.MemoryVocabulary;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

class MemoryMigrationTest {
    @Test void v10RestoresOnlyUnambiguousPrivateSessionsAndKeepsTheEvidence() {
        var ds = cc.ginpika.rukksh.TestSqliteDb.dataSource();
        try {
            var jdbc = new JdbcTemplate(ds);
            jdbc.update("UPDATE _schema SET version=9");
            var graph = new MemoryGraphStore(jdbc);
            var items = graph.claims();
            var origin = MemoryExec.chat("a",null,"origin",null,false);
            var debug = MemoryExec.chat("a",null,"debug",null,false);
            var old = new MemoryItemStore.Ownership(null,"AGENT","AGENT","L2",null,null,null,"a");
            var profile = new MemoryItemStore.Ownership(null,"USER","USER_PROFILE","L1",null,null,null,null);
            var g = new MemoryItemStore.Governance("a","inferred","inferred","normal",MemoryIdentity.REAL);
            long first = items.insert(old,g,"project","灯塔","灯塔",1,"auto",null,null);
            long second = items.insert(old,g,"fact","调试","调试",1,"explicit",null,null);
            long mixed = items.insert(old,g,"fact","混合","混合",1,"auto",null,null);
            long shared = items.insert(profile,g,"profile","偏好","偏好",1,"manual",null,null);
            String a = graph.episode("chat_message:880","原文",origin,1);
            String b = graph.episode("chat_message:881","调试原文",debug,2);
            graph.support(first,a);
            graph.support(first,graph.episode("ingest:1","提炼",origin,3));
            graph.support(second,b);
            graph.support(mixed,a);
            graph.support(mixed,b);
            graph.support(shared,a);
            var migration = new SchemaMigrations(jdbc,
                    new TransactionTemplate(new DataSourceTransactionManager(ds)), "jdbc:sqlite::memory:");
            migration.apply();
            migration.apply();
            assertEquals(10,jdbc.queryForObject("SELECT version FROM _schema",Integer.class));
            assertEquals(4,items.listAll().size());
            var restored = items.visibleById(origin,first).orElseThrow();
            assertEquals("origin",restored.sessionId());
            assertEquals(MemoryVocabulary.fingerprint("AGENT",null,"a","AGENT","project","灯塔","L2","origin",42L),
                    restored.fingerprint());
            assertEquals("原文",graph.evidence(origin,first,0,8).evidence().getFirst().payload());
            assertTrue(items.visibleById(debug,first).isEmpty());
            assertTrue(items.visibleById(origin,second).isEmpty());
            assertTrue(items.visibleById(debug,second).isPresent());
            assertTrue(items.visibleById(debug,shared).isPresent());
            assertFalse(graph.evidence(debug,shared,0,8).evidence().getFirst().readable());
            assertTrue(items.historicalById(debug,mixed).isEmpty());
            assertTrue(items.visibleById(origin,mixed).isEmpty());
            assertEquals(2,graph.evidence(MemoryExec.system(null),mixed,0,8).evidence().size());
            assertEquals(3,jdbc.queryForObject("SELECT count(*) FROM memory_revision WHERE op IN ('bind_session','unresolved_session')",Integer.class));
        } finally { ds.destroy(); }
    }

    @Test void v10RekeysPreviouslyBoundStrictModeWithoutReleasingOldForgetRequests() {
        var ds = cc.ginpika.rukksh.TestSqliteDb.dataSource();
        try {
            var jdbc = new JdbcTemplate(ds);
            var items = new MemoryItemStore(jdbc);
            var own = new MemoryItemStore.Ownership(null,"AGENT","AGENT","L2",null,"s",null,"a");
            var g = new MemoryItemStore.Governance("a","inferred","inferred","normal",MemoryIdentity.REAL);
            long id = items.insert(own,g,"method","方法","方法",1,"auto",null,null);
            String current = items.findById(id).orElseThrow().fingerprint();
            String old = MemoryVocabulary.fingerprint("AGENT",null,"a","AGENT","method","方法");
            jdbc.update("UPDATE graph_claim SET fingerprint=? WHERE id=?",old,id);
            var revocations = new cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore(jdbc);
            revocations.add(null,old,"旧版遗忘",false);
            new PrivateMemorySessions(jdbc).apply();
            assertNotEquals(old,current);
            assertEquals(current,items.findById(id).orElseThrow().fingerprint());
            assertTrue(revocations.blocked(own,"method","方法",current));
        } finally { ds.destroy(); }
    }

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
            assertEquals(10,jdbc.queryForObject("SELECT version FROM _schema",Integer.class));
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
