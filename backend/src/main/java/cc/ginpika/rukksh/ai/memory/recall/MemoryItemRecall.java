package cc.ginpika.rukksh.ai.memory.recall;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.util.HybridFusion;
import cc.ginpika.rukksh.ai.core.util.QueryTerms;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.llm.RerankScorer;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemEmbeddingStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.core.util.VectorMath;
import cc.ginpika.rukksh.config.MemoryProps;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 作用域内融合词法、向量和图候选。普通条目经相关性门控和可选精排，固定条目单独保留。 */
@Component
public class MemoryItemRecall {

    private static final Logger log = LoggerFactory.getLogger(MemoryItemRecall.class);

    /** 候选收敛上限：余弦只在这批候选内算 */
    private static final int CANDIDATE_LIMIT = 200;

    /** 单次召回条数上限 */
    private static final int LIMIT_MAX = 50;
    private static final int NEIGHBOR_LIMIT = 20;
    private static final int RERANK_POOL = 20;
    private static final double NEIGHBOR_MIN_COSINE = 0.20d;
    private static final double HOP1_PROXIMITY_BOOST = 0.14d;
    private static final double HOP2_MIN_COSINE = 0.24d;
    private static final double HOP2_PROXIMITY_BOOST = 0.07d;

    /** 一条召回结果：score 为综合相关度分（≥0）；固定/受保护条目恒在结果内 */
    public record Hit(MemoryItemStore.ItemRow item, double score) {
    }

    private static final Comparator<Hit> BY_SCORE = Comparator.comparingDouble(Hit::score)
            .thenComparingLong(h -> h.item().id()).reversed();

    private final MemoryItemStore items;
    private final MemoryItemEmbeddingStore vectors;
    private final EmbeddingClient embedding;
    private final MemoryProps props;
    @Autowired(required = false)
    private RerankScorer rerank;

    public MemoryItemRecall(MemoryItemStore items, MemoryItemEmbeddingStore vectors,
                            EmbeddingClient embedding, MemoryProps props) {
        this.items = items;
        this.vectors = vectors;
        this.embedding = embedding;
        this.props = props;
    }

    public void setRerank(RerankScorer rerank) {
        this.rerank = rerank;
    }

    /** 按 query 召回仍有效的条目（**无作用域**，管理页/内部流程用）；scope 可空（=全部）；limit 上限 50 */
    public List<Hit> recall(String query, String scope, int limit) {
        return recall(MemoryExec.system(null),query,scope,limit);
    }

    /**
     * 按 query 召回**当前作用域可见**的条目（memory-v5 §5.2）：候选集由 {@code visible} 谓词在 SQL 里收窄，
     * 未经授权的条目根本不进候选池。注入与工具走这一条。
     */
    public List<Hit> recall(MemoryExec exec, String query, String scope, int limit) {
        return recall(exec,query,scope,limit,null,null,null);
    }

    public List<Hit> recall(MemoryExec exec, String query, String scope, int limit, Long from, Long to, String kind) {
        int cap = Math.max(1, Math.min(limit, LIMIT_MAX));
        boolean timed = from != null || to != null || (kind != null && !kind.isBlank());
        // 纯时间窗口查询（无关键词）：直接按事件时间返回，避免无谓的向量化、词法扫描与图扩展
        if (timed && (query == null || query.isBlank())) {
            var timeline = items.temporalCandidates(exec, scope, from, to, kind, cap);
            return timeline.stream().map(it -> new Hit(it, 1d)).toList();
        }
        LinkedHashMap<Long, MemoryItemStore.ItemRow> all = new LinkedHashMap<>();
        float[] qvec = MemoryRecall.queryVector(embedding, query, props.getRecallTimeoutMs());
        if (!timed) {
            items.protectedVisible(exec).stream()
                    .filter(it -> scope == null || scope.isBlank() || scope.equals(it.scope()))
                    .forEach(it -> all.put(it.id(), it));
        }
        var lexical = items.keywordCandidates(exec, scope, query, CANDIDATE_LIMIT, from, to, kind);
        var semanticScored = qvec == null ? List.<MemoryItemEmbeddingStore.ScoredItem>of()
                : vectors.nearestScored(exec, scope, embedding.model(), qvec, CANDIDATE_LIMIT, from, to, kind);
        lexical.forEach(it -> all.putIfAbsent(it.id(), it));
        Map<Long, Double> cosineById = new HashMap<>();
        List<Long> semanticIds = new ArrayList<>(semanticScored.size());
        for (var scored : semanticScored) {
            all.putIfAbsent(scored.item().id(), scored.item());
            cosineById.put(scored.item().id(), scored.cosine());
            semanticIds.add(scored.item().id());
        }
        List<Long> lexicalIds = lexical.stream().map(MemoryItemStore.ItemRow::id).toList();
        var seeds = java.util.stream.Stream.concat(lexicalIds.stream(), semanticIds.stream())
                .distinct().limit(6).toList();
        Map<Long, Integer> neighborHops = new HashMap<>();
        // 图邻居只有自身向量足够相关时才能入选。离线词法查询无需访问图。
        if (!timed && qvec != null && !seeds.isEmpty()) {
            for (var rel : items.relatedWithHops(exec, seeds, NEIGHBOR_LIMIT)) {
                var item = rel.item();
                if (scope == null || scope.isBlank() || scope.equals(item.scope())) {
                    all.putIfAbsent(item.id(), item);
                    neighborHops.merge(item.id(), rel.hop(), Math::min);
                }
            }
        }
        Map<Long, Double> lexicalScores = new HashMap<>();
        for (int i = 0; i < lexical.size(); i++) {
            lexicalScores.put(lexical.get(i).id(), 0.70d / (1.0d + i * 0.08d));
        }
        Map<Long, Double> rrf = HybridFusion.rrfScores(
                List.of(lexicalIds, semanticIds), HybridFusion.DEFAULT_RRF_K);
        return score(query, qvec, new ArrayList<>(all.values()), cap, lexicalScores, cosineById, neighborHops, rrf);
    }

    /**
     * 无查询时的可见候选（memory-v6 §4.3）：不做相关性打分，交由快照构建器只保留
     * **受保护条目**（全局规则 / 正式画像 / pinned / 未完成事项）——这正是它们「恒定注入」的落点。
     */
    public List<MemoryItemStore.ItemRow> visible(MemoryExec exec, int limit) {
        return items.protectedVisible(exec);
    }
    public Object evidence(MemoryExec exec,long id,int offset,int limit) { return items.evidence(exec,id,offset,limit); }

    /** 统一融合打分：复用单遍向量分 + 词法 BM25 + RRF 多路协同 + 两跳衰减图邻接加成 + 可选 Rerank 精排 */
    private List<Hit> score(String query, float[] qvec, List<MemoryItemStore.ItemRow> candidates, int cap,
                            Map<Long, Double> lexical, Map<Long, Double> knownCosine,
                            Map<Long, Integer> neighborHops, Map<Long, Double> rrf) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        // 只为尚未在单遍 nearestScored 中算过余弦的候选（受保护/仅词法/图邻接）按需补取向量，消除双遍扫描
        Map<Long, Double> cosines = new HashMap<>(knownCosine);
        if (qvec != null) {
            List<Long> missing = candidates.stream()
                    .map(MemoryItemStore.ItemRow::id)
                    .filter(id -> !cosines.containsKey(id))
                    .toList();
            if (!missing.isEmpty()) {
                Map<Long, float[]> extra = vectors.byItemIds(embedding.model(), missing);
                for (var entry : extra.entrySet()) {
                    cosines.put(entry.getKey(), Math.max(0d, VectorMath.cosine(qvec, entry.getValue())));
                }
            }
        }
        var terms = QueryTerms.parse(query);
        double min = Math.max(0d, props.getMinScore());
        List<Hit> hits = new ArrayList<>();
        for (MemoryItemStore.ItemRow it : candidates) {
            double lex = lexical.getOrDefault(it.id(), 0d);
            double cos = Math.max(0d, cosines.getOrDefault(it.id(), 0d));
            double base;
            if (cosines.containsKey(it.id()) && lex > 0d && cos < 0.15d && !containsExactAnchor(it, terms)) {
                // 向量模型在线时，纯单次 trigram 偶发碰撞但语义余弦极低（<0.15）且无强词精确命中，降权防噪声击穿 minScore
                base = Math.max(cos, lex * 0.35d);
            } else {
                base = Math.max(lex, cos);
            }
            // 多路协同：词法与向量同时命中时给予温和 RRF 加成，提升共识条目排序
            Integer hop = neighborHops.get(it.id());
            if (lex > 0d && cos > 0d) {
                base = Math.min(1.0d, base + Math.min(0.15d, rrf.getOrDefault(it.id(), 0d) * 4.0d));
            } else if (hop != null && lex == 0d && qvec != null) {
                // 两跳衰减图邻接加成：要求邻接条目自身具备基本语义相关性，绝不放行无关图噪声
                if (hop == 1 && cos >= NEIGHBOR_MIN_COSINE) {
                    base = Math.min(1.0d, cos + HOP1_PROXIMITY_BOOST);
                } else if (hop == 2 && cos >= HOP2_MIN_COSINE) {
                    base = Math.min(1.0d, cos + HOP2_PROXIMITY_BOOST);
                }
            }
            double score = base * weight(it) * evolutionFactor(it);
            /* 门控：非受保护条目低于阈值不返回——宁可不注入，也不给上下文灌噪声 */
            if (!it.alwaysRecall() && score < min) {
                continue;
            }
            hits.add(new Hit(it, it.pinned() ? Math.max(score, min) : score));
        }
        /* 排序：固定条目优先，其次按分降序，同分保持「新在前」 */
        hits.sort(Comparator.comparing((Hit h) -> !h.item().pinned()).thenComparing(BY_SCORE));
        hits = maybeRerank(query, hits);
        List<Hit> selected = new ArrayList<>();
        int ordinary = 0;
        for (Hit h : hits) {
            if (h.item().alwaysRecall() || ordinary++ < cap) {
                selected.add(h);
            }
        }
        return selected;
    }

    /**
     * Memory v7 演化乘子：时间衰减（Recency Decay）× 访问频次强化（Access Boost）× 显著性（Salience）。
     * - 稳定规则/画像/方法/事实衰减极慢（半衰期 > 300 天）；情景/检查点衰减较快；
     * - 设下限 0.72 保证高语义相关性的陈年事实仍可召回，但近期活跃决策优先排前。
     */
    static double evolutionFactor(MemoryItemStore.ItemRow it) {
        if (it == null) return 1.0d;
        long now = System.currentTimeMillis();
        long refTime = it.lastAccessedAt() != null && it.lastAccessedAt() > 0
                ? it.lastAccessedAt()
                : (it.updatedAt() > 0 ? it.updatedAt() : it.createdAt());
        double ageDays = refTime > 0 && now > refTime ? (now - refTime) / 86_400_000.0d : 0d;
        String scope = it.scope() == null ? "" : it.scope();
        double lambda = switch (scope) {
            case "episode", "checkpoint" -> 0.025d;
            case "open_issue" -> 0.005d;
            case "directive", "profile" -> 0.0005d;
            default -> 0.002d;
        };
        double recency = 0.72d + 0.28d * Math.exp(-lambda * ageDays);
        // 恒定注入条目不叠加访问频次马太放大，避免陈旧条目压制最新修正
        double freqBoost = it.alwaysRecall() ? 1.0d
                : 1.0d + Math.min(0.15d, 0.04d * Math.log1p(Math.max(0, it.accessCount())));
        double salience = 0.92d + 0.16d * Math.max(0.0d, Math.min(1.0d, it.salience()));
        return recency * freqBoost * salience;
    }

    /** 可选精排：若系统配置了 Rerank 模型，仅对非受保护的普通候选前 20 条做精排；不可用或失败时无感回退。 */
    private List<Hit> maybeRerank(String query, List<Hit> sorted) {
        if (rerank == null || query == null || query.isBlank()) {
            return sorted;
        }
        List<Hit> protectedHits = new ArrayList<>();
        List<Hit> ordinaryHits = new ArrayList<>();
        for (Hit h : sorted) {
            if (h.item().alwaysRecall()) {
                protectedHits.add(h);
            } else {
                ordinaryHits.add(h);
            }
        }
        int pool = Math.min(ordinaryHits.size(), RERANK_POOL);
        if (pool <= 1) {
            return sorted;
        }
        List<Hit> head = ordinaryHits.subList(0, pool);
        List<String> docs = head.stream().map(h -> oneLine(h.item(), 500)).toList();
        Optional<double[]> scores;
        try {
            scores = cc.ginpika.rukksh.ai.llm.RerankClient.withCallTimeout(
                    props.getRerankTimeoutMs(), () -> rerank.score(query, docs));
        } catch (RuntimeException e) {
            log.warn("记忆精排失败，回退融合序：{}", e.getMessage());
            return sorted;
        }
        if (scores.isEmpty() || scores.get().length != pool || !java.util.Arrays.stream(scores.get()).allMatch(Double::isFinite)) {
            return sorted;
        }
        double[] raw = scores.get();
        double rerankMin = Math.max(0d, props.getRerankMinScore());
        List<Hit> rerankedHead = new ArrayList<>(pool);
        for (int i = 0; i < pool; i++) {
            double r = Math.max(0d, raw[i]);
            if (r < rerankMin) {
                continue; // 精排判定与当前问题无关，直接剔除噪声
            }
            Hit old = head.get(i);
            double effective = r * (0.85d + 0.15d * Math.min(2.0d, weight(old.item())));
            rerankedHead.add(new Hit(old.item(), effective));
        }
        rerankedHead.sort(BY_SCORE);
        List<Hit> out = new ArrayList<>(protectedHits.size() + rerankedHead.size());
        out.addAll(protectedHits);
        out.addAll(rerankedHead);
        // 精排已严格过滤前 20 条候选；不再把未精排的更差尾部（#21+）拼回冒充高优结果
        return out;
    }

    /** 强词锚点判定：命中 >=2 字符英文/代码标识（如 Go/PG/K8s）或 >=2 字中文实体短语时，保留词法精确命中 */
    private static boolean containsExactAnchor(MemoryItemStore.ItemRow it, QueryTerms.Parsed parsed) {
        String hay = ((it.title() == null ? "" : it.title()) + " " + (it.body() == null ? "" : it.body()))
                .toLowerCase(java.util.Locale.ROOT);
        for (String en : parsed.enTokens()) {
            if (en.length() >= 2 && hay.contains(en)) {
                return true;
            }
        }
        for (String phrase : parsed.cnPhrases()) {
            if (phrase.length() >= 2 && hay.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 三轴加权（memory-v6 §8.2）：{@code W_layer × W_domain × W_evidence}——替代 v5 的单维 scope 权重，
     * 让「层（可见范围）× 域（描述对象）× 证据等级」都体现在取舍上。未配置项回落到默认值。
     */
    private double weight(MemoryItemStore.ItemRow it) {
        MemoryProps.Weights w = props.getWeights();
        double layer = MemoryProps.Weights.of(w.getLayer(), it.layer(), 1.0d);
        double domain = MemoryProps.Weights.of(w.getDomain(), it.domain(), 1.0d);
        double evidence = MemoryProps.Weights.of(w.getEvidence(), it.evidenceLevel(), 1.0d);
        return layer * domain * evidence;
    }

    /** 单条渲染成一行（注入 / 工具 / token 估算共用）：{@code 【标签 · L2】标题：正文}。
     * 带上层级标签是 memory-v6 §8.4 的要求——模型据此区分「画像 / 项目 / 我的经验 / 共享知识」的可信度。
     *
     * @param maxChars 正文截断长度；≤0 = 不截断
     */
    public static String oneLine(MemoryItemStore.ItemRow it, int maxChars) {
        String body = it.body() == null ? "" : it.body().trim();
        if (maxChars > 0 && body.length() > maxChars) {
            body = body.substring(0, maxChars) + "…";
        }
        String label = MemoryItemStore.SCOPE_DIRECTIVE.equals(it.scope()) && !it.isConfirmedDirective()
                ? "未确认规则，仅供参考" : scopeLabel(it.scope());
        StringBuilder sb = new StringBuilder("- [id=").append(it.id()).append("]【").append(label);
        String layer = layerLabel(it.layer());
        if (!layer.isBlank()) {
            sb.append(" · ").append(layer);
        }
        if ("FICTION".equals(it.identity())) { sb.append(" · 虚构项目"); }
        if ("inferred".equals(it.evidenceLevel())) { sb.append(" · 待验证"); }
        sb.append(" · ").append(cc.ginpika.rukksh.ai.memory.MemoryTime.label(it.temporalJson()));
        sb.append("】");
        if (it.title() != null && !it.title().isBlank()) {
            sb.append(it.title().trim()).append("：");
        }
        return sb.append(body).toString();
    }

    /** 层级标签（L1 共享 / L2 私有 / L3 任务 / L4 发布）；未知返回空串 */
    public static String layerLabel(String layer) {
        return switch (layer == null ? "" : layer) {
            case "L1" -> "L1 共享";
            case "L2" -> "L2 私有";
            case "L3" -> "L3 任务";
            case "L4" -> "L4 发布";
            default -> "";
        };
    }

    /** 召回结果 → 注入 / 工具共用的可读文本：一行一条；空结果空串 */
    public static String hitsText(List<Hit> hits) {
        if (hits == null || hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Hit h : hits) {
            sb.append(oneLine(h.item(), 0)).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** scope → 人话标签 */
    public static String scopeLabel(String scope) {
        return switch (scope == null ? "" : scope) {
            case MemoryItemStore.SCOPE_DIRECTIVE -> "指令";
            case MemoryItemStore.SCOPE_PROFILE -> "画像";
            case MemoryItemStore.SCOPE_PROJECT -> "项目";
            case MemoryItemStore.SCOPE_EPISODE -> "情景";
            case "session_preference" -> "会话偏好";
            case "fact" -> "事实";
            case "decision" -> "决策";
            case "method" -> "方法经验";
            case "open_issue" -> "待解决事项";
            case "checkpoint" -> "阶段检查点";
            case "handoff" -> "交接";
            case "knowledge" -> "共享知识";
            case "lesson" -> "反思教训";
            default -> scope == null ? "记忆" : scope;
        };
    }
}
