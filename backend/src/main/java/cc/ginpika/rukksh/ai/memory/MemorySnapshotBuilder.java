package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemorySnapshotStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import cc.ginpika.rukksh.project.ProjectProgressStore.Progress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 快照构建器（memory-v6 §4.3 / §5 · 大纲点名的 {@code MemorySnapshotBuilder}）：把「本轮该看见什么」
 * 变成一份只读切片——长期记忆条目（按层分桶）+ 本会话工作集（L3）。
 *
 * <p>顺序即标准：**先作用域收窄 → 再相关性打分 → 再 token 预算填充**（§6.1 按需读取）。
 * <ul>
 *   <li>受保护条目（pinned / 正式画像 / `open_issue` / 全局规则 `directive`）**优先注入但受总预算约束**——
 *       这正是「全局规则实时生效」的机制：每轮重新读、恒定注入（I10、T24）；</li>
 *   <li>预算**按层分桶**（L1 共享 / L2 私有 / L3 任务 / L4 发布 / episode），替代 v5 的按 scope 分桶；</li>
 *   <li>工作集走 L3 的 task 桶——工作状态与长期记忆分表，但在同一份快照里呈现；</li>
 *   <li>命中结果落 {@code memory_snapshot} 引用，可回放「这一轮模型看见了什么」（I12、T17）。</li>
 * </ul>
 *
 * <p>召回失败**不抛错**：降级为「本轮不注入记忆」，绝不打断对话主流程。
 */
@Component
public class MemorySnapshotBuilder {

    private static final Logger log = LoggerFactory.getLogger(MemorySnapshotBuilder.class);

    private final MemoryItemRecall recall;
    private final MemorySnapshotStore snapshots;
    private final WorkingSetService workingSet;
    private final MemoryProps props;
    private ProjectProgressStore progress;
    @org.springframework.beans.factory.annotation.Autowired
    public void setProgress(ProjectProgressStore progress) { this.progress = progress; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryItemStore itemStore;

    public MemorySnapshotBuilder(MemoryItemRecall recall, MemorySnapshotStore snapshots,
                                 WorkingSetService workingSet, MemoryProps props) {
        this.recall = recall;
        this.snapshots = snapshots;
        this.workingSet = workingSet;
        this.props = props;
    }

    /**
     * 构建本轮快照。
     *
     * @param exec   本轮作用域（null → 退化为「只读正式画像」）
     * @param query  本轮输入（相关性依据；空则只出受保护条目 + 工作集）
     * @param turnId 本轮唯一 id（回放键；空则只构建不落回放记录）
     */
    public MemorySnapshot build(MemoryExec exec, String query, String turnId) {
        return build(exec, query, turnId, false);
    }

    /**
     * 构建本轮快照；{@code dryRun=true}（供上下文预览）只做只读装配，不落 {@code memory_snapshot}。
     */
    public MemorySnapshot build(MemoryExec exec, String query, String turnId, boolean dryRun) {
        MemoryExec scope = ScopeGuard.resolveRead(exec);
        long watermark = safeWatermark();
        if (!dryRun) {
            MemoryMetrics.snapshotBuilt();
        }
        var budgets = new MemoryBudget(props);
        var items = items(scope, query, budgets);
        var open = workingSet.open(scope, 50);
        var work = new ArrayList<MemoryWorkStore.WorkRow>();
        for (var row : open) if (budgets.accept(row)) work.add(row);
        MemoryMetrics.budgetEvicted(open.size() - work.size());
        List<Progress> continuation = new ArrayList<>();
        if (progress != null && props.isEnabled() && props.getContinuationTokens() > 0) {
            for (var row : progress.references(scope)) {
                var excerpt = budgets.fit(row);
                if (excerpt != null) continuation.add(excerpt);
            }
            for (var row : progress.visible(scope)) {
                var excerpt = budgets.fit(row);
                if (excerpt != null) continuation.add(excerpt);
            }
        }
        MemorySnapshot snapshot = new MemorySnapshot(turnId, scope, watermark, items, work,
                System.currentTimeMillis(), props.getSnapshot().getTtlMs(), continuation);
        if (!dryRun && props.getSnapshot().isReplay() && turnId != null && !turnId.isBlank()) {
            try {
                snapshots.save(snapshot, budgets.used());
                MemoryMetrics.snapshotSaved();
            } catch (RuntimeException e) {
                /* 回放是审计能力，写不进去不能影响注入 */
                log.warn("快照回放记录写入失败（忽略）：{}", e.getMessage());
            }
        }
        // Memory v7：真实对话轮记录召回命中热度（不碰 version 也不刷 watermark，零 KV-Cache 副作用）
        if (!dryRun && itemStore != null && !items.isEmpty()) {
            try {
                itemStore.touchAccess(snapshot.itemIds());
            } catch (RuntimeException e) {
                log.debug("记录记忆访问热度失败（忽略）：{}", e.getMessage());
            }
        }
        return snapshot;
    }

    private List<MemoryItemStore.ItemRow> items(MemoryExec scope, String query, MemoryBudget budget) {
        int limit = Math.max(1, props.getSnapshot().getCandidateLimit());
        List<MemoryItemStore.ItemRow> candidates;
        try {
            candidates = query == null || query.isBlank()
                    ? recall.visible(scope, limit).stream().filter(MemoryItemStore.ItemRow::alwaysRecall).toList()
                    : recall.recall(scope, query, null, limit).stream().map(MemoryItemRecall.Hit::item).toList();
        } catch (RuntimeException e) {
            log.warn("相关记忆召回失败，仍尝试加载用户画像：{}", e.getMessage());
            candidates = List.of();
        }
        // 稳定排序只区分强制优先级。普通条目保留召回顺序，精排分与未精排的融合分不能直接比较。
        boolean profile = UserProfileSnapshot.enabled(scope) && itemStore != null && props.isEnabled();
        var ordered = new ArrayList<MemoryItemStore.ItemRow>();
        if (profile) {
            try {
                itemStore.activeProfiles(scope).stream().filter(it -> UserProfileSnapshot.eligible(scope, it))
                        .sorted(UserProfileSnapshot.ORDER).forEach(ordered::add);
            } catch (RuntimeException e) {
                log.warn("用户画像读取失败，跳过本轮画像：{}", e.getMessage());
            }
        }
        for (var item : candidates) {
            if (!profile || !UserProfileSnapshot.profile(item)) ordered.add(item);
        }
        ordered.sort(Comparator.comparingInt(MemorySnapshotBuilder::priority));
        var selected = new ArrayList<MemoryItemStore.ItemRow>();
        for (var item : ordered) {
            if (profile && UserProfileSnapshot.profile(item) ? budget.acceptProfile(item) : budget.accept(item)) {
                selected.add(item);
            }
        }
        MemoryMetrics.budgetEvicted(ordered.size() - selected.size());
        return selected;
    }

    private static int priority(MemoryItemStore.ItemRow item) {
        if (item.isConfirmedDirective()) return 0;
        if (item.pinned() || MemoryVocabulary.RETENTION_PINNED.equals(item.retention())) return 1;
        if (UserProfileSnapshot.profile(item)) return 2;
        if (!item.alwaysRecall()) return 4;
        return MemoryVocabulary.OWNER_USER.equals(item.owner()) ? 2 : 3;
    }

    /** 工作项渲染成一行（注入与 token 估算共用；注入侧也用它，故为 public） */
    public static String workLine(MemoryWorkStore.WorkRow w, int maxChars) {
        String body = w.body() == null ? "" : w.body().trim();
        if (maxChars > 0 && body.length() > maxChars) {
            body = body.substring(0, maxChars) + "…";
        }
        return "- 【" + kindLabel(w.kind()) + "】"
                + (w.title() == null || w.title().isBlank() ? "" : w.title().trim() + "：") + body;
    }

    /** 工作项类型 → 人话标签 */
    static String kindLabel(String kind) {
        return switch (kind == null ? "" : kind) {
            case MemoryWorkStore.RECENT_INPUT -> "先前用户输入摘录，仅供参考";
            case WorkingSetService.KIND_PROGRESS -> "进度";
            case WorkingSetService.KIND_TEMP_CONCLUSION -> "临时结论";
            case WorkingSetService.KIND_TOOL_RESULT -> "工具结果";
            case WorkingSetService.KIND_DECISION -> "在途决策";
            default -> kind == null || kind.isBlank() ? "工作" : kind;
        };
    }

    private long safeWatermark() {
        try {
            return snapshots.watermark();
        } catch (RuntimeException e) {
            return 0L;
        }
    }
}
