package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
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
    private static final String EMBEDDED = "embedded";
    private static final ThreadLocal<MemorySnapshot> CURRENT = new ThreadLocal<>();
    private final MemoryItemStore items;
    private final MemoryWorkStore work;
    private cc.ginpika.rukksh.project.ProjectProgressStore progress;
    @org.springframework.beans.factory.annotation.Autowired
    public void setProgress(cc.ginpika.rukksh.project.ProjectProgressStore progress) { this.progress=progress; }
    private cc.ginpika.rukksh.config.MemoryProps props = new cc.ginpika.rukksh.config.MemoryProps();

    public MemoryLiveContext(MemoryItemStore items, MemoryWorkStore work) {
        this.items = items; this.work = work;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void setProps(cc.ginpika.rukksh.config.MemoryProps props) { this.props = props; }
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
            body = renderEvidence(snapshot, maxChars, false);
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
        StringBuilder body = new StringBuilder(snapshot.items().stream()
                .filter(it -> includeDirectives || !directive(it))
                .map(it -> MemoryItemRecall.oneLine(it, maxChars)).collect(Collectors.joining("\n")));
        if (!snapshot.work().isEmpty()) {
            if (!body.isEmpty()) { body.append('\n'); }
            body.append("【本会话工作集 · L3】\n");
            for (var row : snapshot.work()) {
                body.append(MemorySnapshotBuilder.workLine(row, maxChars)).append('\n');
            }
        }
        for (var row : snapshot.progress()) {
            body.append('\n').append(cc.ginpika.rukksh.project.ProjectProgressStore.render(row)).append('\n');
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
        MemorySnapshot initial = CURRENT.get();
        MemoryExec exec = MemoryScopeCtx.get();
        if (initial == null || exec == null || messages == null) { return; }

        int maxChars = Math.max(120, props.getBodyMaxChars());
        var refreshed = revalidate(initial, exec);
        for (JsonNode message : messages) {
            if (!(message instanceof ObjectNode node)) { continue; }
            String slot = node.path(SLOT).asText();
            if (DIRECTIVES.equals(slot) || EVIDENCE.equals(slot)) {
                node.put("content", renderReminder(slot, refreshed, maxChars));
            } else if (EMBEDDED.equals(slot)) {
                replaceEmbedded(node, refreshed, maxChars);
            }
        }
        CURRENT.set(refreshed);
    }

    /** Reuse the initial candidate set and re-read its current authorized rows without another model lookup. */
    public MemorySnapshot revalidate(MemorySnapshot initial, MemoryExec exec) {
        int maxChars = Math.max(120, props.getBodyMaxChars());
        int remaining = Math.max(0, props.getBudget().getTotal());
        List<MemoryItemStore.ItemRow> allowed = new ArrayList<>();
        List<MemoryWorkStore.WorkRow> liveWork = new ArrayList<>();
        List<cc.ginpika.rukksh.project.ProjectProgressStore.Progress> liveProgress = new ArrayList<>();
        if (props.isEnabled()) {
            var added = new java.util.HashSet<Long>();
            for (var old : initial.items()) {
                var current = currentVersion(exec, old);
                if (current != null && added.add(current.id())) {
                    int cost = tokens(MemoryItemRecall.oneLine(current, maxChars));
                    if (cost <= remaining) {
                        allowed.add(current);
                        remaining -= cost;
                    }
                }
            }
            for (var old : initial.work()) {
                var current = work.findById(old.id()).filter(w -> "open".equals(w.status())
                        && Objects.equals(w.projectId(), exec.projectId())
                        && ((w.sessionId() != null && w.sessionId().equals(exec.sessionId()))
                            || (w.taskId() != null && w.taskId().equals(exec.taskId())))
                        && (w.expiresAt() == null || w.expiresAt() > System.currentTimeMillis())).orElse(null);
                if (current != null) {
                    int cost = tokens(MemorySnapshotBuilder.workLine(current, maxChars));
                    if (cost <= remaining) {
                        liveWork.add(current);
                        remaining -= cost;
                    }
                }
            }
            if (progress != null) {
                int progressBudget = Math.max(0, props.getContinuationTokens());
                for (var old : initial.progress()) {
                    if (!Objects.equals(old.projectId(), exec.projectId())
                            || !progress.allowed(exec, old.sourceSessionId())) { continue; }
                    var current = progress.read(old.sourceSessionId());
                    var bounded = current == null ? null : boundProgress(current, progressBudget);
                    if (bounded != null) {
                        liveProgress.add(bounded);
                        progressBudget -= tokens(cc.ginpika.rukksh.project.ProjectProgressStore.render(bounded));
                    }
                }
            }
        }
        return new MemorySnapshot(initial.turnId(), exec, initial.watermark(),
                allowed, liveWork, initial.builtAt(), initial.ttlMs(), liveProgress);
    }

    private MemoryItemStore.ItemRow currentVersion(MemoryExec exec, MemoryItemStore.ItemRow original) {
        var visited = new java.util.HashSet<Long>();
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

    private static int tokens(String text) {
        return (int) cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(text);
    }

    /** Older assembled contexts embed the memory within a larger reminder. */
    private static void replaceEmbedded(ObjectNode message, MemorySnapshot snapshot, int maxChars) {
        String content = message.path("content").asText("");
        int start = content.indexOf(START);
        int end = content.lastIndexOf(END);
        if (start >= 0 && end >= start) {
            String body = renderEvidence(snapshot, maxChars, true);
            String updated = START + "\n" + fictionWarning(snapshot.exec()) + body + "\n" + END;
            message.put("content", content.substring(0, start) + updated + content.substring(end + END.length()));
        }
    }

    private static cc.ginpika.rukksh.project.ProjectProgressStore.Progress boundProgress(
            cc.ginpika.rukksh.project.ProjectProgressStore.Progress p, int remaining) {
        if (remaining <= 0) return null;
        String body = p.body() == null ? "" : p.body();
        var kept = p;
        while (cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(
                cc.ginpika.rukksh.project.ProjectProgressStore.render(kept)) > remaining && body.length() > 160) {
            int length = Math.max(100, body.length() * 3 / 4);
            body = body.substring(0, Math.min(100, length / 3))
                    + "\n[…续接摘录省略…]\n"
                    + body.substring(body.length() - (length - Math.min(100, length / 3)));
            kept = new cc.ginpika.rukksh.project.ProjectProgressStore.Progress(
                    p.sourceSessionId(), p.title(), p.projectId(), p.agentId(), p.messageIds(), body, p.observedAt());
        }
        return cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(
                cc.ginpika.rukksh.project.ProjectProgressStore.render(kept)) <= remaining ? kept : null;
    }
}
