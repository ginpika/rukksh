package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.shared.error.DomainException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 单聊结构化压缩（Context Compaction）服务：取代旧的 P3 手动 offset 切片续接。
 *
 * <p>复用现有 {@code hub_session.context_stage} 与 {@code chat_scene.stage} 列，按会话或当前 Scene
 * 保存一份结构化交接快照 {@code {cutoffMessageId, summary, compactedCount, updatedAt}}。
 * 原始转录与工具记录完全保留，供用户查看及 {@code read_context_source} 回读；新 Epoch 从压缩摘要起跑，
 * 立即可吃满 Prefix Cache。
 *
 * <p>并发与事务纪律：绝不在 {@code @Transactional} 内执行外部 LLM HTTP 调用（避免 SQLite WAL
 * 读升写事务触发 {@code SQLITE_BUSY}）；自动压缩在后台虚拟线程异步单飞执行，不阻塞用户 SSE 返回。
 */
@Service
public class ChatCompactionService {

    private static final Logger log = LoggerFactory.getLogger(ChatCompactionService.class);
    private static final int SUMMARY_MAX_TOKENS = 1_600;
    private static final int AUTO_COMPACT_MIN_HISTORY_TURNS = 6;

    public record Checkpoint(long cutoffMessageId, String summary, int compactedCount, long updatedAt) {}

    private record CompactionScope(long revision, long boundary, Long sceneId, Long sceneUpdatedAt, String stage) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper om;
    private final HubSessionStore sessions;
    private final ChatMessageStore messages;
    private final TurnStore turnStore;
    private final ChatScenes scenes;
    private final ContextCompactor compactor;
    private final SettingsService settings;
    private final ContextProps props;
    @Autowired(required = false)
    private ChatContextSources sources;
    @Autowired(required = false)
    private cc.ginpika.rukksh.agent.member.AgentStore agents;
    @Autowired(required = false)
    private cc.ginpika.rukksh.ai.memory.WorkingSetService workingSet;
    @Autowired(required = false)
    private cc.ginpika.rukksh.project.ProjectStore projects;
    private final Set<String> inflight = ConcurrentHashMap.newKeySet();
    private final ExecutorService asyncPool = Executors.newVirtualThreadPerTaskExecutor();

    public ChatCompactionService(JdbcTemplate jdbc, ObjectMapper om, HubSessionStore sessions,
                                 ChatMessageStore messages, TurnStore turnStore, ChatScenes scenes,
                                 ContextCompactor compactor, SettingsService settings, ContextProps props) {
        this.jdbc = jdbc;
        this.om = om;
        this.sessions = sessions;
        this.messages = messages;
        this.turnStore = turnStore;
        this.scenes = scenes;
        this.compactor = compactor;
        this.settings = settings;
        this.props = props;
    }

    public void setSources(ChatContextSources sources) {
        this.sources = sources;
    }

    public void setAgents(cc.ginpika.rukksh.agent.member.AgentStore agents) {
        this.agents = agents;
    }

    @PreDestroy
    void shutdown() {
        asyncPool.shutdown();
    }

    /** 读取当前会话（或指定任务段）的结构化压缩检查点；无或格式不兼容返回 null。 */
    public Checkpoint load(String sessionId, Long sceneId) {
        if (sessionId == null || sessionId.isBlank()) {
            return null;
        }
        if (sceneId != null && sceneId > 0) {
            return jdbc.query("SELECT stage FROM chat_scene WHERE id = ? AND session_id = ?",
                    rs -> rs.next() ? checkpoint(rs.getString(1), 0) : null, sceneId, sessionId);
        }
        return jdbc.query("""
                SELECT context_stage, COALESCE(context_segment_message_id, 0)
                FROM hub_session WHERE id = ?
                """, rs -> rs.next() ? checkpoint(rs.getString(1), rs.getLong(2)) : null, sessionId);
    }

    private Checkpoint checkpoint(String stage, long boundary) {
        Checkpoint checkpoint = stage == null || stage.isBlank() ? null : parse(stage);
        return checkpoint != null && checkpoint.cutoffMessageId() > boundary ? checkpoint : null;
    }

    /** 将压缩检查点转成 {@link ContextPlan.Stage}，供统一上下文装配按单调水位跳过 cutoff 及之前的所有旧历史（含 scene_summary 与子代理报告）。 */
    public ContextPlan.Stage toPlanStage(String sessionId, Long sceneId, long currentTurnId) {
        Checkpoint cp = load(sessionId, sceneId);
        if (cp == null || cp.cutoffMessageId() <= 0 || cp.summary().isBlank()) {
            return null;
        }
        ContextFragment fragment = ContextFragment.reminder(
                ContextFragment.Layer.TASK,
                ContextPlan.CONTINUATION_SOURCE,
                ContextFragment.Trust.DATA,
                ContextCompactor.formatHandoff(cp.summary(), cp.compactedCount()));
        return new ContextPlan.Stage(currentTurnId, cp.cutoffMessageId(), currentTurnId,
                cp.cutoffMessageId(), fragment, Math.max(2, props.getCompressKeepTurns()), currentTurnId);
    }

    /**
     * 显式压缩（供 {@code POST /api/sessions/{id}/compact} 或超水位异步触发）：
     * 保留最近 {@code keepTurns} 个已完成 Turn 的原文，将之前的轮次压缩成结构化交接摘要并推进 Epoch。
     *
     * <p>三段式无锁设计：短读收集待压缩消息 → 事务外调用 LLM 生成摘要 → 短写落库检查点。
     */
    public Checkpoint compact(String sessionId, int keepTurns) {
        CompactionScope scope = captureScope(sessionId);
        HubSessionStore.HubRow row = sessions.findById(sessionId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + sessionId));
        if (!"ai".equals(row.mode())) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "仅单聊会话支持结构化压缩");
        }
        if (scope == null) { return null; }
        Long sceneId = scope.sceneId();
        Checkpoint existing = checkpoint(scope.stage(), sceneId == null ? scope.boundary() : 0);
        long prevCutoff = existing == null ? 0L : existing.cutoffMessageId();

        String agentId = ChatSessionService.ownerOf(row.agentId());
        Set<Long> visible = null;
        if (sources != null) {
            visible = sources.segmentMessageIds(sessionId, agentId, row.projectId(), sceneId, scope.boundary());
        }
        Set<Long> visibleFinal = visible;

        List<TurnStore.TurnRow> completed = turnStore.turns(sessionId).stream()
                .filter(t -> t.triggerMessageId() != null && t.replyMessageId() != null)
                .filter(t -> sceneId == null ? t.sceneId() == null : sceneId.equals(t.sceneId()))
                .filter(t -> t.triggerMessageId() > prevCutoff && t.replyMessageId() > prevCutoff)
                .filter(t -> sceneId != null || t.triggerMessageId() > scope.boundary())
                .filter(t -> visibleFinal == null
                        || (visibleFinal.contains(t.triggerMessageId()) && visibleFinal.contains(t.replyMessageId())))
                .toList();

        int keep = Math.max(1, keepTurns);
        if (completed.size() <= keep) {
            return existing;
        }
        List<TurnStore.TurnRow> toCompact = completed.subList(0, completed.size() - keep);
        // cutoff 取被压缩末轮的 replyMessageId（整轮结束边界），彻底修复旧版用 triggerMessageId 导致助手回复重复压缩的 off-by-one Bug
        TurnStore.TurnRow lastCompacted = toCompact.getLast();
        long newCutoff = Math.max(lastCompacted.triggerMessageId(), lastCompacted.replyMessageId());

        // 仅收录属于本批待压缩 Turn 且仍可见（未撤回、同场景、同分支）的消息，附带精简 tool_rounds 摘要
        Set<Long> compactTurnMessageIds = new java.util.HashSet<>();
        for (TurnStore.TurnRow t : toCompact) {
            compactTurnMessageIds.add(t.triggerMessageId());
            compactTurnMessageIds.add(t.replyMessageId());
        }
        long after = sceneId == null ? Math.max(prevCutoff, scope.boundary()) : prevCutoff;
        List<ChatMessageStore.MessageRow> allMsgs = messages.listBySessionAfter(sessionId, after);
        Set<String> compactTurnKeys = new java.util.HashSet<>();
        List<JsonNode> oldNodes = new ArrayList<>();
        for (ChatMessageStore.MessageRow m : allMsgs) {
            if (m.id() <= prevCutoff) continue;
            if (m.id() > newCutoff) break;
            if (visibleFinal != null && !visibleFinal.contains(m.id())) continue;
            boolean inTurn = compactTurnMessageIds.contains(m.id());
            if (inTurn && "user".equals(m.role()) && m.meta() != null
                    && m.meta().startsWith(ChatMessageStore.STEER_TURN_PREFIX)) {
                compactTurnKeys.add(m.meta());
            }
            boolean interjection = (ChatMessageStore.KIND_STEER.equals(m.kind())
                    || ChatMessageStore.KIND_STEER_REPLY.equals(m.kind())) && compactTurnKeys.contains(m.meta());
            boolean inSceneTurn = inTurn || interjection
                    || (sceneId == null && ("scene_summary".equals(m.kind())
                        || ChatMessageStore.KIND_SUBAGENT.equals(m.kind())
                        || ChatMessageStore.KIND_SUBAGENT_BATCH.equals(m.kind())));
            if (!inSceneTurn) continue;
            String content = m.content() == null ? "" : m.content();
            String toolDigest = summarizeToolRounds(m.toolRounds());
            if (!toolDigest.isEmpty()) {
                content = content.isEmpty() ? toolDigest : toolDigest + "\n" + content;
            }
            ObjectNode node = om.createObjectNode()
                    .put("role", m.role())
                    .put("content", content);
            oldNodes.add(node);
        }
        if (!scope.equals(captureScope(sessionId))) { return null; }
        if (oldNodes.isEmpty()) { return existing; }
        String effectiveModelId = resolveModelId(row);
        var resolved = SettingsService.ResolvedModel.resolve(settings, effectiveModelId);
        String summary = compactor.compact(resolved.target(), oldNodes,
                existing == null ? null : existing.summary(), SUMMARY_MAX_TOKENS);
        if (summary.isBlank()) {
            return existing;
        }
        int totalCompacted = (existing == null ? 0 : existing.compactedCount()) + oldNodes.size();
        Checkpoint next = new Checkpoint(newCutoff, summary, totalCompacted, System.currentTimeMillis());
        if (!save(sessionId, scope, next)) { return null; }
        distillOnCompaction(row, sessionId);
        log.info("[ctx] compacted session={} scene={} cutoff={} compacted={} summaryChars={}",
                sessionId, sceneId == null ? 0 : sceneId, newCutoff, totalCompacted, summary.length());
        return next;
    }

    /** 阶段压缩收口时蒸馏本会话已沉淀的工作集（memory_work），打通单聊工作集→长期经验闭环。 */
    private void distillOnCompaction(HubSessionStore.HubRow row, String sessionId) {
        if (workingSet == null || sessions.memoryOff(sessionId)) {
            return;
        }
        try {
            boolean narrative = (row.projectId() != null && projects != null && projects.isNarrative(row.projectId()))
                    || (scenes != null && scenes.isRoleplay(sessionId));
            var exec = cc.ginpika.rukksh.ai.core.MemoryExec.chat(
                    ChatSessionService.ownerOf(row.agentId()), row.projectId(), sessionId, null, narrative);
            workingSet.distill(exec, System.currentTimeMillis());
        } catch (RuntimeException e) {
            log.debug("[ctx] compaction working-set distill skipped for session={}: {}", sessionId, e.getMessage());
        }
    }

    /**
     * 轮末轻量检查：当真实/估算输入 token 达到高水位时，在后台虚拟线程单飞异步推进一次压缩，
     * 绝不阻塞当前已完成 Turn 的 SSE 响应返回。
     */
    public void compactIfNeeded(String sessionId, long observedTokens, int contextWindow) {
        if (!props.isCompressHistory() || contextWindow <= 0 || sessionId == null || sessionId.isBlank()) {
            return;
        }
        long percentThreshold = contextWindow * (long) props.getCompactHighWaterPercent() / 100L;
        long capThreshold = props.getCompactHighWaterTokens();
        long triggerThreshold = capThreshold > 0 ? Math.min(percentThreshold, capThreshold) : percentThreshold;
        if (observedTokens < triggerThreshold) {
            return;
        }
        if (!inflight.add(sessionId)) {
            return; // 该会话已有后台压缩在跑，跳过重复触发
        }
        asyncPool.execute(() -> {
            try {
                Long sceneId = scenes == null ? null : scenes.activeSceneId(sessionId);
                Checkpoint existing = load(sessionId, sceneId);
                long prevCutoff = existing == null ? 0L : existing.cutoffMessageId();
                long uncompacted = turnStore.turns(sessionId).stream()
                        .filter(t -> t.triggerMessageId() != null && t.replyMessageId() != null)
                        .filter(t -> sceneId == null ? t.sceneId() == null : sceneId.equals(t.sceneId()))
                        .filter(t -> t.triggerMessageId() > prevCutoff && t.replyMessageId() > prevCutoff)
                        .count();
                int keep = Math.max(2, props.getCompressKeepTurns());
                if (uncompacted >= Math.max(keep + 1, AUTO_COMPACT_MIN_HISTORY_TURNS)
                        || (uncompacted > keep && observedTokens >= triggerThreshold * 115L / 100L)) {
                    compact(sessionId, keep);
                }
            } catch (RuntimeException e) {
                log.warn("[ctx] async auto-compact skipped for session={}: {}", sessionId, e.getMessage());
            } finally {
                inflight.remove(sessionId);
            }
        });
    }

    private String resolveModelId(HubSessionStore.HubRow row) {
        if (row.modelId() != null && !row.modelId().isBlank()) {
            return row.modelId();
        }
        if (agents == null) {
            return null;
        }
        return agents.peer(ChatSessionService.ownerOf(row.agentId()))
                .map(cc.ginpika.rukksh.agent.member.AgentStore.AgentRow::modelId)
                .orElse(null);
    }

    /** 将持久化的 tool_rounds 提取为紧凑摘要行，确保压缩交接不丢失关键工具调用与观测结果。 */
    private String summarizeToolRounds(String toolRoundsJson) {
        if (toolRoundsJson == null || toolRoundsJson.isBlank()) {
            return "";
        }
        try {
            JsonNode arr = om.readTree(toolRoundsJson);
            if (!arr.isArray() || arr.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (JsonNode n : arr) {
                if (count >= 8) break;
                String role = n.path("role").asText("");
                if ("assistant".equals(role) && n.path("tool_calls").isArray()) {
                    for (JsonNode call : n.path("tool_calls")) {
                        String name = call.path("function").path("name").asText("");
                        if (!name.isBlank()) {
                            if (!sb.isEmpty()) sb.append('\n');
                            String args = call.path("function").path("arguments").asText("");
                            if (args.length() > 160) args = args.substring(0, 160) + "…";
                            sb.append("[tool_call] ").append(name).append("(").append(args).append(")");
                            count++;
                        }
                    }
                } else if ("tool".equals(role)) {
                    String out = n.path("content").asText("");
                    if (!out.isBlank()) {
                        if (out.length() > 240) out = out.substring(0, 240) + "…";
                        if (!sb.isEmpty()) sb.append('\n');
                        sb.append("[tool_result] ").append(out.replace('\n', ' '));
                        count++;
                    }
                }
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private CompactionScope captureScope(String sessionId) {
        return jdbc.query("""
                SELECT COALESCE(h.context_scope_revision, 0), COALESCE(h.context_segment_message_id, 0),
                       s.id, s.updated_at, CASE WHEN s.id IS NULL THEN h.context_stage ELSE s.stage END
                FROM hub_session h LEFT JOIN chat_scene s ON s.id = h.active_scene_id
                    AND s.session_id = h.id AND s.status = 'active'
                WHERE h.id = ?
                """, rs -> {
                    if (!rs.next()) { return null; }
                    long scene = rs.getLong(3);
                    return new CompactionScope(rs.getLong(1), rs.getLong(2),
                            scene == 0 ? null : scene, scene == 0 ? null : rs.getLong(4), rs.getString(5));
                }, sessionId);
    }

    private boolean save(String sessionId, CompactionScope scope, Checkpoint checkpoint) {
        try {
            String json = om.writeValueAsString(checkpoint);
            if (scope.sceneId() != null) {
                return jdbc.update("""
                        UPDATE chat_scene SET stage = ?, updated_at = ?
                        WHERE id = ? AND session_id = ? AND status = 'active' AND updated_at IS ? AND stage IS ?
                        AND EXISTS (SELECT 1 FROM hub_session h
                            WHERE h.id = chat_scene.session_id AND h.active_scene_id = chat_scene.id
                            AND COALESCE(h.context_scope_revision, 0) = ?
                            AND COALESCE(h.context_segment_message_id, 0) = ?)
                        """, json, checkpoint.updatedAt(), scope.sceneId(), sessionId, scope.sceneUpdatedAt(),
                        scope.stage(), scope.revision(), scope.boundary()) == 1;
            }
            return jdbc.update("""
                    UPDATE hub_session SET context_stage = ?, updated_at = ?
                    WHERE id = ? AND active_scene_id IS NULL AND COALESCE(context_scope_revision, 0) = ?
                    AND COALESCE(context_segment_message_id, 0) = ? AND context_stage IS ?
                    """, json, checkpoint.updatedAt(), sessionId, scope.revision(), scope.boundary(), scope.stage()) == 1;
        } catch (Exception e) {
            throw new IllegalStateException("保存结构化压缩快照失败", e);
        }
    }

    private Checkpoint parse(String raw) {
        try {
            JsonNode node = om.readTree(raw);
            if (node == null || !node.isObject() || !node.has("summary")) {
                return null;
            }
            long cutoff = node.path("cutoffMessageId").asLong(0L);
            String summary = node.path("summary").asText("");
            int compacted = node.path("compactedCount").asInt(0);
            long updatedAt = node.path("updatedAt").asLong(0L);
            return cutoff > 0 && !summary.isBlank() ? new Checkpoint(cutoff, summary, compacted, updatedAt) : null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
