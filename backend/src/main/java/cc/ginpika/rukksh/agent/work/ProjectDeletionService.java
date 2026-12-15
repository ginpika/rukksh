package cc.ginpika.rukksh.agent.work;

import cc.ginpika.rukksh.agent.chat.ProjectWorkflowService;
import cc.ginpika.rukksh.agent.group.GroupChatService;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Remove the project and its bindings together. Personal tasks and chat history survive. */
@Service
public class ProjectDeletionService {
    private final ProjectStore projects;
    private final ProjectWorkflowService workflows;
    private final GroupChatService groups;
    private final WorkService work;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public ProjectDeletionService(ProjectStore projects, ProjectWorkflowService workflows, GroupChatService groups,
                                  WorkService work, JdbcTemplate db, TransactionTemplate tx) {
        this.projects = projects;
        this.workflows = workflows;
        this.groups = groups;
        this.work = work;
        this.db = db;
        this.tx = tx;
    }

    public int delete(String id, String owner) {
        var detached = tx.execute(status -> {
            // Acquire SQLite's writer lock before checking active jobs. A conflict rolls back the cascades.
            if (projects.deleteVisible(id, owner) == 0) {
                if (projects.findById(id).isPresent()) throw DomainException.forbidden("无权删除该项目");
                return null;
            }
            work.endProject(id);
            var sessions = db.queryForList("SELECT id FROM hub_session WHERE project_id=?", String.class, id);
            for (String session : sessions) {
                if (groups.isRunning(session)) throw DomainException.conflict("关联群聊正在更新，请稍后重试");
                workflows.bind(session, null);
            }
            return sessions;
        });
        if (detached == null) return 0;
        detached.forEach(work::refreshChannel);
        return 1;
    }
}
