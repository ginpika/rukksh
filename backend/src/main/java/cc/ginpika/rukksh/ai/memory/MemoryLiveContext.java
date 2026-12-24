package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 发送前复核已入选记忆，更新服务端所有记忆片段。新召回在下一轮对话装配时发生。
 */
@Component
public class MemoryLiveContext {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final String START = "<rukksh-memory>";
    public static final String END = "</rukksh-memory>";
    public static final String SNAPSHOT = "_rukksh_memory";
    public static final String SLOT = "_rukksh_memory_slot";
    public static final String DIRECTIVES = "memory_directives";
    public static final String EVIDENCE = "memory";
    public static final String GROUP = "group_memory";
    private static final String EMBEDDED = "embedded";
    private static final ThreadLocal<MemorySnapshot> CURRENT = new ThreadLocal<>();
    private final MemoryItemStore items;
    private final MemoryWorkStore work;
    private ProjectProgressStore progress;
    @org.springframework.beans.factory.annotation.Autowired
    public void setProgress(ProjectProgressStore progress) { this.progress = progress; }
    private MemoryProps props = new MemoryProps();

    public MemoryLiveContext(MemoryItemStore items, MemoryWorkStore work) {
        this.items = items; this.work = work;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void setProps(MemoryProps props) { this.props = props; }
    public static MemorySnapshot current() { return CURRENT.get(); }

    public static void attach(ObjectNode message, MemorySnapshot snapshot) {
        message.set(SNAPSHOT, JSON.valueToTree(snapshot));
    }
    public static MemorySnapshot begin(ArrayNode messages) {
        MemorySnapshot previous = CURRENT.get();
        MemorySnapshot incoming = null;
        for (var node : messages) {
            if (node instanceof ObjectNode obj && obj.has(SNAPSHOT)) {
                try {
                    incoming = JSON.treeToValue(obj.remove(SNAPSHOT), MemorySnapshot.class);
                    if (!obj.has(SLOT)) { obj.put(SLOT, EMBEDDED); }
                } catch (Exception e) { throw new IllegalStateException("记忆执行快照损坏", e); }
            }
        }
        restore(incoming);
        return previous;
    }
    public static void restore(MemorySnapshot previous) {
        if (previous == null) { CURRENT.remove(); } else { CURRENT.set(previous); }
    }
    public static void clear() { CURRENT.remove(); }

    public static ObjectNode chatReminder(String slot, MemorySnapshot snapshot, int maxChars) {
        return JsonNodeFactory.instance.objectNode().put("role", "user").put(SLOT, slot)
                .put("content", renderReminder(slot, snapshot, maxChars));
    }

    private static String renderReminder(String slot, MemorySnapshot snapshot, int maxChars) {
        boolean directives = DIRECTIVES.equals(slot);
        String body;
        if (directives) {
            body = snapshot.items().stream().filter(MemoryLiveContext::directive)
                    .map(it -> MemoryItemRecall.oneLine(it, maxChars)).collect(Collectors.joining("\n"));
            if (!body.isBlank()) {
                body = "【用户全局规则与指令】以下规则持续生效，回复时请优先遵守：\n" + body;
            }
        } else {
            body = renderEvidence(snapshot, maxChars, GROUP.equals(slot));
            if (!body.isBlank()) {
                body = START + "\n【相关记忆】按这次提问在当前作用域内召回的记忆条目（用户画像 / 项目 / 我的经验 / 本会话 / 共享）：\n"
                        + fictionWarning(snapshot.exec()) + body + "\n" + END;
            }
        }
        if (body.isBlank()) { return ""; }
        String trust = directives ? "authoritative_state" : "data";
        return "<context-reminder source=\"" + slot + "\" trust=\"" + trust + "\">\n"
                + body + "\n</context-reminder>";
    }

    public static String renderEvidence(MemorySnapshot snapshot, int maxChars, boolean includeDirectives) {
        boolean profile = UserProfileSnapshot.enabled(snapshot.exec());
        StringBuilder body = new StringBuilder(profile ? UserProfileSnapshot.render(snapshot.items(), maxChars) : "");
        String other = snapshot.items().stream()
                .filter(it -> !profile || !UserProfileSnapshot.profile(it))
                .filter(it -> includeDirectives || !directive(it))
                .map(it -> MemoryItemRecall.oneLine(it, maxChars)).collect(Collectors.joining("\n"));
        if (!other.isBlank()) {
            if (!body.isEmpty()) body.append("\n【其他相关记忆】\n");
            body.append(other);
        }
        if (!snapshot.work().isEmpty()) {
            if (!body.isEmpty()) { body.append('\n'); }
            body.append("【本会话工作集 · L3】\n");
            for (var row : snapshot.work()) {
                body.append(MemorySnapshotBuilder.workLine(row, maxChars)).append('\n');
            }
        }
        for (var row : snapshot.progress()) {
            body.append('\n').append(ProjectProgressStore.render(row)).append('\n');
        }
        return body.toString().stripTrailing();
    }

    private static boolean directive(MemoryItemStore.ItemRow item) {
        return item.isConfirmedDirective();
    }

    private static String fictionWarning(MemoryExec exec) {
        return exec != null && exec.identityOrInferred() == MemoryIdentity.FICTION
                ? "（注意：本会话是创作/角色扮演上下文；以下「用户画像」是真实用户信息，勿混入剧情设定）\n"
                : "";
    }

    public void refresh(ArrayNode messages) {
        // 保留本轮初始引用。临时预算不足或关停后，下次尝试仍须重新核验，不能复用正文。
        MemorySnapshot initial = CURRENT.get();
        MemoryExec exec = MemoryScopeCtx.get();
        if (initial == null || exec == null || messages == null) { return; }

        int maxChars = Math.max(120, props.getBodyMaxChars());
        var refreshed = revalidate(initial, exec);
        for (JsonNode message : messages) {
            if (!(message instanceof ObjectNode node)) { continue; }
            String slot = node.path(SLOT).asText();
            if (DIRECTIVES.equals(slot) || EVIDENCE.equals(slot) || GROUP.equals(slot)) {
                node.put("content", renderReminder(slot, refreshed, maxChars));
            } else if (EMBEDDED.equals(slot)) {
                replaceEmbedded(node, refreshed, maxChars);
            }
        }
    }

    /** Reuse the initial candidate set and re-read its current authorized rows without another model lookup. */
    public MemorySnapshot revalidate(MemorySnapshot initial, MemoryExec exec) {
        var budget = new MemoryBudget(props);
        // memory_revision 不覆盖共享撤销和工作项归档。逐次复核已选 ID，避免重试发送失效正文。
        List<MemoryItemStore.ItemRow> allowed = new ArrayList<>();
        List<MemoryWorkStore.WorkRow> liveWork = new ArrayList<>();
        List<ProjectProgressStore.Progress> liveProgress = new ArrayList<>();
        if (props.isEnabled()) {
            var added = new HashSet<Long>();
            for (var old : initial.items()) {
                var current = currentVersion(exec, old);
                if (current == null || !added.add(current.id())) continue;
                if (UserProfileSnapshot.enabled(exec) && UserProfileSnapshot.profile(current)) {
                    if (UserProfileSnapshot.eligible(exec, current) && budget.acceptProfile(current)) allowed.add(current);
                } else if (budget.accept(current)) allowed.add(current);
            }
            for (var old : initial.work()) {
                var current = work.findById(old.id()).filter(w -> "open".equals(w.status())
                        && w.inScope(exec)
                        && (w.expiresAt() == null || w.expiresAt() > System.currentTimeMillis())).orElse(null);
                if (current != null && budget.accept(current)) liveWork.add(current);
            }
            if (progress != null && props.getContinuationTokens() > 0) {
                var pins = initial.progress().stream().filter(ProjectProgressStore.Progress::reference)
                        .flatMap(p -> p.messageIds().stream()).collect(Collectors.toSet());
                if (!pins.isEmpty()) {
                    for (var current : progress.references(exec)) {
                        if (!pins.contains(current.messageIds().getFirst())) continue;
                        var bounded = budget.fit(current);
                        if (bounded != null) liveProgress.add(bounded);
                    }
                }
                for (var old : initial.progress()) {
                    if (old.reference()) continue;
                    if (!Objects.equals(old.projectId(), exec.projectId())
                            || !progress.allowed(exec, old.sourceSessionId())) { continue; }
                    var bounded = budget.fit(progress.read(exec, old.sourceSessionId()));
                    if (bounded != null) liveProgress.add(bounded);
                }
            }
        }
        return new MemorySnapshot(initial.turnId(), exec, initial.watermark(),
                allowed, liveWork, initial.builtAt(), initial.ttlMs(), liveProgress);
    }

    private MemoryItemStore.ItemRow currentVersion(MemoryExec exec, MemoryItemStore.ItemRow original) {
        var visited = new HashSet<Long>();
        Long id = original.id();
        while (id != null && visited.add(id)) {
            var visible = items.visibleById(exec, id).orElse(null);
            if (visible != null) {
                return sameMemoryScope(original, visible) && directive(original) == directive(visible) ? visible : null;
            }
            var stale = items.findById(id).orElse(null);
            if (stale == null || !"superseded".equals(stale.status()) || !sameMemoryScope(original, stale)) {
                return null;
            }
            id = stale.supersededBy();
        }
        return null;
    }

    private static boolean sameMemoryScope(MemoryItemStore.ItemRow first, MemoryItemStore.ItemRow second) {
        return Objects.equals(first.scope(), second.scope()) && Objects.equals(first.owner(), second.owner())
                && Objects.equals(first.domain(), second.domain()) && Objects.equals(first.layer(), second.layer())
                && Objects.equals(first.identity(), second.identity()) && Objects.equals(first.userId(), second.userId())
                && Objects.equals(first.agentId(), second.agentId()) && Objects.equals(first.projectId(), second.projectId())
                && Objects.equals(first.sessionId(), second.sessionId()) && Objects.equals(first.taskId(), second.taskId());
    }

    /** Older assembled contexts embed the memory within a larger reminder; preserve existing surface header & collapse when empty. */
    private static void replaceEmbedded(ObjectNode message, MemorySnapshot snapshot, int maxChars) {
        String content = message.path("content").asText("");
        int start = content.indexOf(START);
        int end = content.lastIndexOf(END);
        if (start >= 0 && end >= start) {
            String body = renderEvidence(snapshot, maxChars, true);
            String before = content.substring(0, start);
            String after = content.substring(end + END.length());
            if (body.isBlank()) {
                // 保留紧凑空标记 <rukksh-memory></rukksh-memory>，确保同轮重试预算恢复时仍可重新回填
                message.put("content", before + START + END + after);
                return;
            }
            String existingInner = content.substring(start + START.length(), end).stripLeading();
            String headerLine = "";
            int nl = existingInner.indexOf('\n');
            if (existingInner.startsWith("【") && nl > 0) {
                headerLine = existingInner.substring(0, nl + 1);
            }
            String updated = START + "\n" + headerLine + fictionWarning(snapshot.exec()) + body + "\n" + END;
            message.put("content", before + updated + after);
        }
    }
}
