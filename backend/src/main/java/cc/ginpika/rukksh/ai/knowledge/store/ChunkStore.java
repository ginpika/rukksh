package cc.ginpika.rukksh.ai.knowledge.store;

import cc.ginpika.rukksh.ai.knowledge.store.DocumentStore;
import cc.ginpika.rukksh.ai.core.util.VectorMath;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** chunks + 双 FTS + chunk_embedding 的读写（M0 幂等语义：按 uuid 整块替换） */
@Repository
public class ChunkStore {

    private final JdbcTemplate jdbc;

    public ChunkStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** docId 为 null 表示散装灌入（不归属受分析管理的文档）；status: unanalyzed|enabled|disabled；
     *  meta 为增强留档 JSON；header/questions 为最终提交预案留档（生成时落库，二次进入回显） */
    public record Row(long id, String uuid, String source, String sourceRef,
                      String title, String content, String tags, String meta,
                      String header, String questions, Long docId,
                      String status, long createdAt) {
    }

    public record EmbedRow(long chunkId, int dim, byte[] bytes) {
    }

    private static final String CHUNK_COLS =
            "id, uuid, source, source_ref, title, content, tags, meta, header, questions, "
                    + "doc_id, status, created_at";

    private Row map(ResultSet rs) throws SQLException {
        long docId = rs.getLong("doc_id");
        boolean noDoc = rs.wasNull(); // 须紧跟 getLong 读取，否则读到的是后续列的空状态
        return new Row(
                rs.getLong("id"),
                rs.getString("uuid"),
                rs.getString("source"),
                rs.getString("source_ref"),
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("tags"),
                rs.getString("meta"),
                rs.getString("header"),
                rs.getString("questions"),
                noDoc ? null : docId,
                rs.getString("status"),
                rs.getLong("created_at"));
    }

    /** 按 uuid 整体替换（散装灌入：不归属文档，状态未分析），返回新 rowid */
    @Transactional
    public long replace(String uuid, String source, String sourceRef,
                        String title, String content, List<String> tags) {
        return replace(uuid, source, sourceRef, title, content, tags, null, "unanalyzed");
    }

    /** 按 uuid 整体替换（可带父文档与状态），返回新 rowid */
    @Transactional
    public long replace(String uuid, String source, String sourceRef,
                        String title, String content, List<String> tags, Long docId, String status) {
        Long existed = jdbc.query(
                "SELECT id FROM chunks WHERE uuid = ?",
                rs -> rs.next() ? rs.getLong(1) : null,
                uuid);
        if (existed != null) {
            delete(existed);
        }
        long now = System.currentTimeMillis();
        String tagsJson = jsonArray(tags);
        long id = jdbc.queryForObject(
                "INSERT INTO chunks(uuid, source, source_ref, title, content, tags, doc_id, status, created_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class,
                uuid, source, sourceRef, title, content, tagsJson, docId, status, now);
        jdbc.update("INSERT INTO chunks_fts_meta(rowid, title, tags, content) VALUES(?,?,?,?)",
                id, title, tagsJson, content);
        jdbc.update("INSERT INTO chunks_fts_cn(rowid, content) VALUES(?,?)", id, content);
        return id;
    }

    @Transactional
    public void delete(long id) {
        jdbc.update("DELETE FROM chunks_fts_meta WHERE rowid = ?", id);
        jdbc.update("DELETE FROM chunks_fts_cn WHERE rowid = ?", id);
        jdbc.update("DELETE FROM chunk_embedding WHERE chunk_id = ?", id);
        jdbc.update("DELETE FROM graph_chunk_entity WHERE chunk_id = ?", id);
        jdbc.update("DELETE FROM chunk_entity WHERE chunk_id = ?", id);
        jdbc.update("UPDATE relations SET source_chunk = NULL WHERE source_chunk = ?", id);
        jdbc.update("DELETE FROM chunk_extraction WHERE chunk_id = ?", id);
        jdbc.update("DELETE FROM chunks WHERE id = ?", id);
    }

    /** 清空全部 chunk 及其索引与向量（重置知识库用）：先清双 FTS 与各子表，再删 chunks 主表；
     *  返回删除的 chunk 条数。graph_chunk_entity 亦在此清（外键指向 chunks，须先于主表）。 */
    @Transactional
    public int clearAll() {
        jdbc.update("DELETE FROM chunks_fts_meta");
        jdbc.update("DELETE FROM chunks_fts_cn");
        jdbc.update("DELETE FROM chunk_embedding");
        jdbc.update("DELETE FROM graph_chunk_entity");
        jdbc.update("DELETE FROM chunk_entity");
        jdbc.update("UPDATE relations SET source_chunk = NULL WHERE source_chunk IS NOT NULL");
        jdbc.update("DELETE FROM chunk_extraction");
        return jdbc.update("DELETE FROM chunks");
    }

    public void saveEmbedding(long chunkId, String model, float[] vec) {
        jdbc.update(
                "INSERT INTO chunk_embedding(chunk_id, model, dim, vec, updated_at) VALUES(?,?,?,?,?) "
                        + "ON CONFLICT(chunk_id) DO UPDATE SET model=excluded.model, dim=excluded.dim, "
                        + "vec=excluded.vec, updated_at=excluded.updated_at",
                chunkId, model, vec.length, VectorMath.encode(vec), System.currentTimeMillis());
    }

    public List<EmbedRow> embeddingsByModel(String model) {
        return jdbc.query(
                "SELECT chunk_id, dim, vec FROM chunk_embedding WHERE model = ?",
                (rs, i) -> new EmbedRow(rs.getLong("chunk_id"), rs.getInt("dim"), rs.getBytes("vec")),
                model);
    }

    /** 同模型余弦 top-k（流式最小堆 + SQL 层直接剔除 disabled 块，避免禁用块挤占向量 Top-K 槽位） */
    public List<Long> topByCosine(String model, float[] qvec, int limit) {
        if (model == null || model.isBlank() || qvec == null || qvec.length == 0 || limit <= 0) {
            return List.of();
        }
        var topK = new cc.ginpika.rukksh.ai.core.util.HybridFusion.TopK(limit);
        jdbc.query("SELECT e.chunk_id, e.dim, e.vec FROM chunk_embedding e "
                + "JOIN chunks c ON c.id = e.chunk_id "
                + "WHERE e.model = ? AND COALESCE(c.status, '') <> ?", rs -> {
            while (rs.next()) {
                double sim = VectorMath.cosine(qvec, VectorMath.decode(rs.getBytes("vec"), rs.getInt("dim")));
                topK.offer(rs.getLong("chunk_id"), sim);
            }
            return null;
        }, model, DocumentStore.STATUS_DISABLED);
        return topK.ordered().stream().map(cc.ginpika.rukksh.ai.core.util.HybridFusion.ScoredId::id).toList();
    }

    /** chunks_fts_meta（unicode61）：过滤英文停用词后优先 AND、退化 OR，BM25 排序 */
    public List<Long> metaMatch(List<String> tokens, int limit) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        List<String> effective = cc.ginpika.rukksh.ai.core.util.QueryTerms.filterEnStopwords(tokens);
        if (effective.size() > 1) {
            String andMatch = effective.stream().map(ChunkStore::ftsPhrase).collect(Collectors.joining(" AND "));
            List<Long> hits = rank("chunks_fts_meta", andMatch, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        String match = effective.stream()
                .map(ChunkStore::ftsPhrase)
                .collect(Collectors.joining(" OR "));
        return rank("chunks_fts_meta", match, limit);
    }

    /** chunks_fts_cn（trigram）：优先多词 AND 保精度，无命中退化 OR；并支持 1-2 字中文短词子串回退 */
    public List<Long> cnMatch(List<String> phrases, int limit) {
        if (phrases.isEmpty()) {
            return List.of();
        }
        List<String> trigramEligible = phrases.stream().filter(p -> p != null && p.length() >= 3).distinct().toList();
        if (!trigramEligible.isEmpty()) {
            if (trigramEligible.size() > 1 && trigramEligible.size() <= 4) {
                String andMatch = trigramEligible.stream().map(ChunkStore::ftsPhrase).collect(Collectors.joining(" AND "));
                List<Long> hits = rank("chunks_fts_cn", andMatch, limit);
                if (!hits.isEmpty()) {
                    return hits;
                }
            }
            String orMatch = trigramEligible.stream()
                    .limit(12)
                    .map(ChunkStore::ftsPhrase)
                    .collect(Collectors.joining(" OR "));
            List<Long> hits = rank("chunks_fts_cn", orMatch, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        // 1-2 字短中文词（如「咖啡」「架构」「锁」）在 FTS5 trigram 下 0 命中，退化为按 chunks 子串匹配
        List<String> shortTerms = phrases.stream().filter(p -> p != null && !p.isBlank()).distinct().limit(6).toList();
        if (shortTerms.isEmpty()) {
            return List.of();
        }
        StringBuilder where = new StringBuilder("COALESCE(status, '') <> ? AND (");
        List<Object> args = new ArrayList<>();
        args.add(DocumentStore.STATUS_DISABLED);
        for (int i = 0; i < shortTerms.size(); i++) {
            if (i > 0) where.append(" OR ");
            where.append("instr(title, ?) > 0 OR instr(content, ?) > 0");
            args.add(shortTerms.get(i));
            args.add(shortTerms.get(i));
        }
        where.append(")");
        args.add(limit);
        return jdbc.query("SELECT id FROM chunks WHERE " + where + " ORDER BY id DESC LIMIT ?",
                (rs, i) -> rs.getLong(1), args.toArray());
    }

    private List<Long> rank(String table, String match, int limit) {
        return jdbc.query(
                "SELECT rowid FROM " + table + " WHERE " + table + " MATCH ? "
                        + "ORDER BY bm25(" + table + ") LIMIT ?",
                (rs, i) -> rs.getLong(1),
                match, limit);
    }

    private static String ftsPhrase(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /** 从候选 id 中剔除已禁用（status=disabled）的块，保持原顺序（检索侧跳过人工禁用的块） */
    public List<Long> excludeDisabled(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        Set<Long> disabled = new HashSet<>(jdbc.query(
                "SELECT id FROM chunks WHERE status = ? AND id IN (" + in + ")",
                (rs, i) -> rs.getLong(1),
                DocumentStore.STATUS_DISABLED));
        if (disabled.isEmpty()) {
            return new ArrayList<>(ids);
        }
        List<Long> out = new ArrayList<>(ids.size());
        for (Long id : ids) {
            if (!disabled.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /** 按给定顺序返回块（缺失的跳过） */
    public List<Row> rowsByIds(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        Map<Long, Row> byId = new LinkedHashMap<>();
        jdbc.query("SELECT " + CHUNK_COLS + " FROM chunks WHERE id IN (" + in + ")",
                (rs, i) -> map(rs)).forEach(r -> byId.put(r.id(), r));
        List<Row> ordered = new ArrayList<>();
        for (Long id : ids) {
            Row row = byId.get(id);
            if (row != null) {
                ordered.add(row);
            }
        }
        return ordered;
    }

    /** 文档下的全部 chunk（id 升序；父子关系 doc→chunk 查询侧） */
    public List<Row> rowsByDoc(long docId) {
        return jdbc.query(
                "SELECT " + CHUNK_COLS + " FROM chunks WHERE doc_id = ? ORDER BY id",
                (rs, i) -> map(rs),
                docId);
    }

    /** 更新 chunk 分析状态；返回受影响行数（0 = 不存在） */
    public int updateStatus(long id, String status) {
        return jdbc.update("UPDATE chunks SET status = ? WHERE id = ?", status, id);
    }

    /** 覆盖式更新最终提交预案留档（Chunk Header / 假设性问题，null = 清空）；返回受影响行数（0 = 不存在） */
    public int updatePlan(long id, String header, String questions) {
        return jdbc.update("UPDATE chunks SET header = ?, questions = ? WHERE id = ?",
                header, questions, id);
    }

    private static String jsonArray(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return null;
        }
        return "[" + tags.stream()
                .map(t -> "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",")) + "]";
    }
}
