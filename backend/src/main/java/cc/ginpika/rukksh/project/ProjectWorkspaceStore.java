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
    public Optional<Binding> find(String project) {
        return jdbc.query("SELECT project_id,repository_id FROM project_workspace WHERE project_id=?",
                (r, n) -> new Binding(r.getString(1), r.getString(2)), project).stream().findFirst();
    }
    public void bind(String project, String repository) {
        jdbc.update("INSERT INTO project_workspace(project_id,repository_id) VALUES(?,?) ON CONFLICT(project_id) DO UPDATE SET repository_id=excluded.repository_id", project, repository);
    }
    public Scope scope(String session) {
        if (session == null || session.isBlank()) {
            return new Scope(false, null, null);
        }
        return jdbc.query("SELECT s.mode, s.project_id, w.repository_id "
                        + "FROM hub_session s LEFT JOIN project_workspace w ON w.project_id = s.project_id WHERE s.id = ?",
                (r, n) -> {
                    String mode = r.getString(1);
                    String projectId = r.getString(2);
                    boolean constrained = ("group".equals(mode) || "multi-agent".equals(mode))
                            && projectId != null && !projectId.isBlank();
                    return new Scope(constrained, projectId, r.getString(3));
                }, session)
                .stream().findFirst().orElse(new Scope(false, null, null));
    }
}
