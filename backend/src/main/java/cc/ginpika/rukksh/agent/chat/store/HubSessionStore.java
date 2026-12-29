package cc.ginpika.rukksh.agent.chat.store;

import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * hub_session（AI 会话）。M0 单用户中枢：不落 owner 列；多租户化时再按用户分表/加列。
 *
 * <p>model_id / prompt_id / show_cot / context_trace / max_rounds / show_rounds 为「…」菜单在该会话的选择
 * （会话级配置）：前两者 NULL=回退设置页默认项，show_cot 缺省显示思维链，context_trace 缺省不把思考/工具调用
 * 带入上下文，max_rounds 仅保留旧数据库兼容，不再控制执行，show_rounds 缺省不在思维链分段右侧标轮次。
 *
 * <p>unread 为首页「最近会话」的未读标记：潜意识子代理往会话投递消息时置位，用户打开会话即清零。
 */
@Repository
public class HubSessionStore {

    public record HubRow(String id, String title, String mode, String modelId, String promptId,
                         String agentId, String projectId, boolean showCot, boolean contextTrace,
                         int maxRounds, boolean showRounds, boolean unread, Long createdAt,
                         Long updatedAt, boolean memoryOff, boolean autoCompact,
                         Long pinnedAt, Long archivedAt) {
        public HubRow(String id, String title, String mode, String modelId, String promptId,
                      String agentId, String projectId, boolean showCot, boolean contextTrace,
                      int maxRounds, boolean showRounds, boolean unread, Long createdAt,
                      Long updatedAt, boolean memoryOff, boolean autoCompact) {
            this(id, title, mode, modelId, promptId, agentId, projectId, showCot, contextTrace,
                    maxRounds, showRounds, unread, createdAt, updatedAt, memoryOff, autoCompact, null, null);
        }

        public HubRow(String id, String title, String mode, String modelId, String promptId, String agentId,
                      String projectId, boolean showCot, boolean trace, int rounds, boolean showRounds,
                      boolean unread, Long createdAt, Long updatedAt) {
            this(id, title, mode, modelId, promptId, agentId, projectId, showCot, trace, rounds, showRounds,
                    unread, createdAt, updatedAt, false, true, null, null);
        }

        public boolean pinned() {
            return pinnedAt != null;
        }

        public boolean archived() {
            return archivedAt != null;
        }
    }

    private static final String COLS =
            "id, title, mode, model_id, prompt_id, agent_id, project_id, show_cot, context_trace, "
                    + "max_rounds, show_rounds, unread, created_at, updated_at, memory_off, "
                    + "COALESCE(auto_compact, 1) AS auto_compact, pinned_at, archived_at";

    private final JdbcTemplate jdbc;

    public HubSessionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String hubId, String title) {
        insert(hubId, title, null);
    }

    /** 新建会话（可绑定项目）：projectId 为空 = 无项目（记忆归属退化为 Agent 私有） */
    public void insert(String hubId, String title, String projectId) {
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO hub_session(id, title, mode, project_id, created_at, updated_at) "
                        + "VALUES(?,?, 'ai', ?, ?, ?)",
                hubId, title, projectId, now, now);
    }

    /** 绑定 / 解绑会话所属项目：项目变更时同步重置压缩检查点与活动任务段，避免跨项目残留 */
    @Transactional
    public int setProject(String hubId, String projectId) {
        long revision = contextScopeRevision(hubId);
        int updated = jdbc.update("""
                UPDATE hub_session SET project_id = ?, updated_at = ?,
                    context_scope_revision = CASE WHEN NULLIF(project_id, '') IS NOT NULLIF(?, '')
                        THEN COALESCE(context_scope_revision, 0) + 1 ELSE context_scope_revision END,
                    context_stage = CASE WHEN NULLIF(project_id, '') IS NULLIF(?, '') THEN context_stage END,
                    active_scene_id = CASE WHEN NULLIF(project_id, '') IS NULLIF(?, '') THEN active_scene_id END
                WHERE id = ?
                """, projectId, System.currentTimeMillis(), projectId, projectId, projectId, hubId);
        if (updated > 0) {
            closeScenesAfterRebinding(hubId, revision);
        }
        return updated;
    }

    /** 回退后的执行不能继续使用回退前的压缩摘要；各任务段自己的压缩快照一并失效。 */
    @Transactional
    public void invalidateContextStage(String hubId) {
        jdbc.update("""
                UPDATE hub_session SET context_scope_revision = COALESCE(context_scope_revision, 0) + 1,
                    context_stage = NULL WHERE id = ? AND mode = 'ai'
                """, hubId);
        jdbc.update("UPDATE chat_scene SET stage = NULL WHERE session_id = ?", hubId);
    }

    /** 会话当前的续接授权代号（R7 Manifest 对照）；不存在按 0。 */
    public long contextScopeRevision(String hubId) {
        List<Long> rows = jdbc.query(
                "SELECT COALESCE(context_scope_revision, 0) FROM hub_session WHERE id = ?",
                (rs, n) -> rs.getLong(1), hubId);
        return rows.isEmpty() ? 0L : rows.getFirst();
    }

    /** Context Engine v3：读取持久化在会话上的已加载延迟工具顺序表（跨重启保持 tools 前缀稳定）。 */
    public List<String> loadedTools(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return List.of();
        }
        try {
            List<String> rows = jdbc.query(
                    "SELECT loaded_tools_json FROM hub_session WHERE id = ?",
                    (rs, n) -> rs.getString(1), hubId);
            if (rows.isEmpty() || rows.getFirst() == null || rows.getFirst().isBlank()) {
                return List.of();
            }
            var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(rows.getFirst());
            if (!node.isArray()) return List.of();
            List<String> out = new ArrayList<>();
            node.forEach(item -> {
                String name = item.asText("").strip();
                if (!name.isEmpty()) out.add(name);
            });
            return out;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    /** Context Engine v3：按首次激活顺序持久化本会话已加载的延迟工具名。 */
    public void saveLoadedTools(String hubId, java.util.Collection<String> names) {
        if (hubId == null || hubId.isBlank() || names == null) {
            return;
        }
        try {
            String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(List.copyOf(names));
            jdbc.update("UPDATE hub_session SET loaded_tools_json = ? WHERE id = ?", json, hubId);
        } catch (Exception ignored) {
            // 极老测试库无列时静默降级为进程内 LRU 缓存
        }
    }

    /** 有新消息时刷新 updated_at，并按需回填标题（首条消息截断做标题） */
    public void touch(String hubId, String title) {
        jdbc.update(
                "UPDATE hub_session SET updated_at = ?, title = COALESCE(title, ?) WHERE id = ?",
                System.currentTimeMillis(), title, hubId);
    }

    /** 更新会话配置（「…」菜单选择）：仅更新非 null 项，未传的保持原值 */
    @Transactional
    public void updateConfig(String hubId, String modelId, String promptId, String agentId, Boolean showCot,
                             Boolean contextTrace, Integer maxRounds, Boolean showRounds) {
        updateConfig(hubId, modelId, promptId, agentId, showCot, contextTrace, maxRounds, showRounds, null);
    }

    @Transactional
    public void updateConfig(String hubId, String modelId, String promptId, String agentId, Boolean showCot,
                             Boolean contextTrace, Integer maxRounds, Boolean showRounds, Boolean autoCompact) {
        long revision = agentId == null ? 0 : contextScopeRevision(hubId);
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (modelId != null) {
            sets.add("model_id = ?");
            args.add(modelId);
        }
        if (promptId != null) {
            sets.add("prompt_id = ?");
            args.add(promptId);
        }
        if (agentId != null) {
            /* 空串 = 清除，回到内置 Agent（与 model_id/prompt_id 的「空=回退默认」同口径，落 NULL 更干净） */
            String newAgent = agentId.isBlank() ? null : agentId;
            sets.add("agent_id = ?");
            args.add(newAgent);
            String owner = BuiltinAgents.CORE.equals(newAgent) ? null : newAgent;
            sets.add("""
                    context_scope_revision = CASE WHEN NULLIF(NULLIF(agent_id, ''), ?) IS NOT ?
                        THEN COALESCE(context_scope_revision, 0) + 1 ELSE context_scope_revision END
                    """);
            args.add(BuiltinAgents.CORE);
            args.add(owner);
            sets.add("context_stage = CASE WHEN NULLIF(NULLIF(agent_id, ''), ?) IS ? THEN context_stage END");
            args.add(BuiltinAgents.CORE);
            args.add(owner);
            sets.add("active_scene_id = CASE WHEN NULLIF(NULLIF(agent_id, ''), ?) IS ? THEN active_scene_id END");
            args.add(BuiltinAgents.CORE);
            args.add(owner);
        }
        if (showCot != null) {
            sets.add("show_cot = ?");
            args.add(showCot ? 1 : 0);
        }
        if (autoCompact != null) {
            sets.add("auto_compact = ?");
            args.add(autoCompact ? 1 : 0);
        }
        if (contextTrace != null) {
            sets.add("context_trace = ?");
            args.add(contextTrace ? 1 : 0);
        }
        if (maxRounds != null) {
            sets.add("max_rounds = ?");
            args.add(maxRounds);
        }
        if (showRounds != null) {
            sets.add("show_rounds = ?");
            args.add(showRounds ? 1 : 0);
        }
        if (sets.isEmpty()) {
            return;
        }
        args.add(hubId);
        int updated = jdbc.update("UPDATE hub_session SET " + String.join(", ", sets) + " WHERE id = ?",
                args.toArray());
        if (agentId != null && updated > 0) {
            closeScenesAfterRebinding(hubId, revision);
        }
    }

    private void closeScenesAfterRebinding(String hubId, long revision) {
        if (revision != contextScopeRevision(hubId)) clearLinks(hubId);
        jdbc.update("""
                UPDATE chat_scene SET stage = NULL,
                    updated_at = CASE WHEN status = 'active' THEN ? ELSE updated_at END,
                    status = CASE WHEN status = 'active' THEN 'ended' ELSE status END
                WHERE session_id = ? AND (stage IS NOT NULL OR status = 'active') AND EXISTS (
                    SELECT 1 FROM hub_session h WHERE h.id = chat_scene.session_id
                        AND h.active_scene_id IS NULL AND COALESCE(h.context_scope_revision, 0) <> ?)
                """, System.currentTimeMillis(), hubId, revision);
    }

    public Optional<HubRow> findById(String hubId) {
        List<HubRow> rows = jdbc.query(
                "SELECT " + COLS + " FROM hub_session WHERE id = ?",
                HubSessionStore::map, hubId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 最近一个未归档首页会话（按 COALESCE(updated_at, created_at) 倒序）；圆桌会话（mode='multi-agent'）不算 */
    public Optional<HubRow> latest() {
        List<HubRow> rows = jdbc.query(
                "SELECT " + COLS + " FROM hub_session WHERE mode = 'ai' AND archived_at IS NULL "
                        + "ORDER BY COALESCE(updated_at, created_at) DESC LIMIT 1",
                HubSessionStore::map);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 首页「最近会话」列表：只含 mode='ai' 的会话（圆桌由圆桌页单独查，见 RoundtableSessionStore） */
    public List<HubRow> listAll() {
        return jdbc.query(
                "SELECT " + COLS + " FROM hub_session WHERE mode = 'ai' "
                        + "ORDER BY COALESCE(updated_at, created_at) DESC",
                HubSessionStore::map);
    }

    public record SessionActivity(HubRow session, long lastInteractionAt) {}

    /** 默认仅列出未归档会话；利用 (session_id, id) 索引取最后一条消息，避免修改配置/重命名/置顶时重排会话。 */
    public List<SessionActivity> listWithActivity() {
        return listWithActivity(false);
    }

    public List<SessionActivity> listWithActivity(boolean includeArchived) {
        String filter = includeArchived ? "WHERE mode = 'ai'" : "WHERE mode = 'ai' AND archived_at IS NULL";
        return jdbc.query("SELECT " + COLS + """
                , COALESCE((SELECT m.created_at FROM chat_message m
                            WHERE m.session_id = s.id AND m.role IN ('user', 'assistant')
                            ORDER BY m.id DESC LIMIT 1), s.created_at) AS last_interaction_at
                FROM hub_session s\s""" + filter + "\nORDER BY COALESCE(updated_at, created_at) DESC",
                (rs, n) -> new SessionActivity(map(rs, n), rs.getLong("last_interaction_at")));
    }

    public Optional<SessionActivity> findActivityById(String hubId) {
        List<SessionActivity> rows = jdbc.query("SELECT " + COLS + """
                , COALESCE((SELECT m.created_at FROM chat_message m
                            WHERE m.session_id = s.id AND m.role IN ('user', 'assistant')
                            ORDER BY m.id DESC LIMIT 1), s.created_at) AS last_interaction_at
                FROM hub_session s WHERE s.id = ?
                """, (rs, n) -> new SessionActivity(map(rs, n), rs.getLong("last_interaction_at")), hubId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 手动重命名会话：不刷新 updated_at，避免重命名打乱最近会话排序。 */
    public int rename(String hubId, String title) {
        return jdbc.update("UPDATE hub_session SET title = ? WHERE id = ? AND mode = 'ai'", title, hubId);
    }

    /** 置顶 / 取消置顶单聊会话：置顶写入当前毫秒时间（已置顶时保持原时间），取消置顶清零。 */
    public int setPinned(String hubId, boolean pinned) {
        if (pinned) {
            return jdbc.update(
                    "UPDATE hub_session SET pinned_at = COALESCE(pinned_at, ?) WHERE id = ? AND mode = 'ai' AND archived_at IS NULL",
                    System.currentTimeMillis(), hubId);
        }
        return jdbc.update("UPDATE hub_session SET pinned_at = NULL WHERE id = ? AND mode = 'ai'", hubId);
    }

    /** 归档 / 恢复单聊会话：归档同时清除置顶标记，避免已归档会话停留在已固定列表。 */
    public int setArchived(String hubId, boolean archived) {
        if (archived) {
            return jdbc.update(
                    "UPDATE hub_session SET archived_at = COALESCE(archived_at, ?), pinned_at = NULL WHERE id = ? AND mode = 'ai'",
                    System.currentTimeMillis(), hubId);
        }
        return jdbc.update("UPDATE hub_session SET archived_at = NULL WHERE id = ? AND mode = 'ai'", hubId);
    }

    /** 删除会话与旧圆桌关联；返回会话行数（0 = 不存在）。消息与轮次由调用方先行清理。 */
    @Transactional
    public int delete(String hubId) {
        LegacySessionCleanup.deleteForSession(jdbc, hubId);
        clearLinks(hubId);
        jdbc.update("DELETE FROM conversation_history_block WHERE session_id=?", hubId);
        return jdbc.update("DELETE FROM hub_session WHERE id = ?", hubId);
    }

    /** 按标题查未归档会话（同名可能有多条，取最近更新的一条） */
    public Optional<HubRow> findByTitle(String title) {
        List<HubRow> rows = jdbc.query(
                "SELECT " + COLS + " FROM hub_session WHERE title = ? AND mode='ai' AND archived_at IS NULL AND COALESCE(memory_off,0)=0 "
                        + "ORDER BY COALESCE(updated_at, created_at) DESC LIMIT 1",
                HubSessionStore::map, title);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 同名复用、无则新建：返回会话 id（潜意识子代理按会话名投递时的落点） */
    @Transactional
    public String openOrCreate(String title) {
        Optional<HubRow> existing = findByTitle(title);
        if (existing.isPresent()) {
            return existing.get().id();
        }
        String hubId = UUID.randomUUID().toString();
        insert(hubId, title);
        return hubId;
    }

    /** 标记会话有未读投递（首页「最近会话」打点） */
    public void markUnread(String hubId) {
        jdbc.update("UPDATE hub_session SET unread = 1 WHERE id = ?", hubId);
    }

    /** 清零未读（用户打开会话查看时） */
    public void clearUnread(String hubId) {
        jdbc.update("UPDATE hub_session SET unread = 0 WHERE id = ?", hubId);
    }

    /** 临时会话（不进记忆）：1=本次不写 memory_event、不提炼。老库该列为 NULL 时视作 0 */
    public boolean memoryOff(String hubId) {
        Integer v = jdbc.query("SELECT memory_off FROM hub_session WHERE id = ?",
                rs -> rs.next() ? rs.getInt(1) : null, hubId);
        return v != null && v != 0;
    }

    private void clearLinks(String hubId) {
        cc.ginpika.rukksh.project.ConversationHistory.clearLinks(jdbc, hubId);
        jdbc.update("DELETE FROM session_continuation WHERE target_session_id=? OR source_session_id=?", hubId, hubId);
    }

    /** 运行时切换「本次不记入记忆」（会话「…」菜单） */
    @Transactional
    public void setMemoryOff(String hubId, boolean off) {
        if (off) clearLinks(hubId);
        // Freeze the previous mode on turns from that interval, including pre-migration sessions.
        jdbc.update("""
                UPDATE chat_turn SET history_private=(SELECT memory_off FROM hub_session WHERE id=?)
                WHERE session_id=? AND history_private IS NULL
                  AND EXISTS (SELECT 1 FROM hub_session WHERE id=? AND memory_off<>?)
                """, hubId, hubId, hubId, off ? 1 : 0);
        jdbc.update("UPDATE hub_session SET memory_off = ? WHERE id = ?", off ? 1 : 0, hubId);
    }

    /**
     * 仅在标题仍为空时写标题：自动生成的标题不覆盖用户手动命名 / 已生成的标题。
     *
     * <p>与 {@link #touch} 的 {@code COALESCE} 同一语义，但显式收窄到「空串也算空」——
     * 因为自动命名可能晚于首条消息到达，届时不能把已有的占位标题顶掉。
     */
    public void setTitleIfAbsent(String hubId, String title) {
        if (title == null || title.isBlank()) {
            return;
        }
        jdbc.update("UPDATE hub_session SET title = ?, updated_at = ? "
                        + "WHERE id = ? AND (title IS NULL OR title = '')",
                title.trim(), System.currentTimeMillis(), hubId);
    }

    private static HubRow map(ResultSet rs, int rowNum) throws SQLException {
        return new HubRow(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("mode"),
                rs.getString("model_id"),
                rs.getString("prompt_id"),
                rs.getString("agent_id"),
                rs.getString("project_id"),
                rs.getInt("show_cot") != 0,
                rs.getInt("context_trace") != 0,
                0,
                rs.getInt("show_rounds") != 0,
                rs.getInt("unread") != 0,
                rs.getLong("created_at"),
                rs.getObject("updated_at") == null ? null : rs.getLong("updated_at"), rs.getInt("memory_off") != 0,
                rs.getInt("auto_compact") != 0,
                rs.getObject("pinned_at") == null ? null : rs.getLong("pinned_at"),
                rs.getObject("archived_at") == null ? null : rs.getLong("archived_at"));
    }
}
