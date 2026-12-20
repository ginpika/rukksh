package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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
        return new ContextPlan.Stage(currentTurnId, cp.cutoffMessageId(), currentTurnId,
                cp.cutoffMessageId(), handoff(cp), Math.max(2, props.getCompressKeepTurns()), currentTurnId);
    }

    private static ContextFragment handoff(Checkpoint cp) {
        return ContextFragment.reminder(
                ContextFragment.Layer.TASK,
                ContextPlan.CONTINUATION_SOURCE,
                ContextFragment.Trust.DATA,
                ContextCompactor.formatHandoff(cp.summary(), cp.compactedCount()));
    }

    /**
     * 显式压缩（供 {@code POST /api/sessions/{id}/compact} 或超水位异步触发）：
     * 保留最近 {@code keepTurns} 个已完成 Turn 的原文，将之前的轮次压缩成结构化交接摘要并推进 Epoch。
     *
     * <p>三段式无锁设计：短读收集待压缩消息 → 事务外调用 LLM 生成摘要 → 短写落库检查点。
     */
    public Checkpoint compact(String sessionId, int keepTurns) {
        return compact(sessionId, keepTurns, null);
    }

    private Checkpoint compact(String sessionId, int keepTurns, ContextPlan.ReplayBudget budget) {
        boolean automatic = budget != null;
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

        if (automatic && (!row.autoCompact() || !Objects.equals(budget.sceneId(), sceneId)
                || budget.revision() != scope.revision() || budget.cutoff() != prevCutoff)) return null;

        String agentId = ChatSessionService.ownerOf(row.agentId());
        Set<Long> visible = sources == null ? null
                : sources.segmentMessageIds(sessionId, agentId, row.projectId(), sceneId, scope.boundary());

        List<TurnStore.TurnRow> completed = turnStore.turns(sessionId).stream()
                .filter(t -> t.triggerMessageId() != null && t.replyMessageId() != null)
                .filter(t -> sceneId == null ? t.sceneId() == null : sceneId.equals(t.sceneId()))
                .filter(t -> t.triggerMessageId() > prevCutoff && t.replyMessageId() > prevCutoff)
                .filter(t -> sceneId != null || t.triggerMessageId() > scope.boundary())
                .filter(t -> visible == null
                        || (visible.contains(t.triggerMessageId()) && visible.contains(t.replyMessageId())))
                .toList();

        int keep = Math.max(1, keepTurns);
        if (completed.size() <= keep) return null;
        long after = sceneId == null ? Math.max(prevCutoff, scope.boundary()) : prevCutoff;
        var rows = messages.listBySessionAfter(sessionId, after).stream()
                .filter(m -> visible == null || visible.contains(m.id())).toList();
        if (automatic) {
            long threshold = props.compactThreshold(budget.availableTokens());
            if (completed.size() < AUTO_COMPACT_MIN_HISTORY_TURNS
                    && budget.historyTokens() < threshold * 115 / 100) return null;
            // 按整轮保留约三成历史正文，至少两轮。避免短问答被压到只剩两句。
            long tail = 0;
            int cursor = rows.size() - 1;
            while (keep < completed.size() - 1) {
                long start = completed.get(completed.size() - keep - 1).triggerMessageId();
                while (cursor >= 0 && rows.get(cursor).id() >= start) {
                    tail += replayCost(rows.get(cursor--), row.contextTrace());
                }
                if (tail > budget.historyTokens() * 3 / 10) break;
                keep++;
            }
        }
        List<TurnStore.TurnRow> toCompact = completed.subList(0, completed.size() - keep);
        long newCutoff = toCompact.getLast().replyMessageId();
        if (completed.get(toCompact.size()).triggerMessageId() <= newCutoff) return null;

        // 按回复边界分组，将可回放的旁路消息、分支复制的旧问答、轮内插话也纳入摘要。
        List<String> batches = new ArrayList<>();
        StringBuilder turn = new StringBuilder();
        int count = 0;
        long replaced = existing == null ? 0 : handoffCost(existing);
        for (var m : rows) {
            if (m.id() > newCutoff) break;
            if (SpeakTool.KIND.equals(m.kind())) continue; // 过程提示不作为任务结果进入摘要
            String content = messageText(m);
            String digest = summarizeToolRounds(m.toolRounds());
            turn.append("\n[message:").append(m.id()).append(" ").append(m.role()).append("] ")
                    .append(content).append('\n');
            if (!digest.isBlank()) turn.append(digest).append('\n');
            count++;
            replaced += replayCost(m, row.contextTrace());
            if (m.id().equals(toCompact.get(batches.size()).replyMessageId())) {
                batches.add(turn.toString());
                turn.setLength(0);
            }
        }
        if (batches.size() != toCompact.size() || !turn.isEmpty()) return null;
        if (automatic && replaced < 1024) return null;
        var resolved = SettingsService.ResolvedModel.resolve(settings, resolveModelId(row));
        int window = resolved.contextWindow();
        int summaryTokens = ContextCompactor.historySummaryBudget(replaced, window);
        int inputBudget = ContextCompactor.historyInputBudget(window, props.outputReserve(resolved.target()), summaryTokens);
        String summary = compactor.compactHistory(resolved.target(), batches,
                existing == null ? null : existing.summary(), inputBudget, summaryTokens,
                () -> scope.equals(captureScope(sessionId)) && (!automatic || autoEnabled(sessionId)));
        if (summary.isBlank()) return null;
        int totalCompacted = (existing == null ? 0 : existing.compactedCount()) + count;
        Checkpoint next = new Checkpoint(newCutoff, summary, totalCompacted, System.currentTimeMillis());
        long replacement = handoffCost(next);
        if (automatic && !ContextCompactor.worthSaving(replaced, replacement)) return null;
        if (!save(sessionId, scope, next, automatic)) return null;
        distillOnCompaction(row, sessionId);
        log.info("[ctx] compacted session={} scene={} cutoff={} compacted={} summaryChars={} automatic={} before={} after={}",
                sessionId, sceneId == null ? 0 : sceneId, newCutoff, totalCompacted, summary.length(), automatic, replaced, replacement);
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

    private String messageText(ChatMessageStore.MessageRow m) {
        String text = Objects.requireNonNullElse(m.content(), "");
        if (m.attachments() == null) return text;
        StringBuilder result = new StringBuilder(text);
        for (var file : ChatAttachments.read(om, m.attachments())) {
            result.append("\n[附件：").append(file.name()).append("] ");
            if (!file.image()) result.append(file.value());
        }
        return result.toString();
    }

    private long replayCost(ChatMessageStore.MessageRow m, boolean trace) {
        long cost = 4 + TokenUsageService.estimateTokens(messageText(m));
        if (trace) cost += TokenUsageService.estimateTokens(m.reasoning())
                + TokenUsageService.estimateTokens(m.toolRounds());
        return cost;
    }

    private static long handoffCost(Checkpoint cp) {
        return 4 + TokenUsageService.estimateTokens(handoff(cp).messages().getFirst().path("content").asText());
    }

    private boolean autoEnabled(String sessionId) {
        return Boolean.TRUE.equals(jdbc.query("SELECT COALESCE(auto_compact, 1) FROM hub_session WHERE id = ?",
                rs -> rs.next() && rs.getBoolean(1), sessionId));
    }

    public boolean running(String sessionId) {
        return inflight.contains(sessionId);
    }

    /** 仅当可回放的历史达到阈值才调度。临时工具结果和动态召回不参与判断。 */
    public void compactIfNeeded(String sessionId, ContextPlan.ReplayBudget budget) {
        long threshold = props.compactThreshold(budget.availableTokens());
        if (!props.isCompressHistory() || threshold <= 0 || budget.historyTokens() < threshold
                || !inflight.add(sessionId)) return;
        asyncPool.execute(() -> {
            try {
                compact(sessionId, Math.max(2, props.getCompressKeepTurns()), budget);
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

    private boolean save(String sessionId, CompactionScope scope, Checkpoint checkpoint, boolean automatic) {
        try {
            String json = om.writeValueAsString(checkpoint);
            if (scope.sceneId() != null) {
                return jdbc.update("""
                        UPDATE chat_scene SET stage = ?, updated_at = ?
                        WHERE id = ? AND session_id = ? AND status = 'active' AND updated_at IS ? AND stage IS ?
                        AND EXISTS (SELECT 1 FROM hub_session h
                            WHERE h.id = chat_scene.session_id AND h.active_scene_id = chat_scene.id
                            AND COALESCE(h.context_scope_revision, 0) = ?
                            AND COALESCE(h.context_segment_message_id, 0) = ? AND (? = 0 OR COALESCE(h.auto_compact, 1) = 1))
                        """, json, checkpoint.updatedAt(), scope.sceneId(), sessionId, scope.sceneUpdatedAt(),
                        scope.stage(), scope.revision(), scope.boundary(), automatic ? 1 : 0) == 1;
            }
            return jdbc.update("""
                    UPDATE hub_session SET context_stage = ?, updated_at = ?
                    WHERE id = ? AND active_scene_id IS NULL AND COALESCE(context_scope_revision, 0) = ?
                    AND COALESCE(context_segment_message_id, 0) = ? AND context_stage IS ? AND (? = 0 OR COALESCE(auto_compact, 1) = 1)
                    """, json, checkpoint.updatedAt(), sessionId, scope.revision(), scope.boundary(), scope.stage(), automatic ? 1 : 0) == 1;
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
