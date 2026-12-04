package cc.ginpika.rukksh.persistence.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class LegacyCollaborationBackfillTest {
    @Test
    void schemaReplayBackfillsOnlyAssignmentsAndDeliveriesWithExistingParents() {
        var dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        try {
            var schema = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
            schema.execute(dataSource);
            var jdbc = new JdbcTemplate(dataSource);
            assertEquals(1, jdbc.queryForObject("PRAGMA foreign_keys", Integer.class));

            jdbc.update("INSERT INTO project(id,name,created_at,updated_at) VALUES('p','Project',1,1)");
            jdbc.update("""
                    INSERT INTO hub_session(id,project_id,created_at,updated_at) VALUES
                    ('assigned','p',1,1), ('missing-todo','p',1,1),
                    ('delivered','p',1,1), ('missing-project','removed-project',1,1)
                    """);
            jdbc.update("""
                    INSERT INTO roundtable_todo(id,session_id,title,status,seq,created_at,updated_at)
                    VALUES('todo','assigned','Work','doing',1,1,1)
                    """);
            jdbc.update("""
                    INSERT INTO collaboration_plan(session_id,coordinator_id,phase,todo_id,executor_id,reviewer_id,evidence)
                    VALUES ('assigned','owner','executing','todo','executor','reviewer',NULL),
                           ('missing-todo','owner','checking','removed-todo','executor','reviewer',NULL),
                           ('delivered','owner','completed',NULL,NULL,NULL,'verified'),
                           ('missing-project','owner','completed',NULL,NULL,NULL,'verified')
                    """);

            schema.execute(dataSource);
            schema.execute(dataSource);

            assertEquals(List.of("assigned"), jdbc.queryForList("SELECT session_id FROM collaboration_assignment", String.class));
            assertEquals(List.of("delivered"), jdbc.queryForList("SELECT source_session_id FROM project_document", String.class));
            assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM collaboration_plan", Integer.class));
            assertTrue(jdbc.queryForList("PRAGMA foreign_key_check").isEmpty());
        } finally {
            dataSource.destroy();
        }
    }
}
