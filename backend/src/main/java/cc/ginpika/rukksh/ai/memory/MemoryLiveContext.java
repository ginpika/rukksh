package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 轮内记忆一致性校验：仅在工具轮（round >= 1）复核本轮快照是否发生撤回或原位编辑。
 *
 * <p>Prefix-Stable 原则：若本轮记忆未发生任何变化，绝不改动 messages（保持 100% KV 缓存命中）；
 * 仅在确实发生编辑/撤回时精准更新 {@code <rukksh-memory>} 片段，并保留 FICTION 警告、工作集标题与
 * 项目续接预算上限。
 */
@Component
public class MemoryLiveContext {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(MemoryLiveContext.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final String START = "<rukksh-memory>";
    public static final String END = "</rukksh-memory>";
    private static final ThreadLocal<MemorySnapshot> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<MemorySnapshot> CAPTURED = new ThreadLocal<>();
    private final MemoryItemStore items;
    private final MemoryWorkStore work;
    private cc.ginpika.rukksh.project.ProjectProgressStore progress;
    @org.springframework.beans.factory.annotation.Autowired
    public void setProgress(cc.ginpika.rukksh.project.ProjectProgressStore progress) { this.progress=progress; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.ai.memory.store.MemorySnapshotStore snapshotStore;
    private cc.ginpika.rukksh.config.MemoryProps props = new cc.ginpika.rukksh.config.MemoryProps();

    public MemoryLiveContext(MemoryItemStore items, MemoryWorkStore work) {
        this.items = items; this.work = work;
    }
    @org.springframework.beans.factory.annotation.Autowired
    public void setProps(cc.ginpika.rukksh.config.MemoryProps props) { this.props = props; }
    public static void capture(MemorySnapshot snapshot) { CAPTURED.set(snapshot); }
    public static MemorySnapshot current() { return CURRENT.get(); }
    public static MemorySnapshot takeCaptured() {
        MemorySnapshot snapshot = CAPTURED.get(); CAPTURED.remove(); return snapshot;
    }
    public static MemorySnapshot begin(ArrayNode messages) {
        MemorySnapshot previous = CURRENT.get(); CURRENT.remove();
        for (var node : messages) {
            if (node instanceof ObjectNode obj && obj.has("_rukksh_memory")) {
                try {
                    CURRENT.set(JSON.treeToValue(obj.remove("_rukksh_memory"), MemorySnapshot.class));
                } catch (Exception e) { throw new IllegalStateException("记忆执行快照损坏", e); }
            }
        }
        return previous;
    }
    public static void restore(MemorySnapshot previous) {
        if (previous == null) { CURRENT.remove(); } else { CURRENT.set(previous); }
    }
    public static void clear() { CURRENT.remove(); }

    public void refresh(ArrayNode messages) {
        MemorySnapshot initial = CURRENT.get();
        MemoryExec exec = MemoryScopeCtx.get();
        if (initial == null || exec == null || messages == null) { return; }

        // O(1) 水位短路：若无工作集/项目进度依赖且全局记忆 revision 水位未动，直接零 SQL 返回（100% KV-Cache 命中）
        long latestWatermark = initial.watermark();
        if (snapshotStore != null && initial.work().isEmpty() && initial.progress().isEmpty()) {
            try {
                latestWatermark = snapshotStore.watermark();
                if (latestWatermark == initial.watermark() && latestWatermark > 0) {
                    return;
                }
            } catch (RuntimeException ignored) {
                // 回退到逐条核对
            }
        }

        int maxChars = Math.max(120, props.getBodyMaxChars());
        boolean changed = false;
        boolean anyRevoked = false;
        List<String> deltaNotes = new ArrayList<>();

        List<MemoryItemStore.ItemRow> allowed = new ArrayList<>();
        for (MemoryItemStore.ItemRow old : initial.items()) {
            if (!"directive".equals(old.scope())) {
                var live = items.visibleById(exec, old.id());
                if (live.isEmpty()) {
                    changed = true;
                    anyRevoked = true;
                } else {
                    MemoryItemStore.ItemRow current = live.get();
                    if (!Objects.equals(current.body(), old.body()) || !Objects.equals(current.title(), old.title())
                            || !Objects.equals(current.version(), old.version())) {
                        changed = true;
                        deltaNotes.add("已更新记忆：" + MemoryItemRecall.oneLine(current, maxChars));
                    }
                    allowed.add(current);
                }
            }
        }
        List<MemoryItemStore.ItemRow> liveDirectives = items.protectedVisible(exec).stream()
                .filter(it -> "directive".equals(it.scope())).toList();
        List<MemoryItemStore.ItemRow> oldDirectives = initial.items().stream()
                .filter(it -> "directive".equals(it.scope())).toList();
        if (liveDirectives.size() != oldDirectives.size()) {
            changed = true;
            if (liveDirectives.size() < oldDirectives.size()) anyRevoked = true;
            for (var d : liveDirectives) {
                if (oldDirectives.stream().noneMatch(o -> o.id() == d.id())) {
                    deltaNotes.add("新增全局规则：" + MemoryItemRecall.oneLine(d, maxChars));
                }
            }
        } else {
            for (int i = 0; i < liveDirectives.size(); i++) {
                if (!Objects.equals(liveDirectives.get(i).id(), oldDirectives.get(i).id())
                        || !Objects.equals(liveDirectives.get(i).body(), oldDirectives.get(i).body())) {
                    changed = true;
                    deltaNotes.add("已更新全局规则：" + MemoryItemRecall.oneLine(liveDirectives.get(i), maxChars));
                    break;
                }
            }
        }
        allowed.addAll(liveDirectives);

        List<MemoryWorkStore.WorkRow> liveWork = new ArrayList<>();
        for (MemoryWorkStore.WorkRow old : initial.work()) {
            var found = work.findById(old.id()).filter(w -> "open".equals(w.status())
                    && Objects.equals(w.projectId(), exec.projectId())
                    && ((w.sessionId() != null && w.sessionId().equals(exec.sessionId()))
                        || (w.taskId() != null && w.taskId().equals(exec.taskId())))
                    && (w.expiresAt() == null || w.expiresAt() > System.currentTimeMillis()));
            if (found.isEmpty()) {
                changed = true;
                anyRevoked = true;
            } else {
                if (!Objects.equals(found.get().body(), old.body())) {
                    changed = true;
                    deltaNotes.add("工作集更新：" + MemorySnapshotBuilder.workLine(found.get(), maxChars));
                }
                liveWork.add(found.get());
            }
        }

        List<cc.ginpika.rukksh.project.ProjectProgressStore.Progress> liveProgress = new ArrayList<>();
        if (progress != null) {
            int remainingProgressTokens = Math.max(0, props.getContinuationTokens());
            for (var p : initial.progress()) {
                if (Objects.equals(p.projectId(), exec.projectId()) && progress.allowed(exec, p.sourceSessionId())) {
                    var current = progress.read(p.sourceSessionId());
                    if (current == null) {
                        changed = true;
                        anyRevoked = true;
                    } else {
                        if (!Objects.equals(current.body(), p.body())) {
                            changed = true;
                            deltaNotes.add("项目续接已更新：" + p.title());
                        }
                        var bounded = boundProgress(current, remainingProgressTokens);
                        if (bounded != null) {
                            remainingProgressTokens -= (int) cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(
                                    cc.ginpika.rukksh.project.ProjectProgressStore.render(bounded));
                            liveProgress.add(bounded);
                        }
                    }
                } else {
                    changed = true;
                    anyRevoked = true;
                }
            }
        }

        if (!changed) {
            return; // 零变更：不动 messages，保持 100% KV 缓存命中。
        }

        // Prefix-Stable 原则：若仅发生新增/修订（无撤回需要抹除旧正文），且已经进入工具轮尾部，优先以 Delta 尾部追加保缓存；
        // 若存在条目被显式撤回/遗忘（anyRevoked），则原地净化旧块确保被遗忘内容彻底从模型视野消失。
        if (!anyRevoked && !deltaNotes.isEmpty() && messages.size() >= 3) {
            String delta = "<context-reminder source=\"memory_delta\" trust=\"data\">\n"
                    + "【本轮记忆增量变更】以以下最新内容为准：\n" + String.join("\n", deltaNotes) + "\n</context-reminder>";
            messages.addObject().put("role", "user").put("content", delta);
            CURRENT.set(new MemorySnapshot(initial.turnId(), exec, latestWatermark,
                    allowed, liveWork, System.currentTimeMillis(), initial.ttlMs(), liveProgress));
            return;
        }

        StringBuilder text = new StringBuilder();
        java.util.Set<Long> included = new java.util.HashSet<>();
        allowed.sort(java.util.Comparator.comparing((MemoryItemStore.ItemRow it) -> !"directive".equals(it.scope())));
        int totalBudget = props.getBudget().getTotal();
        int usedTokens = 0;
        for (var it : allowed) {
            String line = MemoryItemRecall.oneLine(it, maxChars);
            int lineTokens = (int) cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(line);
            if (included.add(it.id()) && usedTokens + lineTokens <= totalBudget) {
                text.append(line).append('\n');
                usedTokens += lineTokens;
            }
        }
        if (!liveWork.isEmpty()) {
            text.append("【本会话工作集 · L3】\n");
            for (var w : liveWork) {
                String line = MemorySnapshotBuilder.workLine(w, maxChars);
                int lineTokens = (int) cc.ginpika.rukksh.stats.TokenUsageService.estimateTokens(line);
                if (usedTokens + lineTokens <= totalBudget) {
                    text.append(line).append('\n');
                    usedTokens += lineTokens;
                }
            }
        }
        for (var p : liveProgress) {
            text.append('\n').append(cc.ginpika.rukksh.project.ProjectProgressStore.render(p)).append('\n');
        }
        String fictionWarning = exec.identityOrInferred() == MemoryIdentity.FICTION
                ? "（注意：本会话是创作/角色扮演上下文；以下「用户画像」是真实用户信息，勿混入剧情设定）\n"
                : "";
        String rendered = START + "\n当前可用记忆（含实时权限与指令校验）：\n" + fictionWarning
                + text.toString().stripTrailing() + "\n" + END;

        // 优先从尾部查找（动态 <context-reminder> 位置），同时兼容旧测试里的 system 位置
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (!(messages.get(i) instanceof ObjectNode m)) { continue; }
            String content = m.path("content").asText("");
            int start = content.indexOf(START), end = content.indexOf(END);
            if (start >= 0 && end >= start) {
                m.put("content", content.substring(0, start) + rendered + content.substring(end + END.length()));
                CURRENT.set(new MemorySnapshot(initial.turnId(), exec, latestWatermark,
                        allowed, liveWork, System.currentTimeMillis(), initial.ttlMs(), liveProgress));
                return;
            }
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
