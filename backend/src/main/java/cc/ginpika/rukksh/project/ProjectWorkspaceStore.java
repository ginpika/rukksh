package cc.ginpika.rukksh.project;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Explicit association with an existing, validated workspace project; never infer one by name or recency. */
@Repository
public class ProjectWorkspaceStore {
    public record Binding(String projectId, String repositoryId) {}
    public record Scope(boolean constrained, String projectId, String repositoryId) {}
    private final JdbcTemplate jdbc;
    public ProjectWorkspaceStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public List<Binding> list() {
        return jdbc.query("SELECT project_id,repository_id FROM project_workspace", (r,n) -> new Binding(r.getString(1),r.getString(2)));
    }
    /** One repository can serve multiple board projects. A project chat only sees its own binding. */
    public List<Binding> visibleBindings(String owner, String project) {
        return jdbc.query("""
                SELECT w.project_id, w.repository_id FROM project_workspace w
                JOIN project p ON p.id=w.project_id
                JOIN coding_repository r ON r.id=w.repository_id
                WHERE r.owner_id=? AND (p.user_id IS NULL OR p.user_id=?)
                  AND (? IS NULL OR w.project_id=?)
                ORDER BY w.project_id
                """, (r,n) -> new Binding(r.getString(1),r.getString(2)), owner, owner, project, project);
    }

    public Optional<Binding> find(String project) {
        return jdbc.query("SELECT project_id,repository_id FROM project_workspace WHERE project_id=?",
                (r, n) -> new Binding(r.getString(1), r.getString(2)), project).stream().findFirst();
    }
    public void bind(String project, String repository) {
        jdbc.update("INSERT INTO project_workspace(project_id,repository_id) VALUES(?,?) ON CONFLICT(project_id) DO UPDATE SET repository_id=excluded.repository_id", project, repository);
    }
    public boolean matchesChat(String session, String agent, String repository) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM hub_session h
                    LEFT JOIN project_workspace w ON w.project_id=h.project_id
                    WHERE h.id=? AND h.mode='ai' AND COALESCE(h.memory_off,0)=0
                    AND COALESCE(NULLIF(h.agent_id,''),'builtin')=?
                    AND (NULLIF(h.project_id,'') IS NULL OR w.repository_id=?))
                """, Boolean.class, session, agent, repository));
    }

    public Scope scope(String session) {
        if (session == null || session.isBlank()) {
            return new Scope(false, null, null);
        }
        return jdbc.query("SELECT s.project_id, w.repository_id "
                        + "FROM hub_session s LEFT JOIN project_workspace w ON w.project_id = s.project_id WHERE s.id = ?",
                (r, n) -> {
                    String projectId = r.getString(1);
                    boolean constrained = projectId != null && !projectId.isBlank();
                    return new Scope(constrained, projectId, r.getString(2));
                }, session)
                .stream().findFirst().orElse(new Scope(false, null, null));
    }
}
