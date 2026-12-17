package cc.ginpika.rukksh.persistence.migration;

import cc.ginpika.rukksh.ai.memory.MemoryVocabulary;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/** v10: recover L2 ownership from the complete evidence graph, never from a title or the last chat. */
final class PrivateMemorySessions {
    private static final Logger log = LoggerFactory.getLogger(PrivateMemorySessions.class);
    private final JdbcTemplate jdbc;

    PrivateMemorySessions(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    void apply() {
        // Count retracted sources too. Retraction cannot make a previously mixed statement safe.
        // No hub_session join: a deleted conversation must not turn into unscoped agent memory.
        record Binding(long id, String session) {}
        var rows = jdbc.query("""
                SELECT c.id, CASE WHEN count(DISTINCT e.session_id)=1
                        AND count(NULLIF(trim(e.session_id),''))=count(*)
                        AND min(e.project_id IS c.project_id AND e.agent_id IS c.agent_id
                                AND e.identity IS c.identity)=1
                    THEN min(e.session_id) END
                FROM graph_claim c JOIN graph_support s ON s.claim_id=c.id
                JOIN graph_episode e ON e.id=s.episode_id
                WHERE c.layer='L2' AND c.owner IN ('AGENT','PROJECT') AND c.session_id IS NULL
                GROUP BY c.id HAVING count(e.session_id)>0 OR max(e.source_ref LIKE 'chat_message:%')=1
                """, (r,n) -> new Binding(r.getLong(1), r.getString(2)));
        var items = new MemoryItemStore(jdbc);
        var revisions = new MemoryRevisionStore(jdbc);
        // Strict mode already supplied a session, but its old deduplication key still ignored it.
        var bound = jdbc.queryForList("""
                SELECT id FROM graph_claim WHERE layer='L2' AND owner IN ('AGENT','PROJECT')
                    AND length(trim(session_id))>0 AND status IN ('active','conflicted')
                """, Long.class);
        for (long id : bound) {
            var item = items.findById(id).orElseThrow();
            String legacy = MemoryVocabulary.fingerprint(item.owner(), item.projectId(), item.agentId(),
                    item.domain(), item.scope(), item.body());
            if (!legacy.equals(item.fingerprint())) continue;
            String fingerprint = MemoryVocabulary.fingerprint(item.owner(), item.projectId(), item.agentId(),
                    item.domain(), item.scope(), item.body(), item.layer(), item.sessionId(), item.taskId());
            if (items.findByFingerprint(fingerprint).isEmpty()) {
                jdbc.update("UPDATE graph_claim SET fingerprint=? WHERE id=?", fingerprint, id);
            }
        }
        int recovered = 0;
        for (var row : rows) {
            var item = items.findById(row.id()).orElseThrow();
            String session = row.session();
            if (session != null) {
                String fingerprint = MemoryVocabulary.fingerprint(item.owner(), item.projectId(), item.agentId(),
                        item.domain(), item.scope(), item.body(), item.layer(), session, item.taskId());
                var duplicate = items.findByFingerprint(fingerprint).orElse(null);
                if (duplicate == null || duplicate.id() == row.id()) {
                    // The text and its embedding are unchanged. Preserve versions, evidence and old tombstones.
                    jdbc.update("UPDATE graph_claim SET session_id=?,fingerprint=? WHERE id=?",session,fingerprint,row.id());
                    revisions.add(row.id(),"bind_session","SYSTEM",null,null,null,
                            MemoryGraphStore.encode(Map.of("sessionId",session)), "按唯一来源会话恢复私有记忆归属");
                    recovered++;
                    continue;
                }
            }
            // Leave the original record intact. MemoryPolicy denies unbound session evidence by default.
            revisions.add(row.id(),"unresolved_session","SYSTEM",null,null,null,null,
                    "会话来源混合、缺失或冲突，不参与自动召回");
        }
        log.info("迁移 v10：恢复私有记忆会话归属 {} 条，未能唯一归属 {} 条", recovered, rows.size()-recovered);
    }
}
