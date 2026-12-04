package cc.ginpika.rukksh.ai.core.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 统一的混合检索融合与流式 Top-K 工具（Knowledge 与 Memory 共用）：
 * <ul>
 *   <li>RRF（Reciprocal Rank Fusion）：{@code score(id) = Σ_source 1 / (k + rank + 1)}，同源去重、多源累加；</li>
 *   <li>流式 Top-K 最小堆：向量全表扫描时仅保留 O(K) 内存，单遍输出精确得分，避免二次扫描与二次解码。</li>
 * </ul>
 */
public final class HybridFusion {

    public static final int DEFAULT_RRF_K = 60;

    public record ScoredId(long id, double score) {}

    private HybridFusion() {
    }

    public static double rrfScoreAt(int k, int pos) {
        return 1.0d / (Math.max(1, k) + pos + 1.0d);
    }

    /** 计算每个 id 在多路召回源中的累加 RRF 分（每路内仅计首次出现位置）。 */
    public static Map<Long, Double> rrfScores(List<List<Long>> sources, int k) {
        Map<Long, Double> acc = new LinkedHashMap<>();
        if (sources == null || sources.isEmpty()) {
            return acc;
        }
        for (List<Long> source : sources) {
            if (source == null || source.isEmpty()) {
                continue;
            }
            Set<Long> seenInSource = new HashSet<>();
            for (int pos = 0; pos < source.size(); pos++) {
                Long id = source.get(pos);
                if (id != null && seenInSource.add(id)) {
                    acc.merge(id, rrfScoreAt(k, pos), Double::sum);
                }
            }
        }
        return acc;
    }

    /** 按多路累加 RRF 分降序取前 {@code top} 个 id。 */
    public static List<Long> rrfOrder(List<List<Long>> sources, int k, int top) {
        if (top <= 0) {
            return List.of();
        }
        Map<Long, Double> acc = rrfScores(sources, k);
        if (acc.isEmpty()) {
            return List.of();
        }
        return acc.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(top)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** O(K) 内存的流式 Top-K 得分收集器（仅收录 score > 0）。 */
    public static final class TopK {
        private final int limit;
        private final PriorityQueue<ScoredId> heap;

        public TopK(int limit) {
            this.limit = Math.max(0, limit);
            this.heap = new PriorityQueue<>(Math.max(1, this.limit),
                    Comparator.comparingDouble(ScoredId::score));
        }

        public void offer(long id, double score) {
            if (limit <= 0 || !Double.isFinite(score) || score <= 0d) {
                return;
            }
            if (heap.size() < limit) {
                heap.add(new ScoredId(id, score));
            } else if (score > heap.peek().score()) {
                heap.poll();
                heap.add(new ScoredId(id, score));
            }
        }

        public List<ScoredId> ordered() {
            if (heap.isEmpty()) {
                return List.of();
            }
            List<ScoredId> out = new ArrayList<>(heap);
            out.sort((a, b) -> {
                int c = Double.compare(b.score(), a.score());
                return c != 0 ? c : Long.compare(b.id(), a.id());
            });
            return out;
        }
    }
}
