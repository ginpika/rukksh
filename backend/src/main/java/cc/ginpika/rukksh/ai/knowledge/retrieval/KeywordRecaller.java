package cc.ginpika.rukksh.ai.knowledge.retrieval;

import cc.ginpika.rukksh.ai.core.util.QueryTerms;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import cc.ginpika.rukksh.ai.knowledge.store.ChunkStore;

/**
 * 关键词召回（两路，先 meta 后 cn、各取 top-k）：
 * 英文/代码 token → chunks_fts_meta（unicode61）；中文短语窗口 → chunks_fts_cn（trigram）。
 */
public final class KeywordRecaller {

    private final ChunkStore store;
    private final int topK;

    public KeywordRecaller(ChunkStore store, int topK) {
        this.store = store;
        this.topK = topK;
    }

    /** 返回英文/代码 unicode61 BM25 召回列表（独立参与 RRF，避免压制中文命中） */
    public List<Long> recallEn(QueryTerms.Parsed q) {
        if (q == null || q.enTokens().isEmpty()) {
            return List.of();
        }
        return dedupe(store.metaMatch(q.enTokens(), topK));
    }

    /** 返回中文 trigram（滑动 3-gram 去停用词）+ 短词回退召回列表（独立参与 RRF） */
    public List<Long> recallCn(QueryTerms.Parsed q) {
        if (q == null || q.cnRuns().isEmpty()) {
            return List.of();
        }
        List<String> trigrams = QueryTerms.ftsTrigramTerms(q.raw(), 12).stream()
                .filter(t -> t.chars().anyMatch(ch -> ch >= 0x3400))
                .toList();
        if (!trigrams.isEmpty()) {
            List<Long> hits = store.cnMatch(trigrams, topK);
            if (!hits.isEmpty()) {
                return dedupe(hits);
            }
        }
        List<String> fallbacks = QueryTerms.fallbackSubstrings(q.raw(), 8).stream()
                .filter(t -> t.chars().anyMatch(ch -> ch >= 0x3400))
                .toList();
        if (!fallbacks.isEmpty()) {
            return dedupe(store.cnMatch(fallbacks, topK));
        }
        return dedupe(store.cnMatch(q.cnRuns(), topK));
    }

    /** 返回合并去重后的 chunk id（兼容单路调用方） */
    public List<Long> recall(QueryTerms.Parsed q) {
        if (!q.hasKeyword()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>();
        ids.addAll(recallEn(q));
        ids.addAll(recallCn(q));
        return dedupe(ids);
    }

    private static List<Long> dedupe(List<Long> ids) {
        List<Long> out = new ArrayList<>(ids.size());
        HashSet<Long> seen = new HashSet<>();
        for (Long id : ids) {
            if (seen.add(id)) {
                out.add(id);
            }
        }
        return out;
    }
}
