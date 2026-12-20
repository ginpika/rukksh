package cc.ginpika.rukksh.ai.memory.evolution;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.util.QueryTerms;
import cc.ginpika.rukksh.ai.memory.MemoryEvidence;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Scoped procedural knowledge. Only an explicit human review grants authority. */
@Repository
public class CognitiveEvolutionStore {
    private cc.ginpika.rukksh.ai.core.util.SemanticRanker ranker =
            cc.ginpika.rukksh.ai.core.util.SemanticRanker.DISABLED;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRanker(cc.ginpika.rukksh.ai.core.util.SemanticRanker ranker) {
        this.ranker = ranker;
    }


    public static final String KIND_PLAYBOOK = "playbook";
    public static final String KIND_ANTI_PATTERN = "anti_pattern";
    public static final String KIND_COMMUNICATION = "communication";
    public static final String KIND_SELF_INSIGHT = "self_insight";
    public static final Set<String> VALID_KINDS = Set.of(
            KIND_PLAYBOOK, KIND_ANTI_PATTERN, KIND_COMMUNICATION, KIND_SELF_INSIGHT);

    public static final String STATUS_HYPOTHESIS = "hypothesis";
    public static final String STATUS_VALIDATED = "validated";
    public static final String STATUS_CORE = "core_principle";
    public static final String STATUS_RETIRED = "retired";

    public static final String SIG_TOOL_FAILURE = "tool_failure";
    public static final String SIG_TOOL_RECOVERY = "tool_recovery";
    public static final String SIG_USER_REWIND = "user_rewind";
    public static final String SIG_USER_STEER = "user_steer";
    public static final String SIG_USER_CANCEL = "user_cancel";
    public static final String SIG_SELF_CRITIQUE = "self_critique";

    private static final String LESSON_COLS =
            "id, agent_id, project_id, kind, trigger_hint, principle, verification_hint, status, "
                    + "confidence, salience, helped_count, harmed_count, source_refs, identity, "
                    + "fingerprint, created_at, updated_at, last_applied_at";

    public record LessonRow(long id, String agentId, String projectId, String kind,
                            String triggerHint, String principle, String verificationHint,
                            String status, double confidence, double salience,
                            int helpedCount, int harmedCount, String sourceRefs,
                            String identity, String fingerprint,
                            long createdAt, long updatedAt, Long lastAppliedAt) {
        public boolean isCore() {
            return STATUS_CORE.equals(status);
        }

        public boolean isValidated() {
            return STATUS_VALIDATED.equals(status) || STATUS_CORE.equals(status);
        }
    }

    public record SignalRow(long id, String agentId, String sessionId, String projectId,
                            Long taskId, String signalType, String subject, String detail,
                            boolean processed, long createdAt) {}

    public record SleepOutcome(int promoted, int retired, int immuneLessons, int prunedSignals) {
        public int total() {
            return promoted + retired + immuneLessons + prunedSignals;
        }
    }

    private final JdbcTemplate jdbc;

    public CognitiveEvolutionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.core.MemoryAccess access;

    public record Policy(String mode, int dailyLimit, long dailyTokens, double dailyCost) {}

    public Policy policy(String agent) {
        return jdbc.query("SELECT * FROM agent_autonomy WHERE agent_id=?",
                (rs,n) -> new Policy(rs.getString("mode"), rs.getInt("daily_limit"),
                        rs.getLong("daily_tokens"), rs.getDouble("daily_cost")), agent)
                .stream().findFirst().orElse(new Policy("review", 12, 100000, 5));
    }

    public void configure(String agent, Policy p) {
        if (p == null || p.mode() == null || !Set.of("manual","review","active").contains(p.mode())
                || p.dailyLimit()<0 || p.dailyLimit()>1440 || p.dailyTokens()<0
                || p.dailyTokens()>1_000_000_000L || !Double.isFinite(p.dailyCost()) || p.dailyCost()<0) {
            throw new IllegalArgumentException("自主策略或预算无效");
        }
        jdbc.update("INSERT OR REPLACE INTO agent_autonomy VALUES(?,?,?,?,?)",
                agent,p.mode(),p.dailyLimit(),p.dailyTokens(),p.dailyCost());
    }

    public boolean learning(String agent) {
        return (access == null || access.enabled()) && !"manual".equals(policy(agent).mode());
    }

    public boolean projectEnabled(String agent,String project) {
        return project == null || jdbc.queryForObject("SELECT NOT EXISTS(SELECT 1 FROM lesson_optout WHERE agent_id=? AND project_id=?)",
                Boolean.class,agent,project);
    }

    public void toggle(String agent,String project,boolean enabled) {
        jdbc.update(enabled ? "DELETE FROM lesson_optout WHERE agent_id=? AND project_id=?"
                : "INSERT OR IGNORE INTO lesson_optout VALUES(?,?)",agent,project);
    }

    public List<String> excluded(String agent) {
        return jdbc.queryForList("SELECT project_id FROM lesson_optout WHERE agent_id=?",String.class,agent);
    }

    public List<Map<String,Object>> beats(String agent) {
        return jdbc.queryForList("""
                SELECT b.*,r.agent_count,r.note FROM autonomous_beat b LEFT JOIN heartbeat_run r ON r.id=b.run_id
                WHERE b.agent_id=? ORDER BY b.started_at DESC LIMIT 30
                """,agent);
    }

    public List<Map<String,Object>> lessons(String agent) {
        return jdbc.queryForList("""
                SELECT a.id, a.project_id, a.trigger_hint, a.principle, a.source_refs, a.verification_hint,
                    (SELECT COUNT(*) FROM lesson_vote v WHERE v.lesson_id=a.id AND outcome='helped') helped,
                    (SELECT COUNT(*) FROM lesson_vote v WHERE v.lesson_id=a.id AND outcome='harmed') harmed,
                    CASE WHEN r.lesson_id IS NULL THEN 'hypothesis' ELSE a.status END status, r.note
                FROM agent_lesson a LEFT JOIN lesson_review r ON r.lesson_id=a.id
                WHERE a.agent_id=? AND a.status<>'retired' ORDER BY a.updated_at DESC LIMIT 100
                """,agent);
    }

    public boolean allowed(MemoryExec scope) {
        return scope != null && scope.agentId() != null && !scope.agentId().isBlank()
                && !"__no_memory_scope__".equals(scope.agentId()) && !scope.narrative() && (access == null || access.allowed(scope))
                && learning(scope.agentOrBuiltin()) && projectEnabled(scope.agentOrBuiltin(),scope.projectId());
    }

    public String source(MemoryExec exec) {
        if (exec.taskId() != null) return "task:" + exec.taskId();
        if (exec.turnId() == null || exec.sessionId() == null) return null;
        return jdbc.query("SELECT trigger_id FROM group_turn WHERE turn_id=? AND session_id=?",
                (rs,n)->"chat_message:" + rs.getLong(1), exec.turnId(), exec.sessionId())
                .stream().findFirst().orElse(null);
    }

    public static String evidence(String ref) {
        if (ref == null) return "[]";
        String[] parts = ref.split(":", 2);
        return MemoryEvidence.ref(parts[0], Long.parseLong(parts[1]), null);
    }

    /** 记录或强化一条程序性经验（严格执行虚实防火墙：FICTION 严禁污染现实经验）。 */
    @Transactional
    public Long recordLesson(MemoryExec exec, String kind, String triggerHint, String principle,
                             String verificationHint, String sourceRefs) {
        if (!allowed(exec) || MemoryEvidence.references(sourceRefs).isEmpty()) {
            return null;
        }
        for (String source : MemoryEvidence.references(sourceRefs)) {
            if (jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM memory_retracted_source WHERE ref=?)",
                    Boolean.class,source)) return null;
        }
        String cleanKind = normalizeKind(kind);
        String cleanTrigger = clip(triggerHint, 240);
        String cleanPrinciple = clip(principle, 600);
        if (cleanPrinciple.isBlank()) {
            return null;
        }
        if (cleanTrigger.isBlank()) {
            cleanTrigger = cleanPrinciple.substring(0, Math.min(48, cleanPrinciple.length()));
        }
        String agentId = exec.agentOrBuiltin();
        String projectId = (exec.projectId() == null || exec.projectId().isBlank()) ? null : exec.projectId().trim();
        String fp = fingerprint(agentId, projectId, cleanKind, cleanPrinciple);
        long now = System.currentTimeMillis();
        var existing = findActiveByFingerprint(fp);
        if (existing.isPresent()) {
            LessonRow row = existing.get();
            if (row.isValidated() || MemoryEvidence.references(row.sourceRefs()).containsAll(MemoryEvidence.references(sourceRefs))) return row.id();
            String mergedRefs = MemoryEvidence.merge(row.sourceRefs(), sourceRefs);
            double nextSalience = Math.min(0.98d, row.salience() + 0.08d);
            double nextConf = Math.min(0.95d, row.confidence() + 0.05d);
            jdbc.update("UPDATE agent_lesson SET trigger_hint = ?, verification_hint = COALESCE(NULLIF(?, ''), verification_hint), "
                            + "salience = ?, confidence = ?, source_refs = ?, updated_at = ? WHERE id = ?",
                    cleanTrigger, clip(verificationHint, 300), nextSalience, nextConf, mergedRefs, now, row.id());
            return row.id();
        }
        String refs = sourceRefs == null || sourceRefs.isBlank() ? "[]" : sourceRefs;
        List<Long> ids = jdbc.query(
                "INSERT INTO agent_lesson(agent_id, project_id, kind, trigger_hint, principle, verification_hint, "
                        + "status, confidence, salience, helped_count, harmed_count, source_refs, identity, "
                        + "fingerprint, created_at, updated_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,0,0,?,?,?,?,?) RETURNING id",
                (rs, n) -> rs.getLong(1),
                agentId, projectId, cleanKind, cleanTrigger, cleanPrinciple, clip(verificationHint, 300),
                STATUS_HYPOTHESIS, 0.60d, 0.62d, refs, MemoryIdentity.REAL.name(), fp, now, now);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    /** One observation per independent task. Model feedback cannot confer trust. */
    @Transactional
    public Optional<LessonRow> recordFeedback(MemoryExec scope, long id, boolean helped) {
        if (!allowed(scope)) return Optional.empty();
        String ref = source(scope);
        if (ref == null) return Optional.empty();
        int changed = jdbc.update("""
                INSERT OR IGNORE INTO lesson_vote(lesson_id,source_ref,outcome,created_at)
                SELECT id,?,?,? FROM agent_lesson WHERE id=? AND agent_id=? AND identity='REAL'
                  AND status<>'retired' AND (project_id IS NULL OR project_id IS ?)
                  AND NOT EXISTS (SELECT 1 FROM memory_retracted_source WHERE ref=?)
                """, ref, helped ? "helped" : "harmed", System.currentTimeMillis(), id,
                scope.agentOrBuiltin(),scope.projectId(),ref);
        if (changed == 0) return Optional.empty();
        recount(id);
        return findById(id);
    }

    private void recount(long id) {
        jdbc.update("""
                UPDATE agent_lesson SET
                    helped_count=(SELECT COUNT(*) FROM lesson_vote WHERE lesson_id=? AND outcome='helped'),
                    harmed_count=(SELECT COUNT(*) FROM lesson_vote WHERE lesson_id=? AND outcome='harmed'),
                    last_applied_at=(SELECT max(created_at) FROM lesson_vote WHERE lesson_id=?)
                WHERE id=?
                """, id,id,id,id);
    }

    @Transactional
    public boolean review(String agent, long id, String action, String note) {
        if (action == null) return false;
        if ("correct".equals(action) || "publish".equals(action)) {
            var old = findById(id).filter(l -> l.agentId().equals(agent) && !STATUS_RETIRED.equals(l.status())).orElse(null);
            if (old == null || note == null || note.isBlank() || note.length()>600) return false;
            if ("publish".equals(action)) {
                if (old.projectId()==null || old.principle().equals(note.strip())) return false;
                var scope = MemoryExec.system(agent);
                Long copy = recordLesson(scope,old.kind(),"通用",note,null,old.sourceRefs());
                return copy != null && review(agent,copy,"approve","用户发布的通用原则");
            }
            jdbc.update("DELETE FROM lesson_vote WHERE lesson_id=?",id);
            jdbc.update("UPDATE agent_lesson SET principle=?, fingerprint=? WHERE id=?",
                    note.strip(),fingerprint(agent,old.projectId(),old.kind(),note),id);
        }
        String next = switch (action) {
            case "approve", "correct" -> STATUS_VALIDATED;
            case "core" -> STATUS_CORE;
            case "retire" -> STATUS_RETIRED;
            default -> throw new IllegalArgumentException("经验操作无效");
        };
        long now = System.currentTimeMillis();
        if (jdbc.update("""
                UPDATE agent_lesson SET status=?, updated_at=? WHERE agent_id=? AND id=?
                    AND status<>'retired' AND (?<>'core_principle' OR status='validated')
                """, next,now,agent,id,next) != 1) return false;
        jdbc.update("INSERT OR REPLACE INTO lesson_review VALUES(?,?,?)", id,now,clip(note,500));
        recount(id);
        return true;
    }

    public Optional<LessonRow> findById(long id) {
        List<LessonRow> rows = jdbc.query("SELECT " + LESSON_COLS + " FROM agent_lesson WHERE id = ?",
                (rs, n) -> mapLesson(rs), id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<LessonRow> approved(String agent, String project, int limit) {
        if (!learning(agent) || !projectEnabled(agent,project)) return List.of();
        return jdbc.query("SELECT " + LESSON_COLS + " FROM agent_lesson WHERE agent_id=? "
                + "AND (project_id IS NULL OR project_id IS ?) AND identity='REAL' "
                + "AND status IN ('validated','core_principle') AND id IN (SELECT lesson_id FROM lesson_review) "
                + "ORDER BY status='core_principle' DESC, updated_at DESC LIMIT ?",
                (rs,n)->mapLesson(rs),agent,project,limit);
    }

    public List<LessonRow> listActive(String agentId, String projectId, int limit) {
        if (agentId == null || agentId.isBlank()) {
            return List.of();
        }
        int cap = Math.max(1, Math.min(limit, 100));
        if (projectId == null || projectId.isBlank()) {
            return jdbc.query("SELECT " + LESSON_COLS + " FROM agent_lesson "
                            + "WHERE agent_id = ? AND project_id IS NULL AND status <> ? AND identity = 'REAL' "
                            + "ORDER BY CASE status WHEN 'core_principle' THEN 0 WHEN 'validated' THEN 1 ELSE 2 END, "
                            + "salience DESC, updated_at DESC LIMIT ?",
                    (rs, n) -> mapLesson(rs), agentId, STATUS_RETIRED, cap);
        }
        return jdbc.query("SELECT " + LESSON_COLS + " FROM agent_lesson "
                        + "WHERE agent_id = ? AND (project_id IS NULL OR project_id = ?) AND status <> ? AND identity = 'REAL' "
                        + "ORDER BY CASE status WHEN 'core_principle' THEN 0 WHEN 'validated' THEN 1 ELSE 2 END, "
                        + "CASE WHEN project_id = ? THEN 0 ELSE 1 END, salience DESC, updated_at DESC LIMIT ?",
                (rs, n) -> mapLesson(rs), agentId, projectId, STATUS_RETIRED, projectId, cap);
    }

    /** 按触发线索 + 状态权威度 + 显著性动态召回最适配当前问题的程序性经验。 */
    public List<LessonRow> matchLessons(String agentId, String projectId, String query, int limit) {
        List<LessonRow> pool = approved(agentId, projectId, 60);
        if (pool.isEmpty()) {
            return List.of();
        }
        int cap = Math.max(1, Math.min(limit, 12));
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT).strip();
        List<String> terms = q.isBlank() ? List.of() : QueryTerms.ftsTrigramTerms(q, 16);
        List<LessonRow> cores = new ArrayList<>();
        record Scored(LessonRow row, double score) {}
        List<Scored> dynamic = new ArrayList<>();
        var candidates = pool.stream().filter(row -> !row.isCore()).toList();
        var semantic = ranker.scores(q, candidates.stream().map(row ->
                java.util.Objects.toString(row.triggerHint(), "") + " " + row.principle()).toList());
        int candidate = 0;
        for (LessonRow row : pool) {
            if (row.isCore()) {
                cores.add(row);
                continue;
            }
            double triggerScore = triggerRelevance(row, q, terms) + semantic.getOrDefault(candidate++, 0d);
            if (q.isBlank() || triggerScore <= 0.0d) continue;
            double statusBoost = STATUS_VALIDATED.equals(row.status()) ? 0.35d : 0.10d;
            double projectBoost = (projectId != null && projectId.equals(row.projectId())) ? 0.15d : 0.0d;
            double feedbackNet = Math.max(-0.3d, Math.min(0.3d, (row.helpedCount() - row.harmedCount()) * 0.08d));
            double total = triggerScore + statusBoost + projectBoost + row.salience() * 0.30d + feedbackNet;
            dynamic.add(new Scored(row, total));
        }
        dynamic.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparingLong(s -> -s.row().updatedAt()));
        List<LessonRow> out = new ArrayList<>(cap);
        for (LessonRow core : cores) {
            if (out.size() < cap) out.add(core);
        }
        for (Scored s : dynamic) {
            if (out.size() >= cap) break;
            out.add(s.row());
        }
        return out;
    }

    /** Recovery closes the incident; only unresolved failures are eligible to wake a heartbeat. */
    @Transactional
    public void recordSignal(MemoryExec exec, String type, String subject, String detail) {
        if (detail == null || detail.isBlank() || !allowed(exec)) return;
        String ref = source(exec);
        if (ref == null) return;
        long now = System.currentTimeMillis();
        if (SIG_TOOL_RECOVERY.equals(type)) {
            int count = jdbc.update("""
                    UPDATE cognitive_signal SET processed=1 WHERE agent_id=? AND session_id IS ?
                    AND project_id IS ? AND subject=? AND signal_type='tool_failure' AND processed=0
                    """, exec.agentOrBuiltin(), exec.sessionId(), exec.projectId(), subject);
            if (count == 0) return;
        }
        var ids = jdbc.query("""
                INSERT INTO cognitive_signal(agent_id,session_id,project_id,task_id,signal_type,subject,detail,processed,created_at)
                SELECT ?,?,?,?,?,?,?,?,? WHERE NOT EXISTS(SELECT 1 FROM memory_retracted_source WHERE ref=?)
                RETURNING id
                """,(rs,n)->rs.getLong(1),exec.agentOrBuiltin(),exec.sessionId(),exec.projectId(),exec.taskId(),
                type,clip(subject,120),clip(detail,500),SIG_TOOL_FAILURE.equals(type)?0:1,now,ref);
        if (!ids.isEmpty()) jdbc.update("INSERT INTO signal_source(signal_id,source_ref) VALUES(?,?)",ids.getFirst(),ref);
    }

    public List<SignalRow> pending(String agent, String project, int limit) {
        if (!learning(agent) || !projectEnabled(agent,project)) return List.of();
        long now = System.currentTimeMillis();
        return jdbc.query("""
                SELECT s.* FROM cognitive_signal s JOIN signal_source f ON f.signal_id=s.id
                WHERE agent_id=? AND project_id IS ? AND processed=0 AND signal_type='tool_failure'
                  AND created_at>=? AND attempts<3 AND retry_at<=? ORDER BY s.id LIMIT ?
                """,(rs,n)->mapSignal(rs),agent,project,now-7L*86_400_000L,now,Math.min(limit,50));
    }

    public List<SignalRow> actionable(String agent) {
        if (!learning(agent) || !"active".equals(policy(agent).mode())) return List.of();
        long now = System.currentTimeMillis();
        return jdbc.query("""
                SELECT * FROM (
                    SELECT s.*, count(*) OVER (PARTITION BY s.session_id,s.subject) AS failures
                    FROM cognitive_signal s JOIN signal_source f ON f.signal_id=s.id
                    WHERE s.agent_id=? AND s.project_id IS NULL AND processed=0 AND signal_type='tool_failure'
                      AND created_at>=? AND attempts<3 AND retry_at<=?
                ) WHERE failures>=3 ORDER BY id LIMIT 5
                """,(rs,n)->mapSignal(rs),agent,now-7L*86_400_000L,now);
    }

    public List<SignalRow> claimedSignals(String agent) {
        if (!learning(agent)) return List.of();
        return jdbc.query("""
                SELECT s.* FROM cognitive_signal s JOIN beat_signal f ON f.signal_id=s.id
                JOIN autonomous_beat b ON b.run_id=f.run_id
                WHERE s.agent_id=? AND s.project_id IS NULL AND s.processed=0
                AND b.agent_id=s.agent_id AND b.status='running' ORDER BY s.id LIMIT 5
                """,(rs,n)->mapSignal(rs),agent);
    }

    public boolean withinBudget(String agent) { return withinBudget(agent,false); }

    /** A multi-round IDE run already occupies one daily beat. Recheck spend before each new request. */
    public boolean withinBudget(String agent, boolean alreadyStarted) {
        Policy p = policy(agent);
        if ("manual".equals(p.mode())) return false;
        long start = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        return jdbc.queryForObject("""
                SELECT count(*)<? AND COALESCE(sum(tokens),0)<?
                    AND (?=0 OR (COALESCE(sum(cost),0)<? AND COALESCE(sum(unpriced),0)=0))
                FROM autonomous_beat WHERE agent_id=? AND started_at>=?
                """,Boolean.class,p.dailyLimit()+(alreadyStarted?1:0),p.dailyTokens(),p.dailyCost(),p.dailyCost(),agent,start);
    }

    @Transactional
    public void beginBeat(String id, String agent, String reason, List<Long> signals, List<Long> offers) {
        jdbc.update("UPDATE autonomous_beat SET status='interrupted' WHERE agent_id=? AND status='running'",agent);
        jdbc.update("INSERT INTO autonomous_beat(run_id,agent_id,reason,started_at,status) VALUES(?,?,?,?,'running')",
                id,agent,reason,System.currentTimeMillis());
        for (Long signal : signals) jdbc.update("INSERT INTO beat_signal VALUES(?,?)",signal,id);
        retryLater(signals);
        for (Long offer:offers) jdbc.update("INSERT OR IGNORE INTO beat_handoff VALUES(?,?)",offer,id);
    }

    @Transactional
    public void endBeat(String id, List<Long> signals, boolean success) {
        if (success) markSignalsProcessed(signals);
        jdbc.update("UPDATE autonomous_beat SET status=? WHERE run_id=?",success?"done":"failed",id);
    }

    public void retryLater(List<Long> ids) {
        for (long id:ids) jdbc.update("UPDATE signal_source SET attempts=attempts+1,retry_at=? WHERE signal_id=?",
                System.currentTimeMillis()+900000,id);
    }

    public int markSignalsProcessed(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        String in = ids.stream().filter(id -> id != null && id > 0)
                .map(String::valueOf).collect(Collectors.joining(","));
        if (in.isEmpty()) {
            return 0;
        }
        return jdbc.update("UPDATE cognitive_signal SET processed = 1 WHERE id IN (" + in + ")");
    }

    /** 回退会话时同步撤回依赖已丢弃消息的经验假设，遵守撤回不变量。 */
    @Transactional
    public int retractBySources(Collection<String> retractedRefs) {
        if (retractedRefs == null || retractedRefs.isEmpty()) {
            return 0;
        }
        Set<String> refSet = Set.copyOf(retractedRefs);
        for (String ref : refSet) {
            jdbc.update("DELETE FROM cognitive_signal WHERE id IN (SELECT signal_id FROM signal_source WHERE source_ref=?)", ref);
            jdbc.update("DELETE FROM signal_source WHERE source_ref=?",ref);
            var voted = jdbc.queryForList("SELECT lesson_id FROM lesson_vote WHERE source_ref=?",Long.class,ref);
            jdbc.update("DELETE FROM lesson_vote WHERE source_ref=?",ref);
            voted.forEach(this::recount);
        }
        List<LessonRow> rows = jdbc.query("SELECT " + LESSON_COLS + " FROM agent_lesson WHERE status <> ?",
                (rs, n) -> mapLesson(rs), STATUS_RETIRED);
        int retired = 0;
        long now = System.currentTimeMillis();
        for (LessonRow row : rows) {

            Set<String> sources = MemoryEvidence.references(row.sourceRefs());
            if (!sources.isEmpty() && sources.stream().anyMatch(refSet::contains)) {
                jdbc.update("UPDATE agent_lesson SET status = ?, updated_at = ? WHERE id = ?",
                        STATUS_RETIRED, now, row.id());
                retired++;
            }
        }
        return retired;
    }

    @Transactional
    public SleepOutcome sleepEvolve(long now) {
        int retired = jdbc.update("UPDATE agent_lesson SET status='retired', updated_at=? "
                + "WHERE status='hypothesis' AND updated_at<?",now,now-60L*86_400_000L);
        jdbc.update("UPDATE cognitive_signal SET processed=1 WHERE created_at<? OR id NOT IN "
                + "(SELECT signal_id FROM signal_source WHERE attempts<3)",now-7L*86_400_000L);
        int pruned = jdbc.update("DELETE FROM cognitive_signal WHERE processed=1 AND created_at<?",now-30L*86_400_000L);
        jdbc.update("DELETE FROM signal_source WHERE signal_id NOT IN (SELECT id FROM cognitive_signal)");
        return new SleepOutcome(0,retired,0,pruned);
    }

    @Transactional
    public int clearAll() {
        jdbc.update("DELETE FROM signal_source");
        jdbc.update("DELETE FROM lesson_delivery");
        jdbc.update("DELETE FROM lesson_review");
        jdbc.update("DELETE FROM lesson_vote");
        jdbc.update("DELETE FROM beat_handoff");
        jdbc.update("DELETE FROM beat_signal");
        int s = jdbc.update("DELETE FROM cognitive_signal");
        int l = jdbc.update("DELETE FROM agent_lesson");
        return s + l;
    }

    private Optional<LessonRow> findActiveByFingerprint(String fp) {
        List<LessonRow> rows = jdbc.query(
                "SELECT " + LESSON_COLS + " FROM agent_lesson WHERE fingerprint = ? AND status <> ? ORDER BY id DESC LIMIT 1",
                (rs, n) -> mapLesson(rs), fp, STATUS_RETIRED);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    private static double triggerRelevance(LessonRow row, String lowerQuery, List<String> terms) {
        if (lowerQuery.isBlank()) {
            return 0.25d;
        }
        String trigger = (row.triggerHint() == null ? "" : row.triggerHint()).toLowerCase(Locale.ROOT);
        String body = (row.principle() == null ? "" : row.principle()).toLowerCase(Locale.ROOT);
        double score = 0d;
        if (!trigger.isBlank()) {
            for (String token : trigger.split("[,，;；/|\\s]+")) {
                String clean = token.strip();
                if (clean.length() >= 2 && lowerQuery.contains(clean)) {
                    score += 0.45d;
                }
            }
        }
        int termHits = 0;
        for (String t : terms) {
            if (trigger.contains(t)) {
                termHits += 2;
            } else if (body.contains(t)) {
                termHits += 1;
            }
        }
        if (termHits > 0) {
            score += Math.min(0.65d, termHits * 0.14d);
        }
        return Math.min(1.0d, score);
    }

    private static String normalizeKind(String kind) {
        if (kind == null) return KIND_PLAYBOOK;
        String lower = kind.strip().toLowerCase(Locale.ROOT);
        return VALID_KINDS.contains(lower) ? lower : KIND_PLAYBOOK;
    }

    private static String fingerprint(String agentId, String projectId, String kind, String principle) {
        String raw = agentId + "|" + (projectId == null ? "" : projectId) + "|" + kind + "|"
                + principle.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 16);
        } catch (Exception e) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String flat = s.strip().replaceAll("\\s+", " ");
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    private static LessonRow mapLesson(ResultSet rs) throws SQLException {
        long applied = rs.getLong("last_applied_at");
        Long appliedObj = rs.wasNull() ? null : applied;
        return new LessonRow(
                rs.getLong("id"), rs.getString("agent_id"), rs.getString("project_id"),
                rs.getString("kind"), rs.getString("trigger_hint"), rs.getString("principle"),
                rs.getString("verification_hint"), rs.getString("status"),
                rs.getDouble("confidence"), rs.getDouble("salience"),
                rs.getInt("helped_count"), rs.getInt("harmed_count"),
                rs.getString("source_refs"), rs.getString("identity"), rs.getString("fingerprint"),
                rs.getLong("created_at"), rs.getLong("updated_at"), appliedObj);
    }

    private static SignalRow mapSignal(ResultSet rs) throws SQLException {
        long tid = rs.getLong("task_id");
        Long taskId = rs.wasNull() ? null : tid;
        return new SignalRow(
                rs.getLong("id"), rs.getString("agent_id"), rs.getString("session_id"),
                rs.getString("project_id"), taskId, rs.getString("signal_type"),
                rs.getString("subject"), rs.getString("detail"),
                rs.getInt("processed") != 0, rs.getLong("created_at"));
    }
}
