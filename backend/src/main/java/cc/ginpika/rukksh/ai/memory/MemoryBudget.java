package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore.ItemRow;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore.WorkRow;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import cc.ginpika.rukksh.project.ProjectProgressStore.Progress;
import cc.ginpika.rukksh.stats.TokenUsageService;
import java.util.EnumMap;
import java.util.EnumSet;

/** 每次装配或复核独立计费。一个条目必须同时满足总额和对应分桶，失败不扣额度。 */
final class MemoryBudget {
    private enum Bucket { SHARED, AGENT, TASK, PUBLISH, EPISODE, PROFILE, ISSUE, CORE, RECENT, PROFILE_TOTAL }
    private static final int CORE_LIMIT = 1000;
    private static final int RECENT_LIMIT = 400;
    private final int profileLimit;

    private final EnumMap<Bucket, Integer> left = new EnumMap<>(Bucket.class);
    private final int maxChars;
    private final int total;
    private int remainingItems;
    private int remaining;
    private int progressLeft;
    private int progressUsed;

    MemoryBudget(MemoryProps props) {
        var b = props.getBudget();
        total = remaining = b.getTotal();
        remainingItems = props.getTopK();
        maxChars = Math.max(120, props.getBodyMaxChars());
        progressLeft = props.getContinuationTokens();
        left.put(Bucket.SHARED, b.getShared());
        left.put(Bucket.AGENT, b.getAgent());
        left.put(Bucket.TASK, b.getTask());
        left.put(Bucket.PUBLISH, b.getPublish());
        left.put(Bucket.EPISODE, b.getEpisode());
        left.put(Bucket.PROFILE, Math.max(320, total * 35 / 100));
        left.put(Bucket.ISSUE, Math.max(200, total * 30 / 100));
        // 画像不消耗普通相关召回的 topK，仍给工作集和相关记忆留出至少四分之一。
        profileLimit = (int) (total * 3L / 4);
        left.put(Bucket.CORE, CORE_LIMIT);
        left.put(Bucket.RECENT, RECENT_LIMIT);
        left.put(Bucket.PROFILE_TOTAL, profileLimit);
    }

    int used() {
        return total - remaining + progressUsed;
    }

    boolean acceptProfile(ItemRow item) {
        boolean recent = UserProfileSnapshot.recent(item);
        Bucket bucket = recent ? Bucket.RECENT : Bucket.CORE;
        int cost = tokens(UserProfileSnapshot.line(item, maxChars) + "\n");
        if (left.get(Bucket.PROFILE_TOTAL) == profileLimit) cost += tokens(UserProfileSnapshot.HEADER);
        if (left.get(bucket) == (recent ? RECENT_LIMIT : CORE_LIMIT)) cost += tokens(UserProfileSnapshot.heading(recent));
        return spend(cost, EnumSet.of(Bucket.PROFILE_TOTAL, bucket));
    }

    boolean accept(ItemRow item) {
        boolean ranked = !item.alwaysRecall();
        if (ranked && remainingItems <= 0) return false;
        int cost = tokens(MemoryItemRecall.oneLine(item, maxChars));
        var buckets = EnumSet.noneOf(Bucket.class);
        if (ranked) buckets.add(bucket(item));
        if (!item.pinned() && MemoryVocabulary.SCOPE_OPEN_ISSUE.equals(item.scope())) buckets.add(Bucket.ISSUE);
        if (!item.pinned() && !item.isConfirmedDirective() && MemoryVocabulary.OWNER_USER.equals(item.owner())) {
            buckets.add(Bucket.PROFILE);
        }
        if (!spend(cost, buckets)) return false;
        if (ranked) remainingItems--;
        return true;
    }

    private static Bucket bucket(ItemRow item) {
        if (MemoryVocabulary.SCOPE_EPISODE.equals(item.scope()) || MemoryVocabulary.SCOPE_CHECKPOINT.equals(item.scope())) {
            return Bucket.EPISODE;
        }
        return switch (item.layer() == null ? "" : item.layer()) {
            case "L1" -> Bucket.SHARED;
            case "L3" -> Bucket.TASK;
            case "L4" -> Bucket.PUBLISH;
            default -> Bucket.AGENT;
        };
    }

    boolean accept(WorkRow work) {
        int cost = tokens(MemorySnapshotBuilder.workLine(work, maxChars));
        return spend(cost, EnumSet.of(Bucket.TASK));
    }

    private boolean spend(int cost, EnumSet<Bucket> buckets) {
        if (cost > remaining) return false;
        for (Bucket key : buckets) if (cost > left.get(key)) return false;
        for (Bucket key : buckets) left.put(key, left.get(key) - cost);
        remaining -= cost;
        return true;
    }

    /** 项目续接单独计费，保留开头的来源说明及末尾的最新进展。 */
    Progress fit(Progress p) {
        if (p == null || progressLeft <= 0) return null;
        String body = p.body() == null ? "" : p.body();
        int cost = tokens(ProjectProgressStore.render(p));
        while (cost > progressLeft && body.length() > 160) {
            int length = body.length() * 3 / 4;
            int head = Math.min(100, length / 3);
            body = body.substring(0, head) + "\n[…续接摘录省略…]\n" + body.substring(body.length() - length + head);
            p = new Progress(p.sourceSessionId(), p.title(), p.projectId(), p.agentId(), p.messageIds(), body, p.observedAt(), p.reference());
            cost = tokens(ProjectProgressStore.render(p));
        }
        if (cost > progressLeft) return null;
        progressLeft -= cost;
        progressUsed += cost;
        return p;
    }

    private static int tokens(String text) {
        return (int) TokenUsageService.estimateTokens(text);
    }
}
