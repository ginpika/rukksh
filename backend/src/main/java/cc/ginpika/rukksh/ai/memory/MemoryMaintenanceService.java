package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryCursorStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryEdgeStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryEventStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryHandoffStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryPromotionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevisionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryShareStore;
import cc.ginpika.rukksh.ai.memory.store.MemorySnapshotStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import org.springframework.stereotype.Service;

/**
 * 记忆维护（memory-v5）：一次性清空<b>整个记忆子系统</b>的所有落点。
 *
 * <p>为什么单独一个服务：记忆横跨 7 张表（事件 / 条目 / 候选 / 共享 / 撤销墓碑 / 知识边 / 提炼水位），
 * 「重置」必须一处收口、不可遗漏——设置页「重置知识库」连带清除记忆时调它（见 SettingsService）。
 *
 * <p>语义：清空是<b>不可恢复</b>的用户显式操作；向量投影由各 store 的 clearAll 连带清理，避免悬挂。
 */
@Service
public class MemoryMaintenanceService {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.config.MemoryProps memoryProps;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryConsolidator consolidator;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore evolution;

    /** Acquire the SQLite write boundary before clearing any content. Reserved reset cursors survive cleanup. */
    public void beginReset() {
        long now=System.currentTimeMillis();
        var cursor=new MemoryCursorStore(jdbc);
        cursor.set("reset:generation",MemoryResetBoundary.read(jdbc).generation()+1);
        cursor.set("reset:at",now);
        cursor.set("reset:chat",jdbc.queryForObject("SELECT COALESCE(max(id),0) FROM chat_message",Long.class));
        cursor.set("reset:task",jdbc.queryForObject("SELECT COALESCE(max(id),0) FROM task",Long.class));
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { MemoryMetrics.reset(); }
                    });
        } else {
            MemoryMetrics.reset();
        }
    }

    /** 一次清空的统计 */
    public record Cleared(int events, int items, int candidates, int shares, int revocations,
                          int edges, int cursors, int snapshots, int promotions, int handoffs,
                          int works, int revisions) {

        /** 记忆条目总数（事件 + 条目），供设置页展示 */
        public int entries() {
            return events + items;
        }
    }

    private final MemoryEventStore events;
    private final MemoryItemStore items;
    private final MemoryCandidateStore candidates;
    private final MemoryShareStore shares;
    private final MemoryRevocationStore revocations;
    private final MemoryEdgeStore edges;
    private final MemoryCursorStore cursors;
    private final MemorySnapshotStore snapshots;
    private final MemoryPromotionStore promotions;
    private final MemoryHandoffStore handoffs;
    private final MemoryWorkStore works;
    private final MemoryRevisionStore revisions;

    public MemoryMaintenanceService(MemoryEventStore events, MemoryItemStore items,
                                    MemoryCandidateStore candidates, MemoryShareStore shares,
                                    MemoryRevocationStore revocations, MemoryEdgeStore edges,
                                    MemoryCursorStore cursors, MemorySnapshotStore snapshots,
                                    MemoryPromotionStore promotions, MemoryHandoffStore handoffs,
                                    MemoryWorkStore works, MemoryRevisionStore revisions) {
        this.events = events;
        this.items = items;
        this.candidates = candidates;
        this.shares = shares;
        this.revocations = revocations;
        this.edges = edges;
        this.cursors = cursors;
        this.snapshots = snapshots;
        this.promotions = promotions;
        this.handoffs = handoffs;
        this.works = works;
        this.revisions = revisions;
    }

    /** Memory v8 统一睡眠期整理：遵守总开关，过期条目转 expired + 清 FTS/向量、清理旧快照/撤回事件/已完成作业、归档陈旧情景、协同去重巩固。 */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3_600_000L, initialDelay = 120_000L)
    public void sleepConsolidation() {
        if (memoryProps != null && !memoryProps.isEnabled()) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            int expired = items.expireDueItems(now);
            int pruned = snapshots.pruneOlderThan(now - 7L * 86_400_000L);
            int archived = items.archiveStaleEpisodes(now - 90L * 86_400_000L, 0.55d);
            int consolidated = consolidator != null ? consolidator.consolidate() : 0;
            var evolved = evolution != null ? evolution.sleepEvolve(now)
                    : new cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore.SleepOutcome(0, 0, 0, 0);
            int gcJobs = jdbc == null ? 0 : jdbc.update(
                    "DELETE FROM graph_ingest_job WHERE state IN ('done','retracted','failed') AND created_at < ?",
                    now - 14L * 86_400_000L);
            int gcEpisodes = jdbc == null ? 0 : jdbc.update(
                    "DELETE FROM graph_episode WHERE status = 'retracted' AND observed_at < ? "
                            + "AND NOT EXISTS (SELECT 1 FROM graph_support s WHERE s.episode_id = graph_episode.id) "
                            + "AND NOT EXISTS (SELECT 1 FROM graph_ingest_job j WHERE j.episode_id = graph_episode.id)",
                    now - 30L * 86_400_000L);
            if (expired > 0 || pruned > 0 || archived > 0 || consolidated > 0 || evolved.total() > 0 || gcJobs > 0 || gcEpisodes > 0) {
                org.slf4j.LoggerFactory.getLogger(MemoryMaintenanceService.class)
                        .info("记忆睡眠整合完成：expired={} prunedSnapshots={} archivedEpisodes={} consolidated={} evolved={} gcJobs={} gcEpisodes={}",
                                expired, pruned, archived, consolidated, evolved, gcJobs, gcEpisodes);
            }
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(MemoryMaintenanceService.class)
                    .debug("记忆睡眠整理跳过：{}", e.getMessage());
        }
    }

    /** 清空记忆子系统全部落点（调用方须在事务内，保证整体成功或整体回滚） */
    public Cleared clearAll() {
        return clearAll(false);
    }

    public Cleared clearAll(boolean deleteProjectKnowledge) {
        int c = candidates.clearAll();
        int s = shares.clearAll();
        int r = revocations.clearAll();
        int g = edges.clearAll();
        g+=jdbc.update("DELETE FROM memory_edge");
        // 任务审计行与回退状态属于会话历史。清空个人记忆不能重新授权已撤回的后台任务。
        jdbc.update("DELETE FROM memory_retracted_source WHERE ref NOT LIKE 'task:%'");
        jdbc.update("DELETE FROM graph_ingest_job");
        if (evolution != null) {
            evolution.clearAll();
        }
        if(deleteProjectKnowledge) jdbc.update("DELETE FROM project_document");
        int cur = cursors.clearAll();
        int snap = snapshots.clearAll();
        int promo = promotions.clearAll();
        int hand = handoffs.clearAll();
        int work = works.clearAll();
        int rev = revisions.clearAll();
        int e = events.clearAll();
        int i = items.clearAll(!deleteProjectKnowledge);
        return new Cleared(e, i, c, s, r, g, cur, snap, promo, hand, work, rev);
    }
}
