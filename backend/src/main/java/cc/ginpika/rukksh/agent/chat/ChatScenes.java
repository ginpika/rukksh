package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.shared.error.DomainException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 任务段（R1 · chat_scene）：同一会话内显式切换工作内容的机制。
 *
 * <p>三个动作——开始任务、结束回到普通聊天、恢复已有任务——只在安全点提交（生成中拒绝），
 * 每次切换显示当前任务名。开始时可填写名称与可选的临时角色或任务约束；临时角色写入任务段，
 * 切换不修改用户有意设置的全局 Agent 提示词。
 *
 * <p>段落规则：Turn 开始时捕获任务段（chat_turn.scene_id）；结束任务即开启新的普通工作段
 * （context_segment_message_id 边界），此前的普通段与刚结束的任务段都不再默认回放；
 * 恢复任务时只重新装配该任务段自己的 Turn 与仍有效的续接，退出期间的其他过程不自动进入。
 * 模型可以建议切换，话题分类和模型文字本身均不能改变活动任务——本类不提供任何模型工具入口。
 */
@Service
public class ChatScenes {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ChatScenes.class);

    /** 一条任务段 / 可抛弃支线副本 */
    public record SceneRow(long id, String sessionId, String name, String rolePrompt,
                           String constraints, String status, long createdAt, long updatedAt,
                           String parentContext) {
        public SceneRow(long id, String sessionId, String name, String rolePrompt,
                        String constraints, String status, long createdAt, long updatedAt) {
            this(id, sessionId, name, rolePrompt, constraints, status, createdAt, updatedAt, null);
        }
    }

    /** 副本窗口结算模式：合并精炼摘要回主线，或彻底丢弃过程无损回到主线 */
    public enum SettleMode {
        MERGE_SUMMARY,
        DISCARD
    }

    /** 副本窗口结算结果 */
    public record SettleResult(SceneRow scene, SettleMode mode, String summary, Long mergedMessageId) {
    }

    /** 界面状态：当前活动段、可恢复段与普通段边界 */
    public record SceneState(SceneRow active, List<SceneRow> resumable) {
    }

    private static final String COLS = "id, session_id, name, role_prompt, constraints, status, "
            + "created_at, updated_at, parent_context";
    private static final int BRIDGE_MAX_CHARS = 3600;
    private static final int OUTCOME_MAX_CHARS = 1800;

    private final JdbcTemplate jdbc;
    private final ChatLiveStore live;
    private final SessionEventBus events;

    public ChatScenes(JdbcTemplate jdbc, ChatLiveStore live, SessionEventBus events) {
        this.jdbc = jdbc;
        this.live = live;
        this.events = events;
    }

    public SceneState state(String hubId) {
        requireSession(hubId);
        List<SceneRow> rows = jdbc.query(
                "SELECT " + COLS + " FROM chat_scene WHERE session_id = ? ORDER BY id DESC LIMIT 100",
                ChatScenes::map, hubId);
        SceneRow active = rows.stream().filter(row -> "active".equals(row.status())).findFirst().orElse(null);
        List<SceneRow> resumable = rows.stream().filter(row -> "ended".equals(row.status())).toList();
        return new SceneState(active, resumable);
    }

    /** 开始一段任务：无活动任务段、且不在生成中才可开始。 */
    @Transactional
    public SceneRow start(String hubId, String name, String rolePrompt, String constraints) {
        requireSession(hubId);
        requireIdle(hubId);
        if (active(hubId) != null) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "已有进行中的任务段，请先结束再开始新任务");
        }
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO chat_scene(session_id, name, role_prompt, constraints, status, "
                        + "created_at, updated_at) VALUES(?,?,?,?, 'active', ?, ?)",
                hubId, clip(name, 60), clip(rolePrompt, 2000), clip(constraints, 2000), now, now);
        long id = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
        jdbc.update("UPDATE hub_session SET active_scene_id = ?, updated_at = ? WHERE id = ?", id, now, hubId);
        SceneRow row = find(hubId, id);
        publish(hubId);
        log.info("[ctx] scene.start session={} scene={} name={} role={} constraints={}", hubId, id,
                row == null ? "-" : row.name(), row != null && row.rolePrompt() != null,
                row != null && row.constraints() != null);
        return row;
    }

    /** 结束任务段：开启新的普通工作段，此前的普通段与刚结束的任务段不再默认回放。 */
    @Transactional
    public SceneRow end(String hubId, long sceneId) {
        requireSession(hubId);
        requireIdle(hubId);
        SceneRow row = requireActive(hubId, sceneId);
        long now = System.currentTimeMillis();
        /* 普通段边界 = 当前最大消息 id：只有之后的新消息属于当前普通段 */
        Long boundary = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id), 0) FROM chat_message WHERE session_id = ?", Long.class, hubId);
        jdbc.update("UPDATE chat_scene SET status = 'ended', updated_at = ? WHERE id = ? AND status = 'active'",
                now, sceneId);
        jdbc.update("UPDATE hub_session SET active_scene_id = NULL, context_segment_message_id = ?, "
                + "updated_at = ? WHERE id = ? AND active_scene_id = ?", boundary, now, hubId, sceneId);
        publish(hubId);
        log.info("[ctx] scene.end session={} scene={} boundary={}", hubId, sceneId, boundary);
        return new SceneRow(row.id(), row.sessionId(), row.name(), row.rolePrompt(), row.constraints(),
                "ended", row.createdAt(), now, row.parentContext());
    }

    // ---------- 开关式可抛弃副本窗口（Role-Play 主线 + 战斗/日常支线 Fork → Play → Merge/Discard） ----------

    /** 读取会话级显式副本窗口开关：true=强制开，false=强制关，null=按项目创作属性自动判定。 */
    public Boolean sceneForkOverride(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return null;
        }
        List<Integer> vals = jdbc.query(
                "SELECT scene_fork_enabled FROM hub_session WHERE id = ?",
                (rs, n) -> {
                    int v = rs.getInt(1);
                    return rs.wasNull() ? null : v;
                }, hubId);
        if (vals.isEmpty() || vals.getFirst() == null) {
            return null;
        }
        return vals.getFirst() != 0;
    }

    /** 判断本会话是否开启「可抛弃副本窗口」：显式开关优先（1=开, 0=关），未设置（NULL）时创作/RP项目自动开、普通对话默认关。 */
    public boolean isSceneForkEnabled(String hubId, boolean narrativeProject) {
        Boolean override = sceneForkOverride(hubId);
        return override == null ? narrativeProject : override;
    }

    /** 设置本会话的副本窗口开关：true=开，false=关，null=恢复按项目类型自动判定。 */
    @Transactional
    public Boolean setSceneForkEnabled(String hubId, Boolean enabled) {
        requireSession(hubId);
        Integer raw = enabled == null ? null : (enabled ? 1 : 0);
        jdbc.update("UPDATE hub_session SET scene_fork_enabled = ?, updated_at = ? WHERE id = ?",
                raw, System.currentTimeMillis(), hubId);
        publish(hubId);
        return enabled;
    }

    /** 从主线分叉出一个隔离副本窗口（UI 入口，要求会话空闲）：只读捕获主线压缩摘要与最近 inheritTurns 轮背景。 */
    @Transactional
    public SceneRow fork(String hubId, String name, String rolePrompt, String constraints, int inheritTurns) {
        return forkInternal(hubId, name, rolePrompt, constraints, inheritTurns, false);
    }

    /** 供模型通过 manage_scene 工具在对话中自主分叉副本窗口（下轮起切入隔离窗口，不要求会话空闲）。 */
    @Transactional
    public SceneRow forkFromTool(String hubId, String name, String rolePrompt, String constraints, int inheritTurns) {
        return forkInternal(hubId, name, rolePrompt, constraints, inheritTurns, true);
    }

    private SceneRow forkInternal(String hubId, String name, String rolePrompt, String constraints,
                                  int inheritTurns, boolean allowDuringTurn) {
        requireSession(hubId);
        if (!allowDuringTurn) {
            requireIdle(hubId);
        }
        if (active(hubId) != null) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "当前已处于副本/任务段中，请先结算(settle)后再分叉新副本");
        }
        int take = Math.max(0, Math.min(inheritTurns, 12));
        String parentBridge = captureMainlineBridge(hubId, take);
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO chat_scene(session_id, name, role_prompt, constraints, status, parent_context, "
                        + "created_at, updated_at) VALUES(?,?,?,?, 'active', ?, ?, ?)",
                hubId, clip(name, 60), clip(rolePrompt, 2000), clip(constraints, 2000),
                clip(parentBridge, BRIDGE_MAX_CHARS), now, now);
        long id = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
        jdbc.update("UPDATE hub_session SET active_scene_id = ?, updated_at = ? WHERE id = ?", id, now, hubId);
        SceneRow row = find(hubId, id);
        publish(hubId);
        log.info("[ctx] scene.fork session={} scene={} name={} inheritTurns={} bridgeChars={}",
                hubId, id, row == null ? "-" : row.name(), take,
                parentBridge == null ? 0 : parentBridge.length());
        return row;
    }

    /**
     * 结算并关闭当前副本窗口（UI 入口）：无损返回主线（**不推进** {@code context_segment_message_id}，
     * 完整保留主线历史与 Prefix Cache，副本内冗长过程全部自动从主线默认回放中隔离）。
     */
    @Transactional
    public SettleResult settle(String hubId, long sceneId, SettleMode mode, String outcome) {
        return settleInternal(hubId, sceneId, mode, outcome, false);
    }

    /** 供模型通过 manage_scene 工具结算当前副本窗口。 */
    @Transactional
    public SettleResult settleFromTool(String hubId, long sceneId, SettleMode mode, String outcome) {
        return settleInternal(hubId, sceneId, mode, outcome, true);
    }

    private SettleResult settleInternal(String hubId, long sceneId, SettleMode mode, String outcome,
                                        boolean allowDuringTurn) {
        requireSession(hubId);
        if (!allowDuringTurn) {
            requireIdle(hubId);
        }
        SceneRow row = requireActive(hubId, sceneId);
        SettleMode effectiveMode = mode == null ? SettleMode.MERGE_SUMMARY : mode;
        long now = System.currentTimeMillis();

        String finalSummary = null;
        Long mergedMsgId = null;
        if (effectiveMode == SettleMode.MERGE_SUMMARY) {
            String provided = clip(outcome, OUTCOME_MAX_CHARS);
            finalSummary = provided != null ? provided : summarizeSceneDeterministically(hubId, sceneId);
            if (finalSummary != null && !finalSummary.isBlank()) {
                String label = (row.name() == null || row.name().isBlank()) ? "支线副本" : row.name();
                String content = "【支线「" + label + "」结算】\n" + finalSummary;
                jdbc.update("INSERT INTO chat_message(session_id, role, content, kind, created_at) VALUES(?, 'assistant', ?, 'scene_summary', ?)",
                        hubId, content, now);
                mergedMsgId = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
            }
        }
        jdbc.update("UPDATE chat_scene SET status = 'ended', updated_at = ? WHERE id = ? AND status = 'active'",
                now, sceneId);
        // 关键：不更新 context_segment_message_id！回到主线后原主线历史无缝恢复且继续吃满 KV Cache
        jdbc.update("UPDATE hub_session SET active_scene_id = NULL, updated_at = ? WHERE id = ? AND active_scene_id = ?",
                now, hubId, sceneId);
        publish(hubId);
        log.info("[ctx] scene.settle session={} scene={} mode={} mergedMsgId={}",
                hubId, sceneId, effectiveMode, mergedMsgId);
        SceneRow ended = new SceneRow(row.id(), row.sessionId(), row.name(), row.rolePrompt(), row.constraints(),
                "ended", row.createdAt(), now, row.parentContext());
        return new SettleResult(ended, effectiveMode, finalSummary, mergedMsgId);
    }

    /** 执行模型侧 manage_scene 工具调用（status / fork / settle）。 */
    public String runTool(String hubId, com.fasterxml.jackson.databind.JsonNode args,
                          cc.ginpika.rukksh.ai.core.MemoryExec memScope,
                          cc.ginpika.rukksh.ai.memory.MemoryIngest memoryIngest,
                          boolean memoryOff) {
        String action = args == null ? "" : args.path("action").asText("");
        try {
            return switch (action) {
                case "status" -> {
                    SceneRow cur = active(hubId);
                    if (cur == null) {
                        yield "{\"location\":\"mainline\",\"active_scene\":null,\"message\":\"当前处于主线窗口。\"}";
                    }
                    yield "{\"location\":\"scene\",\"active_scene\":{\"id\":" + cur.id()
                            + ",\"name\":\"" + escapeJson(cur.name()) + "\"}}";
                }
                case "fork" -> {
                    String name = args.path("name").asText("").strip();
                    String rolePrompt = args.path("role_prompt").asText(null);
                    String constraints = args.path("constraints").asText(null);
                    int inherit = args.path("inherit_turns").asInt(4);
                    SceneRow created = forkFromTool(hubId, name, rolePrompt, constraints, inherit);
                    yield "{\"status\":\"forked\",\"scene_id\":" + created.id()
                            + ",\"name\":\"" + escapeJson(created.name())
                            + "\",\"message\":\"已分叉出隔离副本窗口，后续轮次将在此副本内展开，主线上下文已保护。\"}";
                }
                case "settle" -> {
                    SceneRow cur = active(hubId);
                    if (cur == null) {
                        yield "{\"status\":\"noop\",\"message\":\"当前已在主线窗口，没有进行中的副本需要结算。\"}";
                    }
                    SettleMode mode = "discard".equalsIgnoreCase(args.path("mode").asText("merge_summary"))
                            ? SettleMode.DISCARD : SettleMode.MERGE_SUMMARY;
                    String outcome = args.path("outcome").asText(null);
                    SettleResult res = settleFromTool(hubId, cur.id(), mode, outcome);
                    if (mode == SettleMode.MERGE_SUMMARY && !memoryOff && memoryIngest != null
                            && memScope != null && res.summary() != null && !res.summary().isBlank()) {
                        memoryIngest.tapExec(memScope, "支线结算：" + (cur.name() == null ? "副本" : cur.name()), res.summary());
                    }
                    yield "{\"status\":\"settled\",\"mode\":\"" + mode.name().toLowerCase(java.util.Locale.ROOT)
                            + "\",\"scene_id\":" + cur.id()
                            + (res.mergedMessageId() != null ? ",\"merged_message_id\":" + res.mergedMessageId() : "")
                            + ",\"message\":\"" + (mode == SettleMode.DISCARD
                                ? "已丢弃副本过程并无损回到主线窗口。"
                                : "已将精炼结算写回主线与图谱记忆，副本过程已隔离，下轮起恢复主线窗口。") + "\"}";
                }
                default -> "{\"error\":\"不支持的 action，仅支持 status / fork / settle\"}";
            };
        } catch (RuntimeException e) {
            return "{\"error\":\"" + escapeJson(e.getMessage()) + "\"}";
        }
    }

    /** 捕获主线当前压缩大纲 + 最近 inheritTurns 轮主线对话，供分叉副本只读承接。 */
    private String captureMainlineBridge(String hubId, int inheritTurns) {
        StringBuilder sb = new StringBuilder();
        List<String> stages = jdbc.query("SELECT context_stage FROM hub_session WHERE id = ?",
                (rs, n) -> rs.getString(1), hubId);
        if (!stages.isEmpty() && stages.getFirst() != null && !stages.getFirst().isBlank()) {
            try {
                var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(stages.getFirst());
                String sum = node.path("summary").asText("");
                if (!sum.isBlank()) {
                    sb.append("【主线阶段摘要】\n").append(clip(sum, 1400)).append("\n\n");
                }
            } catch (Exception ignored) {
                // 忽略旧格式 stage
            }
        }
        if (inheritTurns > 0) {
            long boundary = segmentBoundary(hubId);
            record Pair(String userText, String assistantText) {}
            List<Pair> recent = jdbc.query(
                    "SELECT u.content, a.content FROM chat_turn t "
                            + "JOIN chat_message u ON u.id = t.trigger_message_id "
                            + "JOIN chat_message a ON a.id = t.reply_message_id "
                            + "WHERE t.session_id = ? AND t.scene_id IS NULL AND t.trigger_message_id > ? "
                            + "ORDER BY t.id DESC LIMIT ?",
                    (rs, n) -> new Pair(rs.getString(1), rs.getString(2)), hubId, boundary, inheritTurns);
            if (!recent.isEmpty()) {
                sb.append("【主线近期进展】\n");
                for (int i = recent.size() - 1; i >= 0; i--) {
                    Pair p = recent.get(i);
                    if (p.userText() != null && !p.userText().isBlank()) {
                        sb.append("用户：").append(clip(p.userText().replace('\n', ' '), 300)).append('\n');
                    }
                    if (p.assistantText() != null && !p.assistantText().isBlank()) {
                        sb.append("剧情/助手：").append(clip(p.assistantText().replace('\n', ' '), 500)).append('\n');
                    }
                }
            }
        }
        return sb.toString().strip();
    }

    private String summarizeSceneDeterministically(String hubId, long sceneId) {
        List<String> lines = jdbc.query(
                "SELECT m.role, m.content FROM chat_message m "
                        + "WHERE m.session_id = ? AND EXISTS ("
                        + "SELECT 1 FROM chat_turn t WHERE t.session_id = m.session_id AND t.scene_id = ? "
                        + "AND (t.trigger_message_id = m.id OR t.reply_message_id = m.id)) "
                        + "ORDER BY m.id ASC",
                (rs, n) -> rs.getString(1) + "：" + clip(rs.getString(2), 300), hubId, sceneId);
        if (lines.isEmpty()) {
            return null;
        }
        // 取首尾关键记录拼装紧凑确定性结算
        StringBuilder sb = new StringBuilder();
        int total = lines.size();
        for (int i = Math.max(0, total - 4); i < total; i++) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append("- ").append(lines.get(i));
        }
        return clip(sb.toString(), OUTCOME_MAX_CHARS);
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    /** 恢复已有任务段：仍有效的约束与续接重新装配，退出任务期间的其他过程不自动进入。 */
    @Transactional
    public SceneRow resume(String hubId, long sceneId) {
        requireSession(hubId);
        requireIdle(hubId);
        if (active(hubId) != null) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "已有进行中的任务段，请先结束再恢复其他任务");
        }
        SceneRow row = find(hubId, sceneId);
        if (row == null) {
            throw new DomainException(DomainException.ErrorKind.NOT_FOUND, "任务段不存在或不属于该会话");
        }
        if (!"ended".equals(row.status())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "该任务段不在可恢复状态");
        }
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE chat_scene SET status = 'active', updated_at = ? WHERE id = ?", now, sceneId);
        jdbc.update("UPDATE hub_session SET active_scene_id = ?, updated_at = ? WHERE id = ?", sceneId, now, hubId);
        publish(hubId);
        log.info("[ctx] scene.resume session={} scene={} name={}", hubId, sceneId, row.name());
        return new SceneRow(row.id(), row.sessionId(), row.name(), row.rolePrompt(), row.constraints(),
                "active", row.createdAt(), now);
    }

    /** 会话当前活动任务段；无则 null。 */
    public SceneRow active(String hubId) {
        List<SceneRow> rows = jdbc.query("SELECT " + COLS + " FROM chat_scene WHERE session_id = ? "
                + "AND status = 'active' ORDER BY id DESC LIMIT 1", ChatScenes::map, hubId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 普通段边界（message id 大于边界者属于当前普通段）；NULL 视为 0（旧会话全部入选）。 */
    public long segmentBoundary(String hubId) {
        List<Long> rows = jdbc.query(
                "SELECT COALESCE(context_segment_message_id, 0) FROM hub_session WHERE id = ?",
                (rs, n) -> rs.getLong(1), hubId);
        return rows.isEmpty() ? 0L : rows.getFirst();
    }

    /** 单聊 Turn 应归属的任务段 id（开始时捕获）；活动段不存在时为 null（普通段）。 */
    public Long activeSceneId(String hubId) {
        List<Long> rows = jdbc.query(
                "SELECT active_scene_id FROM hub_session WHERE id = ? AND active_scene_id IS NOT NULL "
                        + "AND EXISTS (SELECT 1 FROM chat_scene s WHERE s.id = hub_session.active_scene_id "
                        + "AND s.session_id = hub_session.id AND s.status = 'active')",
                (rs, n) -> rs.getLong(1), hubId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public SceneRow find(String hubId, long sceneId) {
        List<SceneRow> rows = jdbc.query("SELECT " + COLS + " FROM chat_scene WHERE session_id = ? AND id = ?",
                ChatScenes::map, hubId, sceneId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 判断会话当前活动任务段是否开启了临时角色扮演（统一读写两侧 Fiction 隔离判定来源）。 */
    public boolean isRoleplay(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return false;
        }
        Long sid = activeSceneId(hubId);
        if (sid == null) {
            return false;
        }
        SceneRow sc = find(hubId, sid);
        return sc != null && sc.rolePrompt() != null && !sc.rolePrompt().isBlank();
    }

    private SceneRow requireActive(String hubId, long sceneId) {
        SceneRow row = find(hubId, sceneId);
        if (row == null || !"active".equals(row.status())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "该任务段不是当前活动任务段");
        }
        return row;
    }

    private void requireSession(String hubId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM hub_session WHERE id = ? AND mode = 'ai'", Integer.class, hubId);
        if (count == null || count == 0) {
            throw new DomainException(DomainException.ErrorKind.NOT_FOUND, "单聊会话不存在: " + hubId);
        }
    }

    /** 切换只在安全点提交：生成中先让用户结束或取消当前轮。 */
    private void requireIdle(String hubId) {
        if (live.isRunning(hubId)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "该会话正在生成中，请先结束或取消当前轮再切换任务");
        }
    }

    private void publish(String hubId) {
        try {
            events.publish(new SessionEventBus.Event(hubId, SessionEventBus.KIND_SCENE, false, null));
        } catch (RuntimeException error) {
            log.warn("任务段切换事件发送失败: session={}", hubId, error);
        }
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        if (text.isEmpty()) {
            return null;
        }
        return text.codePointCount(0, text.length()) <= max ? text
                : text.substring(0, text.offsetByCodePoints(0, max));
    }

    private static SceneRow map(ResultSet rs, int rowNum) throws SQLException {
        return new SceneRow(rs.getLong("id"), rs.getString("session_id"), rs.getString("name"),
                rs.getString("role_prompt"), rs.getString("constraints"), rs.getString("status"),
                rs.getLong("created_at"), rs.getLong("updated_at"), rs.getString("parent_context"));
    }
}
