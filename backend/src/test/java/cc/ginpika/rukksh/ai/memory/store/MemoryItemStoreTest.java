package cc.ginpika.rukksh.ai.memory.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.TestSqliteDb;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.config.LlmProps;
import cc.ginpika.rukksh.config.MemoryProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 记忆条目存储 + 条目召回的回归（内存 SQLite，不起 Spring 上下文）：
 * 「仍有效」过滤、级联删向量、相关性门控（固定条目恒在、低分被挡）。
 */
class MemoryItemStoreTest {

    private static JdbcTemplate jdbc() {
        return TestSqliteDb.jdbc();
    }

    /** 桩：configured=true、固定模型名、embed 恒返回给定向量 */
    private static EmbeddingClient embedder(String model, float[] vec) {
        return new EmbeddingClient(new LlmProps(), null, new ObjectMapper(), null) {
            @Override
            public boolean configured() {
                return true;
            }

            @Override
            public String model() {
                return model;
            }

            @Override
            public Optional<float[]> embed(String text) {
                return Optional.of(vec);
            }
        };
    }

    @Test
    void activeExcludesSupersededAndExpired() {
        JdbcTemplate j = jdbc();
        MemoryItemStore store = new MemoryItemStore(j);
        long keep = store.insert(null, "profile", "t", "有效", 0.9, "auto", null, null);
        long superseded = store.insert(null, "profile", "t", "被取代", 0.9, "auto", null, null);
        store.supersede(superseded, keep);
        /* 已过期（valid_until 早于现在） */
        long expired = store.insert(null, "project", "t", "已过期", 0.9, "auto",
                System.currentTimeMillis() - 1000, null);

        List<MemoryItemStore.ItemRow> active = store.active(10);

        assertTrue(active.stream().anyMatch(r -> r.id() == keep));
        assertTrue(active.stream().noneMatch(r -> r.id() == superseded));
        assertTrue(active.stream().noneMatch(r -> r.id() == expired));
    }

    @Test
    void recallGatesLowScoreButKeepsPinned() {
        JdbcTemplate j = jdbc();
        MemoryItemStore store = new MemoryItemStore(j);
        MemoryItemEmbeddingStore vectors = new MemoryItemEmbeddingStore(j);
        var human = new cc.ginpika.rukksh.ai.core.MemoryExec("owner", null, null, null, null,
                cc.ginpika.rukksh.ai.core.MemorySurface.SYSTEM, true, null, cc.ginpika.rukksh.ai.core.MemoryIdentity.REAL);
        long pinned = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.run(human,
                () -> store.insert(null, "directive", "t", "固定条目", 0.9, "manual", null, null));
        store.setPinned(pinned, true);
        /* 普通条目无向量 → 分为 0 → 低于门控阈值，被挡掉 */
        store.insert(null, "method", "t", "普通条目", 0.9, "auto", null, null);

        MemoryProps props = new MemoryProps();
        props.setMinScore(0.35);
        MemoryItemRecall recall = new MemoryItemRecall(store, vectors,
                embedder("m", new float[]{1f, 0f}), props);

        List<MemoryItemRecall.Hit> hits = recall.recall("随便什么", null, 10);

        assertEquals(1, hits.size());
        assertEquals(pinned, hits.get(0).item().id());
    }

    @Test
    void recallReturnsHighScoreItem() {
        JdbcTemplate j = jdbc();
        MemoryItemStore store = new MemoryItemStore(j);
        MemoryItemEmbeddingStore vectors = new MemoryItemEmbeddingStore(j);
        long id = store.insert(null, "profile", "t", "命中条目", 0.9, "auto", null, null);
        vectors.save(id, "m", new float[]{1f, 0f});

        MemoryProps props = new MemoryProps();
        props.setMinScore(0.35);
        MemoryItemRecall recall = new MemoryItemRecall(store, vectors,
                embedder("m", new float[]{1f, 0f}), props);

        List<MemoryItemRecall.Hit> hits = recall.recall("查询", null, 10);

        assertEquals(1, hits.size());
        assertEquals(id, hits.get(0).item().id());
    }

    @Test
    void deleteCascadesEmbedding() {
        JdbcTemplate j = jdbc();
        MemoryItemStore store = new MemoryItemStore(j);
        MemoryItemEmbeddingStore vectors = new MemoryItemEmbeddingStore(j);
        long id = store.insert(null, "profile", "t", "待删", 0.9, "auto", null, null);
        vectors.save(id, "m", new float[]{1f});

        store.delete(id);

        assertTrue(store.findById(id).isEmpty());
        assertEquals(0, vectors.byItemIds("m", List.of(id)).size());
    }
}
