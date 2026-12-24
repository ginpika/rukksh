package cc.ginpika.rukksh.ai.memory.store;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.memory.MemoryMetrics;
import cc.ginpika.rukksh.ai.memory.MemoryPolicy;
import cc.ginpika.rukksh.ai.memory.MemoryVocabulary;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * graph_claim（记忆条目）的读写：记忆体系 v5 里「记忆」的一等公民。
 *
 * <p>与 {@link MemoryEventStore}（事件层 / 证据层）的分工：事件是「发生过什么的原始投影」，
 * 只追加、逐条；本表是「关于用户 / 项目的稳定信息」，会更新、会过期、会被取代。
 *
 * <p><b>v5 变化</b>：条目从「一张扁平 scope」升级为 <b>归属三维</b>——
 * {@link Ownership}（owner × domain × layer + 绑定引用，决定权限）与 {@link Governance}
 * （来源类型 / 证据等级 / 保留级别，决定治理）。读侧新增 {@link #visible}（作用域谓词，
 * 在 SQL 里直接编码 R1–R6，见 memory-v5 §5.2），写侧以 {@code fingerprint} 幂等、{@code version} 乐观锁。
 * 旧的 {@code insert(agentId, scope, ...)} 保留为兼容重载（内部派生归属）。
 */
@Repository
public class MemoryItemStore {

    /** 一条记忆条目（validUntil / supersededBy 及 v5/v6/v7 演化字段可空） */
    public record ItemRow(long id, String agentId, String scope, String title, String body,
                          double confidence, String source, boolean pinned, long validFrom,
                          Long validUntil, Long supersededBy, String sourceRefs, long createdAt,
                          long updatedAt, String userId, String owner, String domain, String layer,
                          String projectId, String sessionId, Long taskId, String producerAgent,
                          String sourceKind, String evidenceLevel, String status, String retention,
                          Long version, String fingerprint, Long validAt, Long invalidAt,
                          Long learnedAt, Long expiredAt, String identity, Long promotedFrom,
                          Long expiresSoft, String temporalJson, int accessCount,
                          Long lastAccessedAt, double salience) {

        /** 普通搜索不强行返回推断偏好。前台画像有独立选取和计费路径。 */
        public boolean alwaysRecall() {
            if (pinned || MemoryVocabulary.RETENTION_PINNED.equals(retention)) return true;
            if (MemoryVocabulary.OWNER_USER.equals(owner) && SCOPE_PROFILE.equals(scope)
                    && SOURCE_AUTO.equals(source) && MemoryVocabulary.SRC_INFERRED.equals(sourceKind)) {
                return false;
            }
            return MemoryVocabulary.isProtected(owner, scope, pinned, retention);
        }

        @com.fasterxml.jackson.annotation.JsonIgnore
        public boolean isConfirmedDirective() {
            return SCOPE_DIRECTIVE.equals(scope) && MemoryVocabulary.OWNER_USER.equals(owner)
                    && MemoryVocabulary.DOMAIN_USER_PROFILE.equals(domain) && MemoryVocabulary.LAYER_L1.equals(layer)
                    && SOURCE_MANUAL.equals(source) && MemoryVocabulary.SRC_REAL.equals(sourceKind)
                    && MemoryIdentity.REAL.name().equals(identity)
                    && (MemoryVocabulary.EVIDENCE_EXPLICIT.equals(evidenceLevel)
                        || MemoryVocabulary.EVIDENCE_REPEATED.equals(evidenceLevel));
        }

        public ItemRow(long id, String agentId, String scope, String title, String body,
                          double confidence, String source, boolean pinned, long validFrom,
                          Long validUntil, Long supersededBy, String sourceRefs, long createdAt,
                          long updatedAt, String userId, String owner, String domain, String layer,
                          String projectId, String sessionId, Long taskId, String producerAgent,
                          String sourceKind, String evidenceLevel, String status, String retention,
                          Long version, String fingerprint, Long validAt, Long invalidAt,
                          Long learnedAt, Long expiredAt, String identity, Long promotedFrom,
                          Long expiresSoft, String temporalJson) {
            this(id, agentId, scope, title, body, confidence, source, pinned, validFrom, validUntil, supersededBy, sourceRefs, createdAt, updatedAt, userId, owner, domain, layer, projectId, sessionId, taskId, producerAgent, sourceKind, evidenceLevel, status, retention, version, fingerprint, validAt, invalidAt, learnedAt, expiredAt, identity, promotedFrom, expiresSoft, temporalJson, 0, null, 0.5);
        }

        public ItemRow(long id, String agentId, String scope, String title, String body,
                          double confidence, String source, boolean pinned, long validFrom,
                          Long validUntil, Long supersededBy, String sourceRefs, long createdAt,
                          long updatedAt, String userId, String owner, String domain, String layer,
                          String projectId, String sessionId, Long taskId, String producerAgent,
                          String sourceKind, String evidenceLevel, String status, String retention,
                          Long version, String fingerprint, Long validAt, Long invalidAt,
                          Long learnedAt, Long expiredAt, String identity, Long promotedFrom,
                          Long expiresSoft) {
            this(id, agentId, scope, title, body, confidence, source, pinned, validFrom, validUntil, supersededBy, sourceRefs, createdAt, updatedAt, userId, owner, domain, layer, projectId, sessionId, taskId, producerAgent, sourceKind, evidenceLevel, status, retention, version, fingerprint, validAt, invalidAt, learnedAt, expiredAt, identity, promotedFrom, expiresSoft, null, 0, null, 0.5);
        }

        /**
         * v2 兼容构造（14 参）：仅供尚未迁移到 v5 归属模型的测试/工具构造行使用。
         * 新代码请用全参构造或直接经 {@link MemoryItemStore#insert} 落库。
         */
        public ItemRow(long id, String agentId, String scope, String title, String body,
                       double confidence, String source, boolean pinned, long validFrom,
                       Long validUntil, Long supersededBy, String sourceRefs, long createdAt,
                       long updatedAt) {
            this(id, agentId, scope, title, body, confidence, source, pinned, validFrom, validUntil,
                    supersededBy, sourceRefs, createdAt, updatedAt, null, null,
                    MemoryVocabulary.defaultDomain(scope), MemoryVocabulary.defaultLayer(scope),
                    null, null, null, null, null, null, MemoryVocabulary.STATUS_ACTIVE,
                    MemoryVocabulary.RETENTION_NORMAL, 0L, null, null, null, null, null,
                    MemoryIdentity.INFERRED.name(), null, null);
        }
    }

    /** 归属（决定读写权限）：owner × domain × layer + 绑定引用 */
    public record Ownership(String userId, String owner, String domain, String layer,
                            String projectId, String sessionId, Long taskId, String agentId) {
    }

    /** 治理（决定生命周期与保护）：来源类型 / 证据等级 / 保留级别 / 身份上下文 */
    public record Governance(String producerAgent, String sourceKind, String evidenceLevel,
                             String retention, MemoryIdentity identity) {
    }

    /** 指令层：用户对记忆行为的元指令 */
    public static final String SCOPE_DIRECTIVE = "directive";
    /** 画像层：长期偏好 / 身份 / 约束 */
    public static final String SCOPE_PROFILE = "profile";
    /** 项目层：进行中的事，可过期 */
    public static final String SCOPE_PROJECT = "project";
    /** 情景层：会话 / 时段摘要 */
    public static final String SCOPE_EPISODE = "episode";
    /** 全部合法 scope（顺序即展示顺序） */
    public static final List<String> SCOPES = MemoryVocabulary.SCOPES;

    /** 来源：隐式提炼 */
    public static final String SOURCE_AUTO = "auto";
    /** 来源：用户明说「记住…」 */
    public static final String SOURCE_EXPLICIT = "explicit";
    /** 来源：人工在记忆页新增 / 编辑 */
    public static final String SOURCE_MANUAL = "manual";

    private static final String COLS = "id, agent_id, scope, title, body, confidence, source, "
            + "pinned, valid_from, valid_until, superseded_by, source_refs, created_at, updated_at, "
            + "user_id, owner, domain, layer, project_id, session_id, task_id, producer_agent, "
            + "source_kind, evidence_level, status, retention, version, fingerprint, "
            + "valid_at, invalid_at, learned_at, expired_at, identity, promoted_from, expires_soft, "
            + "temporal_json, COALESCE(access_count, 0) AS access_count, last_accessed_at, COALESCE(salience, 0.5) AS salience";

    private final JdbcTemplate jdbc;
    private cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore graph;

    @Autowired
    public void setGraph(cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore graph) { this.graph = graph; }

    public MemoryItemStore(JdbcTemplate jdbc, MemoryRevisionStore revisions,
                           cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore graph) {
        this(jdbc, revisions); this.graph = graph;
    }
    /** 写入审计（memory-v6 §2.2 法四；可空：迁移 / 只读工具 / 单测没有它，写入照常、只是不留 revision） */
    private final MemoryRevisionStore revisions;

    /** 无审计的构造（迁移 / 只读工具 / 单测）：行为与带审计一致，只是不留 revision */
    public MemoryItemStore(JdbcTemplate jdbc) {
        this(jdbc, null);
    }

    /** Spring 装配：带写入审计（记忆的每次变更留一条 revision，见 memory-v6 §2.2 法四） */
    @Autowired
    public MemoryItemStore(JdbcTemplate jdbc, MemoryRevisionStore revisions) {
        this.jdbc = jdbc;
        this.revisions = revisions;
    }

    /** 记一条审计（best-effort：审计失败绝不影响记忆写入本身；actor/turnId 取自执行作用域） */
    private void audit(Long itemId, String op, String before, String after, String reason) {
        if (revisions == null) {
            return;
        }
        MemoryExec scope = MemoryScopeCtx.get();
        String actorKind = scope == null ? "SYSTEM" : (scope.human() ? "USER" : "AGENT");
        String actorId = scope == null ? null
                : (scope.human() ? (scope.userId() != null ? scope.userId() : scope.agentId()) : scope.agentId());
        String turnId = scope == null ? null : scope.turnId();
        revisions.add(itemId, op, actorKind, actorId, turnId, before, after, reason);
    }

    // ---------------------------------------------------------------- 写入

    /**
     * v5/v6 主写入：按归属 + 治理落一条条目。{@code fingerprint} 为空时按正文与归属计算；
     * 同指纹且仍有效（active/conflicted）的条目存在 → 由唯一索引拦截，调用方应先查重（见 {@link #findByFingerprint}）。
     *
     * <p><b>写侧矩阵校验</b>（memory-v6 §3.3 · 不变量 I3–I6）：归属/绑定组合非法即抛
     * {@link IllegalArgumentException}——在唯一写入点拦截，任何调用方都绕不过去。
     */
    @Transactional
    public long insert(Ownership o, Governance g, String scope, String title, String body,
                       double confidence, String source, Long validUntil, String sourceRefs) {
        return insertInternal(o, g, scope, title, body, confidence, source, validUntil, sourceRefs, false);
    }

    /**
     * Memory v7 个人模式诚实写入：允许 Agent 直接写入个人画像或项目共享事实，
     * 但绝不伪造 {@code MemoryExec.system()}（{@code human=true}），审计日志如实记录 {@code actor_kind=AGENT} 与真实 {@code turn_id}。
     */
    @Transactional
    public long insertPersonal(Ownership o, Governance g, String scope, String title, String body,
                               double confidence, String source, Long validUntil, String sourceRefs) {
        return insertInternal(o, g, scope, title, body, confidence, source, validUntil, sourceRefs, true);
    }

    private long insertInternal(Ownership o, Governance g, String scope, String title, String body,
                                double confidence, String source, Long validUntil, String sourceRefs,
                                boolean allowPersonalDirectWrite) {
        if ("USER".equals(o.owner()) && g != null
                && (g.identity() == MemoryIdentity.FICTION || g.identity() == MemoryIdentity.PROJECT_PREF
                    || "fiction".equals(g.sourceKind()) || "project_pref".equals(g.sourceKind()))) {
            throw new IllegalArgumentException("虚构与项目偏好不可写入现实用户画像");
        }
        String bad = MemoryPolicy.violation(o.owner(), o.domain(), o.layer(), o.projectId(),
                o.agentId(), o.sessionId(), o.taskId());
        if (bad != null) {
            cc.ginpika.rukksh.ai.memory.MemoryMetrics.invariantViolation();
            throw new IllegalArgumentException("记忆归属违反组合矩阵（memory-v6 §3.3）：" + bad
                    + "（owner=" + o.owner() + " scope=" + scope + "）");
        }
        MemoryExec caller = MemoryScopeCtx.get();
        if (SCOPE_DIRECTIVE.equals(scope) && !manualDirectiveWrite(caller, source)) {
            throw new IllegalArgumentException("全局规则须由用户创建或确认");
        }
        if (caller != null && !caller.human()) {
            if (!allowPersonalDirectWrite && ("USER".equals(o.owner()) || "L1".equals(o.layer()))) {
                throw new IllegalArgumentException("Agent 只能提交共享候选，不能直写画像或共享权威");
            }
            if (o.projectId() != null && !o.projectId().equals(caller.projectId())) {
                throw new IllegalArgumentException("不可跨项目写入");
            }
            if ("L2".equals(o.layer()) && !caller.agentOrBuiltin().equals(o.agentId())) {
                throw new IllegalArgumentException("不可写入其他 Agent 私有域");
            }
            if ("L2".equals(o.layer()) && !Objects.equals(o.sessionId(), caller.sessionId())) {
                throw new IllegalArgumentException("私有记忆必须绑定当前来源会话");
            }
            if ("L3".equals(o.layer()) && !(o.sessionId() != null && o.sessionId().equals(caller.sessionId()))
                    && !(o.taskId() != null && o.taskId().equals(caller.taskId()))) {
                throw new IllegalArgumentException("不可写入其他任务或会话");
            }
        }
        long now = System.currentTimeMillis();
        String fp = MemoryVocabulary.fingerprint(o.owner(), o.projectId(), o.agentId(),
                o.domain(), scope, body, o.layer(), o.sessionId(), o.taskId());
        if(g!=null && "project_document".equals(g.sourceKind())) fp="document:"+cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore.digest(sourceRefs);
        if (caller != null && !caller.human() && new MemoryRevocationStore(jdbc).blocked(o, scope, body, fp)) {
            throw new IllegalStateException("用户已要求遗忘该内容");
        }
        String status = MemoryVocabulary.STATUS_ACTIVE;
        if (caller != null && !caller.human() && "L3".equals(o.layer()) && o.sessionId() != null) {
            long closedAt = new MemoryCursorStore(jdbc).get(closureKey(o.projectId(), o.sessionId()));
            if (closedAt > 0 && cc.ginpika.rukksh.ai.memory.MemoryEvidence.latestObservation(sourceRefs) <= closedAt) { status = "archived"; }
        }
        if (caller != null && !caller.human() && "L3".equals(o.layer()) && o.taskId() != null) {
            long closedAt = new MemoryCursorStore(jdbc).get("closed-task:" + o.taskId());
            if (closedAt > 0 && cc.ginpika.rukksh.ai.memory.MemoryEvidence.latestObservation(sourceRefs) <= closedAt) {
                status = "archived";
            }
        }
        String retention = g != null && g.retention() != null
                ? g.retention()
                : MemoryVocabulary.RETENTION_NORMAL;
        jdbc.update("INSERT INTO graph_claim(agent_id, scope, title, body, confidence, source, "
                        + "valid_from, valid_until, source_refs, created_at, updated_at, "
                        + "user_id, owner, domain, layer, project_id, session_id, task_id, "
                        + "producer_agent, source_kind, evidence_level, status, retention, version, "
                        + "fingerprint, valid_at, learned_at, identity) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                o.agentId(), scope, title, body, confidence, source, now, validUntil, sourceRefs,
                now, now, o.userId(), o.owner(), o.domain(), o.layer(), o.projectId(), o.sessionId(),
                o.taskId(), g == null ? null : g.producerAgent(),
                g == null ? null : g.sourceKind(), g == null ? null : g.evidenceLevel(),
                status, retention, 0L, fp, now, now,
                g == null || g.identity() == null ? null : g.identity().name());
        long id = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
        if (graph != null) graph.bind(id);
        audit(id, "create", null, AuditJson.kv("owner", o.owner(), "domain", o.domain(),
                "layer", o.layer(), "scope", scope, "projectId", o.projectId(), "agentId", o.agentId(),
                "source", source), null);
        return id;
    }

    /**
     * v2 兼容写入（旧签名）：按 scope 派生归属（画像→USER；其余→AGENT('builtin')×L2），
     * 供尚未升级的调用点与测试使用。新代码请用
     * {@link #insert(Ownership, Governance, String, String, String, double, String, Long, String)}。
     */
    public long insert(String agentId, String scope, String title, String body, double confidence,
                       String source, Long validUntil, String sourceRefs) {
        return insert(deriveOwnership(agentId, scope),
                new Governance(agentId, MemoryVocabulary.SRC_INFERRED, MemoryVocabulary.EVIDENCE_INFERRED,
                        MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.INFERRED),
                scope, title, body, confidence, source, validUntil, sourceRefs);
    }

    /** 由 scope + agentId 派生一个合法归属（保守；绝不臆造 USER 画像） */
    public static Ownership deriveOwnership(String agentId, String scope) {
        String a = (agentId == null || agentId.isBlank()) ? MemoryExec.BUILTIN : agentId;
        if (MemoryVocabulary.PROFILE_SCOPES.contains(scope)) {
            return new Ownership(null, MemoryVocabulary.OWNER_USER, MemoryVocabulary.DOMAIN_USER_PROFILE,
                    MemoryVocabulary.LAYER_L1, null, null, null, null);
        }
        MemoryExec caller = MemoryScopeCtx.get();
        return new Ownership(null, MemoryVocabulary.OWNER_AGENT, MemoryVocabulary.DOMAIN_AGENT,
                MemoryVocabulary.LAYER_L2, null, caller == null ? null : caller.sessionId(), null, a);
    }

    // ---------------------------------------------------------------- 读

    public boolean relearnBlocked(String fingerprint) {
        return new MemoryRevocationStore(jdbc).blocked(fingerprint);
    }

    public void attachTriples(long id,com.fasterxml.jackson.databind.JsonNode relations) {
        if(graph!=null) graph.triples(id,relations);
    }

    @Transactional
    public void attachEvidence(long id,String refs) {
        ItemRow old=findById(id).orElseThrow();
        String merged=cc.ginpika.rukksh.ai.memory.MemoryEvidence.merge(old.sourceRefs(),refs);
        jdbc.update("UPDATE graph_claim SET source_refs=? WHERE id=?",merged,id);
        if(graph!=null) graph.attachEvidence(id,refs);
    }

    public Optional<ItemRow> findById(long id) {
        List<ItemRow> rows = jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE id = ?",
                (rs, n) -> map(rs), id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Transactional
    public int confirmProject(long id, long version) {
        int changed = jdbc.update("UPDATE graph_claim SET layer = 'L1', evidence_level = 'explicit', "
                + "source = 'manual', version = version + 1, updated_at = ? "
                + "WHERE id = ? AND version = ? AND owner = 'PROJECT' AND layer = 'L3' AND status = 'active'",
                System.currentTimeMillis(), id, version);
        if (changed == 0) { throw new IllegalStateException("项目条目版本冲突"); }
        var it = findById(id).orElseThrow();
        String fp = MemoryVocabulary.fingerprint(it.owner(), it.projectId(), it.agentId(), it.domain(), it.scope(), it.body());
        jdbc.update("UPDATE graph_claim SET fingerprint = ? WHERE id = ?", fp, id);
        audit(id, "confirm", null, AuditJson.kv("layer", "L1", "version", version + 1, "body", it.body()), "人工确认项目事实");
        return changed;
    }

    public boolean hasSessionEvidence(MemoryExec exec, long claim) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM graph_support s JOIN graph_episode e ON e.id=s.episode_id
                  WHERE s.claim_id=? AND e.status='active' AND e.identity='REAL' AND e.source_ref LIKE 'chat_message:%'
                    AND e.session_id=? AND e.project_id IS ? AND e.agent_id=?)
                """, Boolean.class, claim, exec.sessionId(), exec.projectId(), exec.agentOrBuiltin()));
    }

    /** 按幂等指纹查仍有效（active/conflicted）的条目 */
    public Optional<ItemRow> findByFingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            return Optional.empty();
        }
        List<ItemRow> rows = jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE fingerprint = ? "
                        + "AND status IN ('active','conflicted') ORDER BY id DESC LIMIT 1",
                (rs, n) -> map(rs), fingerprint);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public List<ItemRow> byIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE id IN (" + in + ")",
                (rs, n) -> map(rs));
    }

    /** 全部条目（含已取代 / 已过期；记忆管理页用），新建在前 */
    public List<ItemRow> listAll() {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim ORDER BY id DESC", (rs, n) -> map(rs));
    }

    /** 仅查询可被会话回退撤回的非知识库条目（跳过已撤销与 Document KG） */
    public List<ItemRow> listRetractablePersonal() {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim "
                        + "WHERE status <> 'revoked' "
                        + "AND COALESCE(owner,'') <> 'KNOWLEDGE' "
                        + "AND COALESCE(source_kind,'') <> 'project_document' "
                        + "ORDER BY id DESC",
                (rs, n) -> map(rs));
    }

    public List<ItemRow> listByScope(String scope) {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE scope = ? ORDER BY id DESC",
                (rs, n) -> map(rs), scope);
    }

    /** 仍有效的个人记忆条目（未取代、未过期，排除文档知识图谱与内部元数据），新建在前 */
    public List<ItemRow> active(int limit) {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE status = 'active' "
                        + "AND superseded_by IS NULL AND (valid_until IS NULL OR valid_until > ?) "
                        + "AND COALESCE(owner,'') <> 'KNOWLEDGE' "
                        + "AND COALESCE(source_kind,'') NOT IN ('project_document','system_anchor','graph_metadata') "
                        + "ORDER BY id DESC LIMIT ?",
                (rs, n) -> map(rs), System.currentTimeMillis(), limit);
    }

    /** 某 scope 下仍有效的条目 */
    public List<ItemRow> activeByScope(String scope, int limit) {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE scope = ? AND status = 'active' "
                        + "AND superseded_by IS NULL AND (valid_until IS NULL OR valid_until > ?) "
                        + "ORDER BY id DESC LIMIT ?",
                (rs, n) -> map(rs), scope, System.currentTimeMillis(), limit);
    }

    /** id 大于游标的仍有效条目（语义巩固增量扫描用，控 LLM 成本） */
    public List<ItemRow> activeSince(long fromIdExclusive, int limit) {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE id > ? AND status = 'active' "
                        + "AND superseded_by IS NULL AND (valid_until IS NULL OR valid_until > ?) "
                        + "ORDER BY id LIMIT ?",
                (rs, n) -> map(rs), fromIdExclusive, System.currentTimeMillis(), limit);
    }

    /**
     * 作用域可见读（memory-v5 §5.2 / memory-v6 §8.1）：谓词 R1–R6 由 {@link MemoryPolicy} 提供
     * （**唯一来源**），在 SQL 里直接编码，只返回当前作用域有权读到、且仍有效的条目。
     * **禁止先全量召回再在 Java 里过滤**——那是 v2 的漏洞（agent 私有记忆实际不存在、画像被所有会话注入）。
     *
     * @param exec  执行作用域；null = 无作用域（退化为「只读 USER 画像」，绝不读全量）
     * @param scope 可空 = 全部 scope
     */
    public List<ItemRow> visible(MemoryExec exec, String scope, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM graph_claim WHERE ")
                .append(MemoryPolicy.visibleSql("graph_claim"));
        List<Object> args = new ArrayList<>(MemoryPolicy.visibleArgs(exec));
        if (scope != null && !scope.isBlank()) {
            sql.append(" AND scope = ?");
            args.add(scope);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, n) -> map(rs), args.toArray());
    }

    /** 画像只读全局有效条目，不通过人工作用域放宽状态或私有范围。 */
    public List<ItemRow> activeProfiles(MemoryExec exec) {
        var args = new ArrayList<>(MemoryPolicy.visibleArgs(exec));
        args.add(exec.userId());
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE " + MemoryPolicy.visibleSql("graph_claim")
                + " AND owner='USER' AND scope='profile' AND domain='USER_PROFILE' AND layer='L1'"
                + " AND status='active' AND (user_id IS NULL OR user_id=?) ORDER BY updated_at DESC, id DESC",
                (rs, n) -> map(rs), args.toArray());
    }

    /** Search the whole authorized history before limiting candidates. SQLite FTS is a rebuildable index. */
    public List<ItemRow> keywordCandidates(MemoryExec exec,String scope,String query,int limit) {
        return keywordCandidates(exec,scope,query,limit,null,null,null);
    }

    public List<ItemRow> keywordCandidates(MemoryExec exec,String scope,String query,int limit,Long from,Long to,String kind) {
        if(query==null || query.isBlank() || limit<=0) return List.of();
        var parsed = cc.ginpika.rukksh.ai.core.util.QueryTerms.parse(query);
        List<String> terms = cc.ginpika.rukksh.ai.core.util.QueryTerms.ftsTrigramTerms(query, 18);
        if (graph != null && !terms.isEmpty()) {
            String match = terms.stream()
                    .map(t -> "\"" + t.replace("\"", "\"\"") + "\"")
                    .collect(Collectors.joining(" OR "));
            List<Object> args = new ArrayList<>();
            args.add(match);
            StringBuilder sql = new StringBuilder(
                    "SELECT graph_claim.* FROM graph_claim "
                            + "JOIN (SELECT rowid AS match_id, bm25(graph_claim_fts) AS rank "
                            + "FROM graph_claim_fts WHERE graph_claim_fts MATCH ?) hits ON hits.match_id = graph_claim.id WHERE ")
                    .append(MemoryPolicy.visibleSql("graph_claim", from != null || to != null));
            args.addAll(MemoryPolicy.visibleArgs(exec));
            sql.append(cc.ginpika.rukksh.ai.memory.MemoryTime.filter(from, to, kind, args));
            if (scope != null && !scope.isBlank()) {
                sql.append(" AND scope = ?");
                args.add(scope);
            }
            sql.append(" ORDER BY hits.rank, graph_claim.id DESC LIMIT ?");
            args.add(limit);
            List<ItemRow> ftsHits = jdbc.query(sql.toString(), (r, n) -> map(r), args.toArray());
            if (!ftsHits.isEmpty() || parsed.cnRuns().isEmpty()) {
                return ftsHits;
            }
        }
        List<String> fallbacks = cc.ginpika.rukksh.ai.core.util.QueryTerms.fallbackSubstrings(query, 6);
        if (fallbacks.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder like = new StringBuilder("(");
        for (int i = 0; i < fallbacks.size(); i++) {
            if (i > 0) like.append(" OR ");
            like.append("instr(lower(COALESCE(title,'')||' '||body), lower(?)) > 0");
            args.add(fallbacks.get(i));
        }
        like.append(")");
        StringBuilder sql = new StringBuilder("SELECT graph_claim.* FROM graph_claim WHERE ")
                .append(like).append(" AND ")
                .append(MemoryPolicy.visibleSql("graph_claim", from != null || to != null));
        args.addAll(MemoryPolicy.visibleArgs(exec));
        sql.append(cc.ginpika.rukksh.ai.memory.MemoryTime.filter(from, to, kind, args));
        if (scope != null && !scope.isBlank()) {
            sql.append(" AND scope = ?");
            args.add(scope);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (r, n) -> map(r), args.toArray());
    }

    /** Filter the full authorized history by event time, never by ingestion time. */
    public List<ItemRow> temporalCandidates(MemoryExec exec, String scope, Long from, Long to, String kind, int limit) {
        var args = new ArrayList<Object>(MemoryPolicy.visibleArgs(exec));
        String sql = "SELECT " + COLS + " FROM graph_claim WHERE " + MemoryPolicy.visibleSql("graph_claim",from!=null || to!=null)
                + cc.ginpika.rukksh.ai.memory.MemoryTime.filter(from, to, kind, args);
        if (scope != null && !scope.isBlank()) { sql += " AND scope=?"; args.add(scope); }
        sql += " ORDER BY json_extract(temporal_json,'$.start') DESC,id DESC LIMIT ?";
        args.add(limit);
        return jdbc.query(sql, (r,n)->map(r), args.toArray());
    }

    public void setTemporal(long id, cc.ginpika.rukksh.ai.memory.MemoryTime.Frame time) {
        jdbc.update("UPDATE graph_claim SET temporal_json=?,valid_at=?,invalid_at=? WHERE id=?",
                cc.ginpika.rukksh.ai.memory.MemoryTime.encode(time), time.start(),
                "state".equals(time.kind()) ? time.end() : null, id);
    }

    public Optional<ItemRow> historicalById(MemoryExec exec,long id) {
        var args=new ArrayList<Object>(MemoryPolicy.visibleArgs(exec)); args.add(id);
        return jdbc.query("SELECT "+COLS+" FROM graph_claim WHERE "+MemoryPolicy.visibleSql("graph_claim",true)+" AND id=?",
                (r,n)->map(r),args.toArray()).stream().findFirst();
    }

    public record RelatedItem(ItemRow item, int hop) {}

    /** 两跳图谱关联扩展：返回关联记忆条目及其跳数（1=直连实体，2=二跳联想实体）。 */
    public List<RelatedItem> relatedWithHops(MemoryExec exec, List<Long> seeds, int limit) {
        if (graph == null || seeds == null || seeds.isEmpty() || limit <= 0) {
            return List.of();
        }
        java.util.Map<Long, Integer> hops = graph.relatedWithHops(exec, seeds, limit);
        if (hops.isEmpty()) {
            // 小图的相邻条目可能全都已是召回种子。保留原有的一跳补分行为。
            return byIds(graph.related(exec, seeds, limit)).stream().map(row -> new RelatedItem(row, 1)).toList();
        }
        List<ItemRow> rows = byIds(new ArrayList<>(hops.keySet()));
        List<RelatedItem> out = new ArrayList<>(rows.size());
        for (ItemRow row : rows) {
            Integer hop = hops.get(row.id());
            if (hop != null) {
                out.add(new RelatedItem(row, hop));
            }
        }
        return out;
    }
    public Object evidence(MemoryExec exec,long id,int offset,int limit) {
        if(graph==null) throw new IllegalStateException("记忆证据图谱不可用");
        return graph.evidence(exec,id,offset,limit);
    }

    // ---------------------------------------------------------------- 双时态点查（memory-v6 §12.4）

    /**
     * 点查「{@code at} 时刻仍有效」的条目（双时态，T7）：有效区间 {@code [valid_at, invalid_at)}
     * 覆盖该时刻即算有效——旧值被取代时只**关闭有效期**，所以历史时刻照样查得到。
     */
    public List<ItemRow> protectedVisible(MemoryExec exec) {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE "
                + MemoryPolicy.visibleSql("graph_claim")
                + " AND (pinned = 1 OR retention = 'pinned' OR owner = 'USER' "
                + "OR scope IN ('directive','open_issue')) ORDER BY id",
                (rs, n) -> map(rs), MemoryPolicy.visibleArgs(exec).toArray())
                .stream().filter(ItemRow::alwaysRecall).toList();
    }

    public Optional<ItemRow> visibleById(MemoryExec exec, long id) {
        List<Object> args = new ArrayList<>(MemoryPolicy.visibleArgs(exec)); args.add(id);
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE "
                + MemoryPolicy.visibleSql("graph_claim") + " AND id = ?",
                (rs, n) -> map(rs), args.toArray()).stream().findFirst();
    }

    public List<ItemRow> episodesForRetention() {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE scope = 'episode' "
                + "AND status = 'active' ORDER BY id DESC", (rs, n) -> map(rs));
    }

    public int archiveTask(MemoryExec exec, long before) {
        return jdbc.update("UPDATE graph_claim SET status='archived', version=COALESCE(version,0)+1, updated_at=? "
                + "WHERE layer='L3' AND status='active' AND created_at <= ? AND project_id IS ? "
                + "AND (session_id = ? OR task_id = ?)", System.currentTimeMillis(), before,
                exec.projectId(), exec.sessionId(), exec.taskId());
    }

    private static String closureKey(String project, String session) { return "closed:" + project + ":" + session; }

    @Transactional
    public void closeSession(MemoryExec exec) {
        if (exec.sessionId() == null) { throw new IllegalArgumentException("收尾须绑定会话"); }
        long now = System.currentTimeMillis();
        new MemoryCursorStore(jdbc).set(closureKey(exec.projectId(), exec.sessionId()), now);
        archiveTask(exec, now);
    }

    @Transactional
    public void closeTask(MemoryExec exec) {
        if (exec.taskId() == null) { throw new IllegalArgumentException("收尾须绑定任务"); }
        long now = System.currentTimeMillis();
        new MemoryCursorStore(jdbc).set("closed-task:" + exec.taskId(), now);
        archiveTask(exec, now);
    }

    public boolean authorityConflict(String owner, String project, String scope, String title, String body) {
        if (title == null || title.isBlank()) { return false; }
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM graph_claim WHERE owner=? AND project_id IS ? "
                + "AND scope=? AND title=? AND body<>? AND layer='L1' AND status='active' "
                + "AND superseded_by IS NULL AND (valid_until IS NULL OR valid_until>?)",
                Integer.class, owner, project, scope, title, body, System.currentTimeMillis());
        return count != null && count > 0;
    }

    public void recordControl(long itemId, String op, String note) {
        audit(itemId, op, null, AuditJson.kv("note", note), null);
    }

    public List<ItemRow> asOf(long at, int limit) {
        return jdbc.query("SELECT " + COLS + " FROM graph_claim "
                        + "WHERE status <> 'revoked' "
                        + "AND COALESCE(identity,'') <> 'FICTION' "
                        + "AND COALESCE(owner,'') <> 'KNOWLEDGE' "
                        + "AND COALESCE(source_kind,'') NOT IN ('project_document','system_anchor','graph_metadata') "
                        + "AND COALESCE(valid_at, created_at) <= ? AND (invalid_at IS NULL OR invalid_at > ?) "
                        + "ORDER BY id DESC LIMIT ?",
                (rs, n) -> map(rs), at, at, Math.max(1, limit));
    }

    /**
     * 取代链（memory-v6 §12.4）：返回该条目所在链条，按 **旧 → 新** 排序。
     * 向前找「我取代了谁」（{@code superseded_by} 指向我），向后沿 {@code superseded_by} 走；
     * 两侧各设 50 步上限，防止脏数据成环。
     */
    public List<ItemRow> history(long id) {
        ItemRow current = findById(id).orElse(null);
        if (current == null) {
            return List.of();
        }
        List<ItemRow> older = new ArrayList<>();
        ItemRow prev = predecessorOf(current.id());
        for (int i = 0; prev != null && i < 50; i++) {
            older.add(0, prev);
            prev = predecessorOf(prev.id());
        }
        List<ItemRow> chain = new ArrayList<>(older);
        ItemRow next = current;
        for (int i = 0; next != null && i < 50; i++) {
            chain.add(next);
            Long sid = next.supersededBy();
            next = sid == null ? null : findById(sid).orElse(null);
        }
        return chain;
    }

    /** 取代了 {@code id} 的那条（旧的一侧）；没有则空 */
    private ItemRow predecessorOf(long id) {
        List<ItemRow> rows = jdbc.query("SELECT " + COLS + " FROM graph_claim WHERE superseded_by = ? "
                + "ORDER BY id DESC LIMIT 1", (rs, n) -> map(rs), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 显式遗忘（purge）的候选收窄（memory-v6 §12.5）：按条件组合过滤，供「先预览后执行」两条路径共用。
     * 全部条件可空；都不给则返回最近 {@code limit} 条可遗忘的记忆。
     */
    public List<ItemRow> findForPurge(Collection<Long> ids, String owner, String agentId,
                                      String projectId, String scope, Long before, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM graph_claim"
                + " WHERE COALESCE(owner,'') <> 'KNOWLEDGE'"
                + " AND COALESCE(source_kind,'') NOT IN ('project_document','system_anchor','graph_metadata')");
        List<Object> args = new ArrayList<>();
        if (ids != null && !ids.isEmpty()) {
            sql.append(" AND id IN (").append(ids.stream().map(x -> "?")
                    .collect(Collectors.joining(","))).append(')');
            args.addAll(ids);
        }
        if (owner != null && !owner.isBlank()) {
            sql.append(" AND owner = ?");
            args.add(owner);
        }
        if (agentId != null && !agentId.isBlank()) {
            sql.append(" AND agent_id = ?");
            args.add(agentId);
        }
        if (projectId != null && !projectId.isBlank()) {
            sql.append(" AND project_id = ?");
            args.add(projectId);
        }
        if (scope != null && !scope.isBlank()) {
            sql.append(" AND scope = ?");
            args.add(scope);
        }
        if (before != null) {
            sql.append(" AND created_at < ?");
            args.add(before);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(Math.max(1, limit));
        return jdbc.query(sql.toString(), (rs, n) -> map(rs), args.toArray());
    }

    // ---------------------------------------------------------------- 更新（乐观锁）

    /** 确认画像沿用原 ID 和证据，版本锁、向量失效与变更审计复用通用编辑流程。 */
    @Transactional
    public void confirmProfile(ItemRow row, String title, String body, Long until, long version) {
        if (!"USER".equals(row.owner()) || !"profile".equals(row.scope()) || !"active".equals(row.status())
                || updateContentCas(row.id(), title, body, version) != 1) {
            throw cc.ginpika.rukksh.shared.error.DomainException.conflict("画像已变更或与已有内容重复，请刷新后重试");
        }
        jdbc.update("""
                UPDATE graph_claim SET source_kind='real', evidence_level='explicit', identity='REAL',
                  retention=?, valid_until=?, expires_soft=NULL, invalid_at=NULL, temporal_json=NULL, valid_at=?
                WHERE id=?
                """, row.pinned() ? "pinned" : until == null ? "long" : "normal", until, System.currentTimeMillis(), row.id());
        audit(row.id(), "confirm_profile", AuditJson.kv("source", row.source(), "validUntil", row.validUntil()),
                AuditJson.kv("source", SOURCE_MANUAL, "validUntil", until), "用户确认画像");
    }

    /** 编辑标题 / 正文（人工）：来源标记为 manual，version 自增（无锁，管理页单写者场景） */
    @Transactional
    public int updateContent(long id, String title, String body) {
        ItemRow old = findById(id).orElseThrow();
        return updateContentCas(id, title, body, old.version() == null ? 0 : old.version(), SOURCE_MANUAL);
    }

    /**
     * 乐观锁更新：仅当当前 version 等于期望值才更新（memory-v5 §5.3）。
     *
     * @return 受影响行数；0 = 版本冲突（调用方应返回 409、不得覆盖）
     */
    public int updateContentCas(long id, String title, String body, long expectedVersion) {
        return updateContentCas(id, title, body, expectedVersion, SOURCE_MANUAL);
    }

    /**
     * 同 {@link #updateContentCas(long, String, String, long)}，但可指定来源：人工编辑用
     * {@link #SOURCE_MANUAL}，Agent 主动改写用 {@link #SOURCE_AUTO}（审计条目里另有 actor 区分）。
     */
    @Transactional
    public int updateContentCas(long id, String title, String body, long expectedVersion, String source) {
        return updateContentCas(id, title, body, expectedVersion, source, null);
    }

    /** 乐观锁改写正文，保留既有双时态（或用新时间框刷新），同时清理旧语义三元组避免图谱事实残留。 */
    @Transactional
    public int updateContentCas(long id, String title, String body, long expectedVersion, String source,
                                cc.ginpika.rukksh.ai.memory.MemoryTime.Frame newTime) {
        ItemRow old = findById(id).orElseThrow();
        MemoryExec caller = MemoryScopeCtx.get();
        if (SCOPE_DIRECTIVE.equals(old.scope()) && !manualDirectiveWrite(caller, source)) {
            throw new IllegalArgumentException("全局规则须由用户编辑");
        }
        if ("project_document".equals(old.sourceKind())) {
            throw new IllegalArgumentException("项目文档为不可变版本，请通过项目知识入口保存新版本");
        }
        String fp = MemoryVocabulary.fingerprint(old.owner(), old.projectId(), old.agentId(), old.domain(),
                old.scope(), body, old.layer(), old.sessionId(), old.taskId());
        // 避免与另一条活跃条目撞唯一索引 uq_memory_item_fp 导致整批提炼回滚
        var conflict = findByFingerprint(fp).filter(row -> row.id() != id);
        if (conflict.isPresent()) {
            MemoryMetrics.writeConflict();
            return 0;
        }
        long now = System.currentTimeMillis();
        int n;
        if (newTime != null) {
            n = jdbc.update("UPDATE graph_claim SET title = ?, body = ?, source = ?, "
                            + "fingerprint = ?, temporal_json = ?, valid_at = ?, invalid_at = ?, "
                            + "version = COALESCE(version,0) + 1, updated_at = ? WHERE id = ? AND COALESCE(version,0) = ?",
                    title, body, source, fp, cc.ginpika.rukksh.ai.memory.MemoryTime.encode(newTime),
                    newTime.start(), newTime.end(), now, id, expectedVersion);
        } else {
            n = jdbc.update("UPDATE graph_claim SET title = ?, body = ?, source = ?, "
                            + "fingerprint = ?, version = COALESCE(version,0) + 1, updated_at = ? WHERE id = ? AND COALESCE(version,0) = ?",
                    title, body, source, fp, now, id, expectedVersion);
        }
        if (n == 0) {
            /* 乐观锁挡住了一次覆盖（I9）：调用方应回 409，不得退化为 last-write-wins */
            MemoryMetrics.writeConflict();
        } else {
            jdbc.update("DELETE FROM memory_item_embedding WHERE item_id = ?", id);
            if (graph != null) {
                // 正文变化后清理该条目原抽出的语义图边，避免旧三元组（如「后端-使用-MySQL」）永久中毒残留
                jdbc.update("DELETE FROM graph_relation WHERE claim_id = ?", id);
                graph.bind(id);
            }
            audit(id, "update", AuditJson.kv("version", expectedVersion, "title", old.title(), "body", old.body()),
                    AuditJson.kv("version", expectedVersion + 1, "title", title, "body", body, "source", source),
                    SOURCE_AUTO.equals(source) ? "Agent 主动改写" : null);
        }
        return n;
    }

    private static boolean manualDirectiveWrite(MemoryExec caller, String source) {
        return caller != null && caller.human() && caller.identityOrInferred() == MemoryIdentity.REAL
                && SOURCE_MANUAL.equals(source);
    }

    /** 取代：old 被 new 取代（old 不再参与召回），同时置 status=superseded、关闭有效期（双时态） */
    public int supersede(long oldId, long newId) {
        ItemRow next=findById(newId).orElseThrow();
        var nextTime=cc.ginpika.rukksh.ai.memory.MemoryTime.decode(next.temporalJson());
        long ended=nextTime!=null && "state".equals(nextTime.kind()) && nextTime.start()!=null
                ? nextTime.start() : System.currentTimeMillis();
        int n = jdbc.update("UPDATE graph_claim SET superseded_by = ?, status = 'superseded', "
                        + "invalid_at = ?, expired_at=?, temporal_json=CASE WHEN json_extract(temporal_json,'$.kind')='state' THEN json_set(temporal_json,'$.end',?) ELSE temporal_json END, "
                        + "version=COALESCE(version,0)+1, updated_at = ? "
                        + "WHERE id = ?",
                newId, ended, System.currentTimeMillis(), ended, System.currentTimeMillis(), oldId);
        if (n > 0) {
            long now = System.currentTimeMillis();
            jdbc.update("UPDATE memory_edge SET invalid_at = ?, expired_at = ? WHERE source_item = ? AND invalid_at IS NULL",
                    ended, now, oldId);
            audit(oldId, "supersede", AuditJson.kv("status", "active"),
                    AuditJson.kv("supersededBy", newId, "status", "superseded"), null);
        }
        return n;
    }

    /** 置冲突（并发写冲突时保留双方，交由人工/巩固裁决） */
    public int markConflicted(long id) {
        int n = jdbc.update("UPDATE graph_claim SET status = 'conflicted', updated_at = ? WHERE id = ?",
                System.currentTimeMillis(), id);
        if (n > 0) {
            audit(id, "status", null, AuditJson.kv("status", "conflicted"),
                    "并发写入冲突，保留双方待裁决");
        }
        return n;
    }

    /** 置状态（archived / revoked / expired 等），version 自增；revoked 时同步清除 FTS5 与向量残留 */
    public int setStatus(long id, String status) {
        int n = jdbc.update("UPDATE graph_claim SET status = ?, version = COALESCE(version,0) + 1, "
                + "updated_at = ? WHERE id = ?", status, System.currentTimeMillis(), id);
        if (n > 0) {
            if (MemoryVocabulary.STATUS_REVOKED.equals(status)) {
                jdbc.update("DELETE FROM memory_item_embedding WHERE item_id = ?", id);
                if (graph != null) {
                    jdbc.update("DELETE FROM graph_claim_fts WHERE rowid = ?", id);
                }
            }
            audit(id, "status", null, AuditJson.kv("status", status), null);
        }
        return n;
    }

    /** 提升落地（memory-v6 §9.3）：改 layer 并记来源凭据 {@code promoted_from}（L4/L1 的可追溯来源） */
    @Transactional
    public int promoteLayer(long id, String layer, long promotionId) {
        ItemRow old = findById(id).orElseThrow();
        String bad = MemoryPolicy.violation(old.owner(), old.domain(), layer, old.projectId(),
                old.agentId(), old.sessionId(), old.taskId());
        if (bad != null) { throw new IllegalArgumentException(bad); }
        String fp = MemoryVocabulary.fingerprint(old.owner(), old.projectId(), old.agentId(), old.domain(),
                old.scope(), old.body(), layer, old.sessionId(), old.taskId());
        int n = jdbc.update("UPDATE graph_claim SET layer = ?, promoted_from = ?, fingerprint = ?, "
                        + "version = COALESCE(version,0) + 1, updated_at = ? WHERE id = ? AND COALESCE(version,0) = ?",
                layer, promotionId, fp, System.currentTimeMillis(), id, old.version() == null ? 0 : old.version());
        if (n > 0) {
            audit(id, "promote", null, AuditJson.kv("layer", layer, "promotionId", promotionId), null);
        }
        return n;
    }

    /** 物理删除条目及其投影与授权记录。 */
    @Transactional
    public int delete(long id) {
        int n = deleteClaims("id = ?", id);
        if (n > 0) {
            audit(id, "purge", null, null, "物理删除（管理页）");
        }
        return n;
    }

    /** 清理知识图谱的条目，保留其他归属的条目。 */
    @Transactional
    public void clearKnowledgeClaims() {
        deleteClaims("owner = 'KNOWLEDGE'");
    }

    private int deleteClaims(String predicate, Object... args) {
        String where = predicate.isEmpty() ? "" : " WHERE " + predicate;
        String claimIds = "(SELECT id FROM graph_claim" + where + ")";
        jdbc.update("DELETE FROM memory_item_embedding WHERE item_id IN " + claimIds, args);
        jdbc.update("DELETE FROM memory_share WHERE item_id IN " + claimIds, args);
        jdbc.update("DELETE FROM memory_handoff WHERE item_id IN " + claimIds, args);
        jdbc.update("UPDATE memory_edge SET source_item = NULL WHERE source_item IN " + claimIds, args);
        // Newer document versions keep their body in the linked claim and need it copied before unlinking.
        jdbc.update("""
                UPDATE project_document
                SET content = CASE WHEN content = '' THEN (SELECT body FROM graph_claim WHERE id = graph_claim_id) ELSE content END,
                    graph_claim_id = NULL
                WHERE graph_claim_id IN
                """ + claimIds, args);
        jdbc.update("DELETE FROM graph_relation WHERE claim_id IN " + claimIds, args);
        jdbc.update("DELETE FROM graph_support WHERE claim_id IN " + claimIds, args);
        jdbc.update("DELETE FROM graph_claim_fts WHERE rowid IN " + claimIds, args);
        return jdbc.update("DELETE FROM graph_claim" + where, args);
    }

    /** 固定 / 取消固定（人工）：固定的条目强制注入，不受相关性门控过滤 */
    public int setPinned(long id, boolean pinned) {
        int changed = jdbc.update("UPDATE graph_claim SET pinned = ?, retention = ?, version=COALESCE(version,0)+1, updated_at = ? WHERE id = ?",
                pinned ? 1 : 0, pinned ? MemoryVocabulary.RETENTION_PINNED : MemoryVocabulary.RETENTION_NORMAL,
                System.currentTimeMillis(), id);
        if (changed > 0) { recordControl(id, "pin", Boolean.toString(pinned)); }
        return changed;
    }

    /** 清空全部条目（先删向量投影，再删正本）——设置页「重置记忆」用 */
    @Transactional
    public int clearAll() {
        return clearAll(true);
    }

    /** Memory v7：批量记录召回命中热度（不碰 version 也不写 revision，零缓存击穿） */
    public void touchAccess(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        String in = ids.stream().filter(id -> id != null && id > 0)
                .map(String::valueOf).collect(Collectors.joining(","));
        if (in.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE graph_claim SET access_count = COALESCE(access_count, 0) + 1, "
                + "last_accessed_at = ? WHERE id IN (" + in + ")", now);
    }

    /** Memory v8：动态更新显著性（salience ∈ [0.05, 1.0]，激活演化打分与睡眠归档信号） */
    public void updateSalience(long id, double salience) {
        double clamped = Math.max(0.05d, Math.min(1.0d, salience));
        jdbc.update("UPDATE graph_claim SET salience = ? WHERE id = ?", clamped, id);
    }

    /** Memory v8：重复确认软偏好时续期 valid_until 并提升显著性（不刷 version 破坏缓存） */
    public void renewPreference(long id, long newValidUntil, double salience) {
        double clamped = Math.max(0.05d, Math.min(1.0d, salience));
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE graph_claim SET valid_until = ?, salience = ?, updated_at = ? "
                + "WHERE id = ? AND status = 'active'", newValidUntil, clamped, now, id);
    }

    /** Memory v8 睡眠清理：将已过期的活跃条目显式置为 expired 并清理 FTS5 与向量残留 */
    @Transactional
    public int expireDueItems(long now) {
        List<Long> due = jdbc.query(
                "SELECT id FROM graph_claim WHERE status = 'active' AND valid_until IS NOT NULL AND valid_until <= ? "
                        + "AND COALESCE(pinned, 0) = 0 AND COALESCE(owner, '') <> 'KNOWLEDGE'",
                (rs, n) -> rs.getLong(1), now);
        if (due.isEmpty()) {
            return 0;
        }
        for (Long id : due) {
            jdbc.update("UPDATE graph_claim SET status = 'expired', version = COALESCE(version,0) + 1, updated_at = ? WHERE id = ?",
                    now, id);
            jdbc.update("DELETE FROM memory_item_embedding WHERE item_id = ?", id);
            if (graph != null) {
                jdbc.update("DELETE FROM graph_claim_fts WHERE rowid = ?", id);
            }
        }
        return due.size();
    }

    /** Memory v7 睡眠整合：将长期零访问、低显著性、非受保护的陈旧情景归档（不物理删除） */
    public int archiveStaleEpisodes(long olderThanMs, double maxSalience) {
        long now = System.currentTimeMillis();
        return jdbc.update("UPDATE graph_claim SET status = 'archived', updated_at = ? "
                + "WHERE status = 'active' AND scope IN ('episode','checkpoint') "
                + "AND COALESCE(pinned, 0) = 0 AND COALESCE(owner,'') <> 'USER' "
                + "AND COALESCE(access_count, 0) = 0 AND COALESCE(salience, 0.5) <= ? "
                + "AND updated_at < ?", now, maxSalience, olderThanMs);
    }

    /** 清空个人记忆条目：物理隔离保障——仅清个人/项目/Agent 记忆，绝不误删文档知识图谱（owner='KNOWLEDGE'）与项目文档正本！ */
    @Transactional
    public int clearAll(boolean preserveProjectDocuments) {
        String predicate = preserveProjectDocuments
                ? "COALESCE(source_kind,'') <> 'project_document' AND COALESCE(owner,'') <> 'KNOWLEDGE'"
                : "";
        int deleted = deleteClaims(predicate);
        jdbc.update("DELETE FROM memory_item_embedding WHERE item_id NOT IN (SELECT id FROM graph_claim)");
        if (graph != null) {
            jdbc.update("DELETE FROM graph_relation WHERE claim_id IS NOT NULL AND claim_id NOT IN (SELECT id FROM graph_claim)");
            jdbc.update("DELETE FROM graph_support WHERE claim_id NOT IN (SELECT id FROM graph_claim)");
            jdbc.update("DELETE FROM graph_claim_fts");
            for (long id : jdbc.query("SELECT id FROM graph_claim", (r, n) -> r.getLong(1))) {
                graph.bind(id);
            }
            jdbc.update("DELETE FROM graph_ingest_job");
            jdbc.update("DELETE FROM graph_episode WHERE id NOT IN (SELECT episode_id FROM graph_support)");
        }
        return deleted;
    }

    static ItemRow map(ResultSet rs) throws SQLException {
        int accessCount = 0;
        Long lastAccessedAt = null;
        double salience = 0.5;
        try {
            accessCount = rs.getInt("access_count");
            lastAccessedAt = nullableLong(rs, "last_accessed_at");
            double s = rs.getDouble("salience");
            if (!rs.wasNull()) {
                salience = s;
            }
        } catch (SQLException ignored) {
            // 兼容尚未补列的极老测试库
        }
        return new ItemRow(rs.getLong("id"), rs.getString("agent_id"), rs.getString("scope"),
                rs.getString("title"), rs.getString("body"), rs.getDouble("confidence"),
                rs.getString("source"), rs.getInt("pinned") != 0, rs.getLong("valid_from"),
                nullableLong(rs, "valid_until"), nullableLong(rs, "superseded_by"),
                rs.getString("source_refs"), rs.getLong("created_at"), rs.getLong("updated_at"),
                rs.getString("user_id"), rs.getString("owner"), rs.getString("domain"),
                rs.getString("layer"), rs.getString("project_id"), rs.getString("session_id"),
                nullableLong(rs, "task_id"), rs.getString("producer_agent"), rs.getString("source_kind"),
                rs.getString("evidence_level"), rs.getString("status"), rs.getString("retention"),
                nullableLong(rs, "version"), rs.getString("fingerprint"), nullableLong(rs, "valid_at"),
                nullableLong(rs, "invalid_at"), nullableLong(rs, "learned_at"),
                nullableLong(rs, "expired_at"), rs.getString("identity"),
                nullableLong(rs, "promoted_from"), nullableLong(rs, "expires_soft"), rs.getString("temporal_json"),
                accessCount, lastAccessedAt, salience);
    }

    /** 可空整数列：NULL 返回 null，否则返回 long（SQLite 的 INTEGER 取原值） */
    private static Long nullableLong(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }
}
