package cc.ginpika.rukksh.agent.work;

import cc.ginpika.rukksh.project.ProjectKnowledgeStore;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.todo.TodoService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Only the explicitly delegated project's materials, never ambient conversation or global memories. */
@Component
public class WorkContext {
    private final ProjectStore projects;
    private final ProjectKnowledgeStore documents;
    private final TodoService todos;
    private final ObjectMapper json;

    public WorkContext(ProjectStore projects, ProjectKnowledgeStore documents, TodoService todos, ObjectMapper json) {
        this.projects = projects;
        this.documents = documents;
        this.todos = todos;
        this.json = json;
    }

    record Snapshot(Map<String,String> sources, String digest, boolean narrative) {}

    Snapshot read(String owner, Work.Goal goal) {
        var project = projects.findVisible(goal.projectId(), owner).orElseThrow(() -> DomainException.notFound("项目不可用"));
        var sources = new LinkedHashMap<String,String>();
        sources.put("目标", goal.objective());
        sources.put("项目", project.name() + "\n" + clip(project.note(), 2000));
        for (var d : documents.list(project.id(), null, false, 0, 6).items()) {
            var doc = documents.read(project.id(), d.key(), d.version());
            sources.put("文档/" + d.key() + "/v" + d.version(), doc.title() + "\n" + clip(doc.content(), 1800));
        }
        for (var t : todos.projectSources(owner, project.id(), goal.id())) {
            sources.put("待办/" + t.id() + "/v" + t.version(), t.state() + " " + t.title());
        }
        try {
            var bytes = json.valueToTree(sources).toString().getBytes(StandardCharsets.UTF_8);
            return new Snapshot(sources, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), project.narrative());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static String clip(String value, int max) {
        return value == null ? "" : value.substring(0, Math.min(value.length(), max));
    }
}
