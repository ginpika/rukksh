package cc.ginpika.rukksh.ai.memory.graph;

import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.memory.*;
import cc.ginpika.rukksh.ai.memory.store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Graph relations and source episodes refer to graph_claim: no second copy of a fact's body or status. */
@Repository
@org.springframework.context.annotation.DependsOn("schemaMigrations")
public class MemoryGraphStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;
    public MemoryGraphStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public static String digest(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /**
     * 统一图谱实体命名空间（面向个人 Graph Memory）：
     * <ul>
     *   <li>{@code FICTION}：按创作项目隔离（{@code fiction:<projectId>}），绝不与现实实体混淆；</li>
     *   <li>现实项目：同一项目内所有会话、所有层级（L1/L2/L3）与主动写入共享 {@code project:<projectId>}，
     *       消除同一实体在不同会话/层级被哈希切割成孤岛的问题；</li>
     *   <li>全局个人：非项目现实记忆共享 {@code personal:<userId>}，文档知识共享 {@code knowledge}，
     *       并在 {@link #related} 遍历时按标准实体名打通连接（同时严格受 {@code visibleClaims} 约束）。</li>
     * </ul>
     */
    public static String namespace(MemoryExec exec) {
        if (exec == null || exec.human()) return "knowledge";
        boolean fiction = exec.identityOrInferred() == MemoryIdentity.FICTION;
        if (fiction) {
            if (exec.projectId() != null && !exec.projectId().isBlank()) {
                return "fiction:" + exec.projectId();
            }
            return "fiction:session:" + Objects.toString(exec.sessionId(), "");
        }
        if (exec.projectId() != null && !exec.projectId().isBlank()) {
            return "project:" + exec.projectId();
        }
        return "personal:" + Objects.toString(exec.userId(), "");
    }

    public static String namespace(MemoryItemStore.ItemRow claim) {
        if ("KNOWLEDGE".equals(claim.owner())) {
            return "knowledge";
        }
        boolean fiction = "FICTION".equals(claim.identity());
        if (fiction) {
            if (claim.projectId() != null && !claim.projectId().isBlank()) {
                return "fiction:" + claim.projectId();
            }
            return "fiction:session:" + Objects.toString(claim.sessionId(), "");
        }
        if (claim.projectId() != null && !claim.projectId().isBlank()) {
            return "project:" + claim.projectId();
        }
        return "personal:" + Objects.toString(claim.userId(), "");
    }

    public MemoryItemStore claims() {
        return new MemoryItemStore(jdbc, new MemoryRevisionStore(jdbc), this);
    }

    /** Full source text is immutable per content version. Retraction changes visibility, never rewrites evidence. */
    public String episode(String source, String payload, MemoryExec exec, long observedAt) {
        return episode(source, null, null, null, payload, exec, observedAt);
    }

    /** 记录带完整来源归属与角色元数据的事件情景（供统一 event 模式按权限回读）。 */
    public String episode(String source, String kind, String actor, String title,
                          String payload, MemoryExec exec, long observedAt) {
        String text = payload == null ? "" : payload;
        String hash = digest(text), id = digest(source + "\u0000" + hash);
        String agentId = exec == null ? null : exec.agentOrBuiltin();
        String projectId = exec == null ? null : exec.projectId();
        String sessionId = exec == null ? null : exec.sessionId();
        Long taskId = exec == null ? null : exec.taskId();
        String identity = exec == null ? null : exec.identityOrInferred().name();
        jdbc.update("INSERT OR IGNORE INTO graph_episode("
                        + "id,source_ref,content_hash,payload,exec_json,observed_at,status,"
                        + "kind,actor,title,agent_id,project_id,session_id,task_id,identity) "
                        + "VALUES(?,?,?,?,?,?,'active',?,?,?,?,?,?,?,?)",
                id, source, hash, text, encode(exec), observedAt,
                kind, actor, title, agentId, projectId, sessionId, taskId, identity);
        if (!text.isEmpty()) {
            jdbc.update("INSERT OR IGNORE INTO graph_support(claim_id,episode_id,stance) SELECT s.claim_id,?,s.stance FROM graph_support s JOIN graph_episode e ON e.id=s.episode_id WHERE e.source_ref=? AND e.payload='' AND e.id<>?", id, source, id);
            jdbc.update("DELETE FROM graph_support WHERE episode_id IN (SELECT id FROM graph_episode WHERE source_ref=? AND payload='' AND id<>?)", source, id);
        }
        return id;
    }

    /** 授权范围内查询统一的图事件时间线（过滤已撤回与内部攒批副本），供 recall_memory(mode=event) 回读。 */
    public List<MemoryEventStore.EventRow> windowEpisodes(MemoryExec exec, Long sinceMs, Long untilMs,
                                                          String kind, String actor,
                                                          Collection<String> excludeActors, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT rowid AS rid, source_ref, kind, actor, title, payload, observed_at FROM graph_episode "
                        + "WHERE status = 'active' AND (source_ref LIKE 'chat_message:%' OR source_ref LIKE 'task:%')");
        List<Object> args = new ArrayList<>();
        MemoryEventStore.restrictWindow(sql, args, exec);
        if (sinceMs != null) {
            sql.append(" AND observed_at >= ?");
            args.add(sinceMs);
        }
        if (untilMs != null) {
            sql.append(" AND observed_at < ?");
            args.add(untilMs);
        }
        if (kind != null && !kind.isBlank()) {
            sql.append(" AND kind = ?");
            args.add(kind);
        }
        if (actor != null && !actor.isBlank()) {
            sql.append(" AND actor = ?");
            args.add(actor);
        }
        if (excludeActors != null && !excludeActors.isEmpty()) {
            sql.append(" AND (actor IS NULL OR actor NOT IN (")
                    .append(String.join(",", excludeActors.stream().map(a -> "?").toList()))
                    .append("))");
            args.addAll(excludeActors);
        }
        sql.append(" ORDER BY observed_at DESC, rowid DESC LIMIT ?");
        args.add(Math.max(1, limit));
        return jdbc.query(sql.toString(), (rs, n) -> {
            String src = rs.getString("source_ref");
            String refType = src != null && src.contains(":") ? src.substring(0, src.indexOf(':')) : "episode";
            long refId = 0L;
            if (src != null && src.contains(":")) {
                try {
                    refId = Long.parseLong(src.substring(src.indexOf(':') + 1));
                } catch (NumberFormatException ignored) { /* non-numeric suffix */ }
            }
            return new MemoryEventStore.EventRow(
                    -rs.getLong("rid"), src, rs.getString("kind"), rs.getString("actor"),
                    rs.getString("title"), rs.getString("payload"), refType, refId, rs.getLong("observed_at"));
        }, args.toArray());
    }

    public void support(long claimId, String episodeId) {
        jdbc.update("INSERT OR IGNORE INTO graph_support(claim_id,episode_id,stance) VALUES(?,?,'supports')", claimId, episodeId);
    }

    public void attachEvidence(long claimId, String refs) {
        if (refs == null || refs.isBlank()) return;
        try {
            JsonNode values = JSON.readTree(refs);
            if (!values.isArray()) throw new IllegalArgumentException("证据引用必须是数组");
            for (JsonNode value : values) {
                String ref = value.isObject() ? value.path("ref").asText("") : value.asText("");
                if (ref.isBlank()) continue;
                if(ref.startsWith("graph_job:")) continue;
                if(ref.startsWith("graph_episode:")) {
                    String episode=ref.substring("graph_episode:".length());
                    if(jdbc.queryForObject("SELECT count(*) FROM graph_episode WHERE id=? AND status='active'",Integer.class,episode)==0) throw new IllegalStateException("来源经历已撤回或不存在");
                    support(claimId,episode); continue;
                }
                List<String> existing = jdbc.query("SELECT id FROM graph_episode WHERE source_ref=? AND status='active' ORDER BY observed_at DESC LIMIT 1",
                        (r,n) -> r.getString(1), ref);
                String text = value.isObject() ? value.path("text").asText("") : "";
                if(existing.isEmpty() && ref.startsWith("chunk:")) {
                    var original=jdbc.query("SELECT content FROM chunks WHERE id=?",(r,n)->r.getString(1),ref.substring(6));
                    if(!original.isEmpty()) text=original.getFirst();
                }
                String id = existing.isEmpty() ? episode(ref, text, MemoryScopeCtx.get(),
                        value.path("observedAt").asLong(System.currentTimeMillis())) : existing.getFirst();
                support(claimId, id);
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("证据引用不是合法 JSON", e);
        }
    }

    /** 绑定记忆条目的来源证据与 FTS5 索引（不再为每条 claim 造无检索价值的 CONTEXT/STATEMENT 合成节点，保持图谱纯净） */
    public void bind(long claimId) {
        var claim = claims().findById(claimId).orElseThrow();
        attachEvidence(claimId, claim.sourceRefs());
        index(claimId);
    }

    public void index(long claimId) {
        jdbc.update("DELETE FROM graph_claim_fts WHERE rowid=?", claimId);
        jdbc.update("INSERT INTO graph_claim_fts(rowid,title,body) SELECT id,title,body FROM graph_claim WHERE id=?", claimId);
    }

    public String entity(String namespace, String name, String type, String aliases, String summary) {
        return entity(namespace,name,name,type,aliases,summary);
    }
    public String entity(String namespace,String identityKey,String name,String type,String aliases,String summary) {
        var found = jdbc.query("SELECT id FROM graph_entity WHERE namespace=? AND identity_key=?", (r,n)->r.getString(1), namespace,identityKey);
        if (!found.isEmpty()) return found.getFirst();
        String id = UUID.randomUUID().toString(); long now = System.currentTimeMillis();
        jdbc.update("INSERT OR IGNORE INTO graph_entity(id,namespace,identity_key,name,type,types,aliases,summary,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id,namespace,identityKey,name,type,"[\""+type+"\"]",aliases,summary,now,now);
        return jdbc.queryForObject("SELECT id FROM graph_entity WHERE namespace=? AND identity_key=?",String.class,namespace,identityKey);
    }

    public void relation(long claim, String subject, String predicate, String object, Long chunk) {
        String id = digest(claim + "\u0000" + subject + "\u0000" + predicate + "\u0000" + object);
        jdbc.update("INSERT OR IGNORE INTO graph_relation(id,claim_id,subject_id,predicate,object_id,source_chunk) VALUES(?,?,?,?,?,?)",
                id,claim,subject,predicate,object,chunk);
    }

    public void entityMetadata(String id,String payload) {
        var existing=jdbc.query("SELECT metadata_claim_id FROM graph_entity WHERE id=? AND metadata_claim_id IS NOT NULL",(r,n)->r.getLong(1),id);
        MemoryExec exec=MemoryScopeCtx.get();
        if(!existing.isEmpty()) {
            var old=claims().findById(existing.getFirst()).orElseThrow();
            if("active".equals(old.status())) {
                if(payload.equals(old.body())) return;
                int changed=claims().updateContentCas(old.id(),old.title(),payload,old.version()==null?0:old.version(),exec==null||exec.human()?"manual":"auto");
                if(changed==0) throw new IllegalStateException("实体属性版本冲突，请重新读取");
                String episode=episode("entity_metadata:"+id,payload,exec,System.currentTimeMillis());
                String refs=exec!=null && exec.taskId()!=null?MemoryEvidence.ref("task",exec.taskId(),null):null;
                claims().attachEvidence(old.id(),MemoryEvidence.merge(refs,"[{\"ref\":\"graph_episode:"+episode+"\"}]"));
                return;
            }
        }
        MemoryItemStore.Ownership own;
        if(exec==null || exec.human()) own=new MemoryItemStore.Ownership(null,"KNOWLEDGE","KNOWLEDGE","L1",null,null,null,null);
        else {
            boolean temporary=exec.sessionId()!=null || exec.taskId()!=null;
            own=new MemoryItemStore.Ownership(exec.userId(),exec.projectId()!=null?"PROJECT":temporary?"TASK":"AGENT",
                    exec.projectId()!=null?"PROJECT":temporary?"TASK_EPISODIC":"AGENT",temporary?"L3":"L2",exec.projectId(),exec.sessionId(),exec.taskId(),exec.agentOrBuiltin());
        }
        String refs=exec!=null && exec.taskId()!=null?MemoryEvidence.ref("task",exec.taskId(),null):null;
        String episode=episode("entity_metadata:"+id,payload,exec,System.currentTimeMillis());
        refs=MemoryEvidence.merge(refs,"[{\"ref\":\"graph_episode:"+episode+"\"}]");
        long claim=claims().insert(own,new MemoryItemStore.Governance(exec==null?null:exec.agentOrBuiltin(),"graph_metadata","inferred","long",exec==null?MemoryIdentity.INFERRED:exec.identityOrInferred()),
                "knowledge",entityName(id),payload,0.7,exec==null||exec.human()?"manual":"auto",null,refs);
        jdbc.update("UPDATE graph_entity SET metadata_claim_id=? WHERE id=?",claim,id);
    }

    public String entityMetadataBody(String id) {
        return entityMetadataBody(id,readExec());
    }
    public String entityMetadataBody(String id,MemoryExec exec) {
        String sql="SELECT body FROM graph_claim WHERE id=(SELECT metadata_claim_id FROM graph_entity WHERE id=?) AND "+MemoryPolicy.visibleSql("graph_claim", false, true);
        List<Object> args=new ArrayList<>();args.add(id);args.addAll(MemoryPolicy.visibleArgs(exec));
        var found=jdbc.query(sql,(r,n)->r.getString(1),args.toArray());
        return found.isEmpty()?null:found.getFirst();
    }

    /** 批量加载一批实体的可见元数据正文，消除 GraphStore.mapEntity 的 N+1 SQL 查询。 */
    public Map<String, String> entityMetadataBodies(Collection<String> entityIds, MemoryExec exec) {
        if (entityIds == null || entityIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = entityIds.stream().map(id -> "?").collect(java.util.stream.Collectors.joining(","));
        String sql = "SELECT ge.id, gc.body FROM graph_entity ge JOIN graph_claim gc ON gc.id = ge.metadata_claim_id "
                + "WHERE ge.id IN (" + placeholders + ") AND " + MemoryPolicy.visibleSql("gc", false, true);
        List<Object> args = new ArrayList<>(entityIds);
        args.addAll(MemoryPolicy.visibleArgs(exec));
        Map<String, String> out = new java.util.HashMap<>();
        jdbc.query(sql, rs -> {
            out.put(rs.getString(1), rs.getString(2));
        }, args.toArray());
        return out;
    }

    public void triples(long claim, JsonNode triples) {
        if (triples == null || !triples.isArray()) return;
        String ns = namespace(claims().findById(claim).orElseThrow());
        int count = 0;
        for (JsonNode triple : triples) {
            if (count++ >= 12) break;
            String subject=triple.path("subject").asText("").strip(), predicate=triple.path("predicate").asText("").strip(),
                    object=triple.path("object").asText("").strip();
            if (subject.isBlank() || predicate.isBlank() || object.isBlank() || subject.length()>300 || predicate.length()>120 || object.length()>300) continue;
            relation(claim,entity(ns,subject,"CONCEPT",null,null),predicate,entity(ns,object,"CONCEPT",null,null),null);
        }
    }

    /** The exact same visibility predicate controls graph expansion and memory retrieval. */
    public static String visibleClaims(MemoryExec exec) {
        return "SELECT id FROM graph_claim WHERE " + MemoryPolicy.visibleSql("graph_claim", false, true);
    }

    public static MemoryExec readExec() {
        MemoryExec exec=MemoryScopeCtx.get();
        return exec == null ? MemoryExec.none() : exec;
    }

    public List<Long> related(MemoryExec exec, Collection<Long> seeds, int limit) {
        if (seeds.isEmpty()) return List.of();
        String marks = String.join(",", Collections.nCopies(seeds.size(), "?"));
        boolean fiction = exec != null && exec.identityOrInferred() == MemoryIdentity.FICTION;
        if (fiction) {
            // 虚构作用域仅按同命名空间实体 ID 跳查，绝不按名字跨越到现实世界实体
            return jdbc.query("WITH visible AS (" + visibleClaims(exec) + "), "
                            + "nodes AS (SELECT subject_id AS id FROM graph_relation WHERE claim_id IN (" + marks + ") AND claim_id IN (SELECT id FROM visible) "
                            + "AND subject_id IN (SELECT id FROM graph_entity WHERE retired=0 AND type NOT IN ('CONTEXT','STATEMENT')) "
                            + "UNION SELECT object_id FROM graph_relation WHERE claim_id IN (" + marks + ") AND claim_id IN (SELECT id FROM visible) "
                            + "AND object_id IN (SELECT id FROM graph_entity WHERE retired=0 AND type NOT IN ('CONTEXT','STATEMENT'))) "
                            + "SELECT DISTINCT claim_id FROM graph_relation WHERE claim_id IN (" + visibleClaims(exec) + ") AND "
                            + "(subject_id IN (SELECT id FROM nodes) OR object_id IN (SELECT id FROM nodes)) LIMIT ?",
                    (r, n) -> r.getLong(1), relatedArgs(exec, seeds, limit));
        }
        // 现实作用域：既按同 UUID 实体跳查，也按规范化实体名打通 knowledge / personal / project 之间的可见关系，形成真正的统一 Graph Memory
        return jdbc.query("WITH visible AS (" + visibleClaims(exec) + "), "
                        + "seed_nodes AS (SELECT subject_id AS id FROM graph_relation WHERE claim_id IN (" + marks + ") AND claim_id IN (SELECT id FROM visible) "
                        + "UNION SELECT object_id FROM graph_relation WHERE claim_id IN (" + marks + ") AND claim_id IN (SELECT id FROM visible)), "
                        + "seed_names AS (SELECT DISTINCT LOWER(TRIM(name)) AS cname FROM graph_entity WHERE id IN (SELECT id FROM seed_nodes) AND retired=0 AND type NOT IN ('CONTEXT','STATEMENT') AND LENGTH(TRIM(name)) > 0), "
                        + "linked_nodes AS (SELECT id FROM graph_entity WHERE retired=0 AND type NOT IN ('CONTEXT','STATEMENT') AND namespace NOT LIKE 'fiction:%' "
                        + "AND (id IN (SELECT id FROM seed_nodes) OR LOWER(TRIM(name)) IN (SELECT cname FROM seed_names))) "
                        + "SELECT DISTINCT claim_id FROM graph_relation WHERE claim_id IN (" + visibleClaims(exec) + ") AND "
                        + "(subject_id IN (SELECT id FROM linked_nodes) OR object_id IN (SELECT id FROM linked_nodes)) LIMIT ?",
                (r, n) -> r.getLong(1), relatedArgs(exec, seeds, limit));
    }

    private static Object[] relatedArgs(MemoryExec exec, Collection<Long> seeds, int limit) {
        List<Object> args=new ArrayList<>(MemoryPolicy.visibleArgs(exec)); args.addAll(seeds); args.addAll(seeds);
        args.addAll(MemoryPolicy.visibleArgs(exec)); args.add(limit); return args.toArray();
    }

    /**
     * 两跳图谱关联扩展（Hop 1 + Hop 2）：从种子记忆出发沿真实实体做有界两跳联想，
     * 返回 {@code claimId -> hop(1|2)}（不含种子自身），虚构与现实严格隔离。
     */
    public Map<Long, Integer> relatedWithHops(MemoryExec exec, Collection<Long> seeds, int limit) {
        if (seeds == null || seeds.isEmpty() || limit <= 0) {
            return Map.of();
        }
        Set<Long> seedSet = new LinkedHashSet<>(seeds);
        Map<Long, Integer> hops = new LinkedHashMap<>();
        List<Long> hop1 = related(exec, seedSet, limit);
        List<Long> hop1Seeds = new ArrayList<>();
        for (Long id : hop1) {
            if (!seedSet.contains(id)) {
                hops.putIfAbsent(id, 1);
                if (hop1Seeds.size() < 8) {
                    hop1Seeds.add(id);
                }
                if (hops.size() >= limit) {
                    return hops;
                }
            }
        }
        if (!hop1Seeds.isEmpty() && hops.size() < limit) {
            int remaining = limit - hops.size();
            List<Long> hop2 = related(exec, hop1Seeds, remaining + hop1Seeds.size() + seedSet.size());
            for (Long id : hop2) {
                if (!seedSet.contains(id) && !hops.containsKey(id)) {
                    hops.put(id, 2);
                    if (hops.size() >= limit) {
                        break;
                    }
                }
            }
        }
        return hops;
    }

    public record EntityProfile(String id, String namespace, String name, String type, String summary) {}
    public record EntityClaimEntry(long id, String scope, String title, String body, String status,
                                   String layer, Long supersededBy, Long validAt, Long invalidAt, long createdAt) {}
    public record EntityNeighbor(String entityId, String name, String type, String predicate,
                                 String direction, long claimId, String claimStatus) {}
    public record EntityTimeline(EntityProfile entity, List<EntityClaimEntry> claims, List<EntityNeighbor> neighbors) {}

    /**
     * 按实体 ID 或规范化实体名查询其在统一图谱中的演化时间线（含 active + superseded 冲突历史 + 一跳邻居实体）。
     */
    public Optional<EntityTimeline> entityTimeline(String entityIdOrName, int limit) {
        if (entityIdOrName == null || entityIdOrName.isBlank()) {
            return Optional.empty();
        }
        String key = entityIdOrName.strip();
        int cap = Math.max(1, Math.min(limit, 100));
        List<EntityProfile> matched = jdbc.query(
                "SELECT id, namespace, name, type, summary FROM graph_entity WHERE id = ? LIMIT 1",
                (rs, n) -> new EntityProfile(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)), key);
        if (matched.isEmpty()) {
            matched = jdbc.query(
                    "SELECT id, namespace, name, type, summary FROM graph_entity "
                            + "WHERE LOWER(TRIM(name)) = LOWER(TRIM(?)) AND retired = 0 "
                            + "AND type NOT IN ('CONTEXT','STATEMENT') ORDER BY updated_at DESC LIMIT 1",
                    (rs, n) -> new EntityProfile(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getString(5)), key);
        }
        if (matched.isEmpty()) {
            return Optional.empty();
        }
        EntityProfile entity = matched.getFirst();
        boolean isFiction = entity.namespace() != null && entity.namespace().startsWith("fiction:");

        List<String> entityIds;
        if (isFiction) {
            entityIds = List.of(entity.id());
        } else {
            entityIds = jdbc.queryForList(
                    "SELECT id FROM graph_entity WHERE retired = 0 AND type NOT IN ('CONTEXT','STATEMENT') "
                            + "AND namespace NOT LIKE 'fiction:%' AND (id = ? OR LOWER(TRIM(name)) = LOWER(TRIM(?)))",
                    String.class, entity.id(), entity.name());
            if (entityIds.isEmpty()) {
                entityIds = List.of(entity.id());
            }
        }
        String marks = String.join(",", Collections.nCopies(entityIds.size(), "?"));
        List<Object> claimArgs = new ArrayList<>();
        claimArgs.addAll(entityIds);
        claimArgs.addAll(entityIds);
        claimArgs.add(cap);
        List<EntityClaimEntry> timeline = jdbc.query(
                "SELECT DISTINCT gc.id, gc.scope, gc.title, gc.body, gc.status, gc.layer, "
                        + "gc.superseded_by, gc.valid_at, gc.invalid_at, gc.created_at "
                        + "FROM graph_relation gr JOIN graph_claim gc ON gc.id = gr.claim_id "
                        + "WHERE (gr.subject_id IN (" + marks + ") OR gr.object_id IN (" + marks + ")) "
                        + "ORDER BY gc.created_at DESC, gc.id DESC LIMIT ?",
                (rs, n) -> new EntityClaimEntry(
                        rs.getLong("id"), rs.getString("scope"), rs.getString("title"),
                        rs.getString("body"), rs.getString("status"), rs.getString("layer"),
                        nullableLong(rs, "superseded_by"), nullableLong(rs, "valid_at"),
                        nullableLong(rs, "invalid_at"), rs.getLong("created_at")),
                claimArgs.toArray());

        List<Object> neighborArgs = new ArrayList<>();
        neighborArgs.addAll(entityIds);
        neighborArgs.addAll(entityIds);
        neighborArgs.addAll(entityIds);
        neighborArgs.addAll(entityIds);
        neighborArgs.add(cap);
        List<EntityNeighbor> neighbors = jdbc.query(
                "SELECT other.id AS eid, other.name AS ename, other.type AS etype, gr.predicate, "
                        + "CASE WHEN gr.subject_id IN (" + marks + ") THEN 'out' ELSE 'in' END AS dir, "
                        + "gc.id AS cid, gc.status AS cstatus "
                        + "FROM graph_relation gr "
                        + "JOIN graph_claim gc ON gc.id = gr.claim_id "
                        + "JOIN graph_entity other ON other.id = CASE WHEN gr.subject_id IN (" + marks + ") THEN gr.object_id ELSE gr.subject_id END "
                        + "WHERE (gr.subject_id IN (" + marks + ") OR gr.object_id IN (" + marks + ")) "
                        + "AND other.retired = 0 AND other.type NOT IN ('CONTEXT','STATEMENT') "
                        + "ORDER BY gc.created_at DESC LIMIT ?",
                (rs, n) -> new EntityNeighbor(
                        rs.getString("eid"), rs.getString("ename"), rs.getString("etype"),
                        rs.getString("predicate"), rs.getString("dir"),
                        rs.getLong("cid"), rs.getString("cstatus")),
                neighborArgs.toArray());

        return Optional.of(new EntityTimeline(entity, timeline, neighbors));
    }

    private static Long nullableLong(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        Object val = rs.getObject(col);
        return val instanceof Number n ? n.longValue() : null;
    }

    /** Import one source-backed document relation or one explicitly scoped Agent assertion. */
    @Transactional
    public int writeRelation(String stableId, String subject, String predicate, String object, Long chunk) {
        MemoryExec exec=MemoryScopeCtx.get();
        if (exec!=null && !exec.human() && chunk!=null) throw new IllegalArgumentException("Agent 不能伪造文档来源");
        if (exec!=null && !exec.human()) {
            Integer userAnchor=jdbc.queryForObject("SELECT count(*) FROM graph_entity WHERE id IN (?,?) AND name='用户'",Integer.class,subject,object);
            if (userAnchor!=null && userAnchor>0) throw new IllegalArgumentException("用户画像必须通过记忆候选与审批，禁止直接写用户锚点");
        }
        var old=jdbc.query("SELECT claim_id FROM graph_relation WHERE id=?",(r,n)->r.getLong(1),stableId);
        if (!old.isEmpty()) {
            var existing=claims().findById(old.getFirst()).orElseThrow();
            if (!"active".equals(existing.status()) || existing.supersededBy()!=null) throw new IllegalStateException("该关系已撤销，不能由重复写入重新激活");
            if (chunk!=null) chunkSupport(old.getFirst(),chunk);
            return 0;
        }
        String body=entityName(subject)+" —["+predicate+"]→ "+entityName(object);
        MemoryItemStore.Ownership own;
        if (exec==null || exec.human()) own=new MemoryItemStore.Ownership(null,"KNOWLEDGE","KNOWLEDGE","L1",null,null,null,null);
        else own=new MemoryItemStore.Ownership(exec.userId(),exec.projectId()==null?"TASK":"PROJECT",exec.projectId()==null?"TASK_EPISODIC":"PROJECT","L3",exec.projectId(),exec.sessionId(),exec.taskId(),exec.agentOrBuiltin());
        String ref=chunk!=null?MemoryEvidence.ref("chunk",chunk,null):exec!=null && exec.taskId()!=null?MemoryEvidence.ref("task",exec.taskId(),null):null;
        long claim=claims().insert(own,new MemoryItemStore.Governance(exec==null?null:exec.agentOrBuiltin(),chunk==null?"inferred":"document",chunk==null?"inferred":"explicit","long",exec==null?MemoryIdentity.INFERRED:exec.identityOrInferred()),
                "knowledge",predicate,body,chunk==null?0.6:1.0,exec==null||exec.human()?"manual":"auto",null,ref);
        jdbc.update("INSERT INTO graph_relation(id,claim_id,subject_id,predicate,object_id,source_chunk) VALUES(?,?,?,?,?,?)",stableId,claim,subject,predicate,object,chunk);
        if(chunk!=null) chunkSupport(claim,chunk);
        return 1;
    }

    private String entityName(String id) { return jdbc.queryForObject("SELECT name FROM graph_entity WHERE id=?",String.class,id); }
    private void chunkSupport(long claim,long chunk) {
        var text=jdbc.query("SELECT content FROM chunks WHERE id=?",(r,n)->r.getString(1),chunk);
        if(text.isEmpty()) throw new IllegalArgumentException("来源文档片段不存在");
        support(claim,episode("chunk:"+chunk,text.getFirst(),null,System.currentTimeMillis()));
    }

    /** Project documents keep a versioned catalog; the graph owns their full body and retrieval lifecycle. */
    public long projectDocument(String project,String key,int version,String kind,String title,String body,boolean retired,String author) {
        return MemoryScopeCtx.run(MemoryExec.system(author),()->{
            var previous=jdbc.query("SELECT graph_claim_id FROM project_document WHERE project_id=? AND doc_key=? AND graph_claim_id IS NOT NULL AND version<? ORDER BY version DESC LIMIT 1",(r,n)->r.getLong(1),project,key,version);
            String ref="project_document:"+project+":"+key+":"+version;
            String episode=episode(ref,body,MemoryExec.system(author),System.currentTimeMillis());
            long claim=claims().insert(new MemoryItemStore.Ownership(null,"PROJECT","PROJECT","L1",project,null,null,null),
                    new MemoryItemStore.Governance(author,"project_document","explicit","long",MemoryIdentity.REAL),
                    "decision".equals(kind)?"decision":"knowledge",title,body,1,"manual",null,"[{\"ref\":\"graph_episode:"+episode+"\"}]");
            if(!previous.isEmpty()) claims().supersede(previous.getFirst(),claim);
            if(retired) claims().setStatus(claim,"archived");
            jdbc.update("UPDATE project_document SET graph_claim_id=?,content='' WHERE project_id=? AND doc_key=? AND version=?",claim,project,key,version);
            return claim;
        });
    }

    /** Source removal preserves independently supported claims and revokes unsupported derivatives. */
    public void retractSources(Collection<String> refs) {
        for(String ref:refs) jdbc.update("UPDATE graph_episode SET status='retracted' WHERE source_ref=?",ref);
        List<Long> newlyRevoked = jdbc.query(
                "SELECT id FROM graph_claim WHERE status <> 'revoked' AND id IN (SELECT claim_id FROM graph_support) "
                        + "AND NOT EXISTS(SELECT 1 FROM graph_support s JOIN graph_episode e ON e.id=s.episode_id WHERE s.claim_id=graph_claim.id AND e.status='active')",
                (r, n) -> r.getLong(1));
        if (!newlyRevoked.isEmpty()) {
            long now = System.currentTimeMillis();
            for (Long id : newlyRevoked) {
                jdbc.update("UPDATE graph_claim SET status='revoked',version=COALESCE(version,0)+1,updated_at=? WHERE id=?", now, id);
                jdbc.update("DELETE FROM graph_claim_fts WHERE rowid=?", id);
                jdbc.update("DELETE FROM memory_item_embedding WHERE item_id=?", id);
            }
        }
    }

    public record Evidence(String id,String sourceRef,String status,String payload,boolean readable,long observedAt) {}
    @Transactional
    public void reviewLegacy(long id,long expectedVersion,boolean accept,String reason) {
        if(reason==null || reason.isBlank() || reason.length()>4000) throw new IllegalArgumentException("复核理由须为 1–4000 字");
        var claim=claims().findById(id).orElseThrow();
        if(!"KNOWLEDGE".equals(claim.owner()) || !"conflicted".equals(claim.status())) throw new IllegalArgumentException("此入口只复核迁移后的待确认知识，用户画像仍须经过画像审批");
        int changed=jdbc.update("UPDATE graph_claim SET status=?,source='manual',source_kind='reviewed_knowledge',evidence_level=?,version=COALESCE(version,0)+1,updated_at=? WHERE id=? AND COALESCE(version,0)=? AND status='conflicted'",
                accept?"active":"revoked",accept?"explicit":"inferred",System.currentTimeMillis(),id,expectedVersion);
        if(changed==0) throw new IllegalStateException("复核版本冲突，请重新读取");
        String episode=episode("human_review:"+id+":"+(expectedVersion+1),"人工复核："+reason+"\n声明："+claim.body(),MemoryExec.system(null),System.currentTimeMillis());
        support(id,episode);
        MemoryScopeCtx.runVoid(MemoryExec.system(null),()->claims().recordControl(id,accept?"confirm":"reject",reason));
    }
    public record EvidencePage(long claimId,String body,int offset,long totalEvidence,List<Evidence> evidence) {}
    public EvidencePage evidence(MemoryExec exec,long claimId,int offset,int limit) {
        var claim=(exec!=null && exec.human()?claims().findById(claimId):claims().historicalById(exec,claimId)).orElseThrow(()->new IllegalArgumentException("事实不存在或无权访问"));
        var rows=jdbc.query("SELECT e.* FROM graph_support s JOIN graph_episode e ON e.id=s.episode_id WHERE s.claim_id=? ORDER BY e.observed_at,e.id LIMIT ? OFFSET ?",(r,n)->{
            String source=r.getString("source_ref"),scopeJson=r.getString("exec_json");
            boolean readable = exec != null && exec.human();
            if (!readable && source.startsWith("chunk:")) {
                readable = true;
            } else if (!readable && source.startsWith("project_document:")) {
                String[] parts = source.split(":", 4);
                readable = exec != null && parts.length >= 2
                        && exec.projectId() != null && exec.projectId().equals(parts[1]);
            }
            if (!readable && scopeJson != null && !"null".equals(scopeJson)) {
                try {
                    var scope = JSON.readValue(scopeJson, MemoryExec.class);
                    boolean sameIdentity = exec != null && scope.identityOrInferred() == exec.identityOrInferred();
                    boolean sameProject = exec != null && Objects.equals(scope.projectId(), exec.projectId());
                    readable = exec != null && sameIdentity && sameProject
                            && (scope.sessionId() != null ? scope.sessionId().equals(exec.sessionId())
                                : scope.taskId() != null && scope.taskId().equals(exec.taskId())
                                    && scope.agentOrBuiltin().equals(exec.agentOrBuiltin()));
                } catch (Exception e) { throw new IllegalStateException("来源作用域损坏", e); }
            }
            return new Evidence(r.getString("id"),source,r.getString("status"),readable?r.getString("payload"):"",readable,r.getLong("observed_at"));
        },claimId,Math.max(1,Math.min(20,limit)),Math.max(0,offset));
        long total=jdbc.queryForObject("SELECT count(*) FROM graph_support WHERE claim_id=?",Long.class,claimId);
        return new EvidencePage(claimId,claim.body(),Math.max(0,offset),total,rows);
    }

    /** One-time, transactional backfill; missing provenance is retained as conflicted, never promoted to profile. */
    public void migrateLegacy() {
        jdbc.update("INSERT OR IGNORE INTO graph_entity(id,namespace,identity_key,type,types,name,aliases,summary,meta,created_at,updated_at) SELECT id,'knowledge',name,type,types,name,aliases,summary,meta,COALESCE(created_at,0),updated_at FROM entities");
        jdbc.update("INSERT OR IGNORE INTO graph_chunk_entity SELECT * FROM chunk_entity");
        jdbc.update("INSERT OR IGNORE INTO graph_entity_embedding SELECT * FROM entity_embedding");
        for(var old:jdbc.queryForList("SELECT * FROM entities")) {
            String id=old.get("id").toString();
            entityMetadata(id,encode(old));
            jdbc.update("UPDATE graph_claim SET status='conflicted' WHERE id=(SELECT metadata_claim_id FROM graph_entity WHERE id=?)",id);
        }
        var legacy=jdbc.queryForList("SELECT * FROM relations");
        for(var edge:legacy) {
            Long chunk=edge.get("source_chunk") instanceof Number n?n.longValue():null;
            String id=edge.get("id").toString();
            if(jdbc.queryForObject("SELECT count(*) FROM graph_relation WHERE id=?",Integer.class,id)>0) continue;
            writeRelation(id,edge.get("subject_id").toString(),edge.get("predicate").toString(),edge.get("object_id").toString(),chunk);
            if(chunk==null) jdbc.update("UPDATE graph_claim SET status='conflicted',evidence_level='inferred' WHERE id=(SELECT claim_id FROM graph_relation WHERE id=?)",id);
            jdbc.update("UPDATE graph_relation SET props=? WHERE id=?",edge.get("props"),id);
        }
        List<Long> items=jdbc.query("SELECT id FROM graph_claim",(r,n)->r.getLong(1));
        for(long item:items) bind(item);
        var edges=new MemoryEdgeStore(jdbc);
        for(var edge:jdbc.queryForList("SELECT * FROM memory_edge")) {
            Long source=edge.get("source_item") instanceof Number n?n.longValue():null;
            String id=edges.add((String)edge.get("user_id"),(String)edge.get("owner"),(String)edge.get("project_id"),(String)edge.get("agent_id"),edge.get("subject").toString(),edge.get("predicate").toString(),edge.get("object").toString(),((Number)edge.get("confidence")).doubleValue(),edge.get("valid_at") instanceof Number n?n.longValue():null,source);
            jdbc.update("UPDATE graph_claim SET invalid_at=?,expired_at=?,learned_at=?,created_at=?,status=CASE WHEN ? IS NULL THEN 'active' ELSE 'superseded' END WHERE id=(SELECT claim_id FROM graph_relation WHERE id=?)",
                    edge.get("invalid_at"),edge.get("expired_at"),edge.get("learned_at"),edge.get("created_at"),edge.get("invalid_at"),id);
        }
        jdbc.update("DELETE FROM memory_edge");
        for(var doc:jdbc.queryForList("SELECT * FROM project_document WHERE graph_claim_id IS NULL ORDER BY project_id,doc_key,version")) {
            projectDocument(doc.get("project_id").toString(),doc.get("doc_key").toString(),((Number)doc.get("version")).intValue(),doc.get("kind").toString(),doc.get("title").toString(),doc.get("content").toString(),((Number)doc.get("retired")).intValue()!=0,doc.get("author").toString());
        }
        // All rows now have their canonical graph representation; clear legacy foreign-key satellites.
        jdbc.update("DELETE FROM relations"); jdbc.update("DELETE FROM chunk_entity");
        jdbc.update("DELETE FROM entity_embedding"); jdbc.update("DELETE FROM entities");
    }

    public static String encode(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch(Exception e) { throw new IllegalArgumentException("图谱对象不能序列化",e); }
    }

    /** 图谱与事件入库状态计数汇总（供管理面板查询）。 */
    public Map<String, Object> statusSummary() {
        return Map.of(
                "claims", jdbc.queryForObject("SELECT count(*) FROM graph_claim", Long.class),
                "episodes", jdbc.queryForObject("SELECT count(*) FROM graph_episode", Long.class),
                "relations", jdbc.queryForObject("SELECT count(*) FROM graph_relation", Long.class),
                "extraction", jdbc.queryForList(
                        "SELECT state,count(*) AS count,max(attempts) AS maxAttempts FROM graph_ingest_job GROUP BY state"));
    }
}
