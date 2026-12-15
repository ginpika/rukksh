package cc.ginpika.rukksh.agent.group;

import cc.ginpika.rukksh.agent.chat.store.LegacySessionCleanup;
import cc.ginpika.rukksh.agent.member.SessionMemberLookup;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import cc.ginpika.rukksh.shared.error.DomainException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 统一多智能体群聊存储：直接复用 {@code hub_session}（{@code mode='group'}，同时兼容旧 {@code mode='multi-agent'}）
 * 与 {@code chat_message}（{@code peer_id / peer_name / context}），不引入平行数据孤岛。
 */
@Repository
public class GroupSessionStore implements SessionMemberLookup {

    public static final String MODE = "group";
    public static final String LEGACY_MODE = "multi-agent";
    public static final String DEFAULT_ROUTING = "auto";

    public record GroupRow(String id, String title, String mode, String projectId, String modelId,
                           String routingMode, List<String> memberIds, String contextStage,
                           boolean memoryOff, long revision, long createdAt, Long updatedAt) {
    }

    public record GroupMessageRow(long id, String sessionId, String role, String peerId, String peerName,
                                  String content, String reasoning, String trace, String toolRounds,
                                  String kind, String context, long createdAt) {
    }

    public record CompactionStage(long cutoffMessageId, int compactedCount, String summary, long updatedAt) {
    }

    private static final String SESSION_COLS =
            "id, title, mode, project_id, model_id, prompt_id, routing_mode, member_ids, context_stage, "
                    + "memory_off, COALESCE(context_scope_revision,0) AS revision, created_at, updated_at";

    private final JdbcTemplate jdbc;
    private final ObjectMapper om;

    public GroupSessionStore(JdbcTemplate jdbc, ObjectMapper om) {
        this.jdbc = jdbc;
        this.om = om;
    }

    public GroupRow create(String title, List<String> memberIds, String projectId,
                           String modelId, String routingMode) {
        return create(title,memberIds,projectId,modelId,routingMode,false);
    }

    public GroupRow create(String title, List<String> memberIds, String projectId,
                           String modelId, String routingMode, boolean memoryOff) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        String routing = normalizeRouting(routingMode);
        String membersJson = writeMembers(memberIds);
        String cleanTitle = title == null || title.isBlank() ? null : title.strip();
        String cleanProject = projectId == null || projectId.isBlank() ? null : projectId.strip();
        String cleanModel = modelId == null || modelId.isBlank() ? null : modelId.strip();
        jdbc.update(
                "INSERT INTO hub_session(id, title, mode, model_id, routing_mode, project_id, member_ids, "
                        + "created_at, updated_at, memory_off) VALUES(?,?,?, ?,?,?,?, ?,?,?)",
                id, cleanTitle, MODE, cleanModel, routing, cleanProject, membersJson, now, now, memoryOff ? 1 : 0);
        return findById(id).orElseThrow();
    }

    @Override
    public Optional<String> memberIdsJson(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        List<String> rows = jdbc.query(
                "SELECT member_ids FROM hub_session WHERE id = ?",
                (rs, n) -> rs.getString(1), sessionId);
        return rows.isEmpty() || rows.getFirst() == null ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public Optional<GroupRow> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        List<GroupRow> rows = jdbc.query(
                "SELECT " + SESSION_COLS + " FROM hub_session WHERE id = ? AND mode IN (?, ?)",
                this::mapSession, id, MODE, LEGACY_MODE);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<GroupRow> listAll() {
        return jdbc.query(
                "SELECT " + SESSION_COLS + " FROM hub_session WHERE mode IN (?, ?) "
                        + "ORDER BY COALESCE(updated_at, created_at) DESC",
                this::mapSession, MODE, LEGACY_MODE);
    }

    @Transactional
    public GroupRow update(String id, String title, List<String> memberIds, String projectId,
                           String modelId, String routingMode) {
        long now = System.currentTimeMillis();
        if (title != null) {
            jdbc.update("UPDATE hub_session SET title = ?, updated_at = ? WHERE id = ?",
                    title.isBlank() ? null : title.strip(), now, id);
        }
        if (memberIds != null) {
            jdbc.update("UPDATE hub_session SET member_ids = ?, updated_at = ? WHERE id = ?",
                    writeMembers(memberIds), now, id);
        }
        if (projectId != null) {
            String clean = projectId.isBlank() ? null : projectId.strip();
            jdbc.update("UPDATE hub_session SET project_id = ?, context_stage = NULL, context_scope_revision=COALESCE(context_scope_revision,0)+1, updated_at = ? WHERE id = ?",
                    clean, now, id);
        }
        if (modelId != null) {
            jdbc.update("UPDATE hub_session SET model_id = ?, updated_at = ? WHERE id = ?",
                    modelId.isBlank() ? null : modelId.strip(), now, id);
        }
        if (routingMode != null) {
            jdbc.update("UPDATE hub_session SET routing_mode = ?, updated_at = ? WHERE id = ?",
                    normalizeRouting(routingMode), now, id);
        }
        return findById(id).orElseThrow();
    }

    public void setTitleIfAbsent(String id, String title) {
        if (title == null || title.isBlank()) {
            return;
        }
        jdbc.update("UPDATE hub_session SET title = ?, updated_at = ? "
                        + "WHERE id = ? AND (title IS NULL OR TRIM(title) = '')",
                title.strip(), System.currentTimeMillis(), id);
    }

    public void touch(String id) {
        jdbc.update("UPDATE hub_session SET updated_at = ? WHERE id = ?", System.currentTimeMillis(), id);
    }

    @Transactional
    public boolean delete(String id) {
        boolean isGroup = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM hub_session WHERE id = ? AND mode IN (?, ?))",
                Boolean.class, id, MODE, LEGACY_MODE));
        if (!isGroup) {
            return false;
        }
        jdbc.update("DELETE FROM group_turn WHERE session_id = ?", id);
        jdbc.update("DELETE FROM chat_turn WHERE session_id = ?", id);
        jdbc.update("DELETE FROM chat_message WHERE session_id = ?", id);
        LegacySessionCleanup.deleteForSession(jdbc, id);
        return jdbc.update("DELETE FROM hub_session WHERE id = ? AND mode IN (?, ?)",
                id, MODE, LEGACY_MODE) > 0;
    }

    public long insertMessage(String sessionId, String role, String peerId, String peerName,
                              String content, String reasoning, String trace, String toolRounds,
                              String kind, String context) {
        long now = System.currentTimeMillis();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO chat_message(session_id, role, peer_id, peer_name, content, "
                            + "reasoning, trace, tool_rounds, kind, context, created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, sessionId);
            ps.setString(2, role);
            ps.setString(3, peerId);
            ps.setString(4, peerName);
            ps.setString(5, content);
            ps.setString(6, reasoning);
            ps.setString(7, trace);
            ps.setString(8, toolRounds);
            ps.setString(9, kind);
            ps.setString(10, context);
            ps.setLong(11, now);
            return ps;
        }, key);
        touch(sessionId);
        Number id = key.getKey();
        return id == null ? -1L : id.longValue();
    }

    public List<GroupMessageRow> listMessages(String sessionId) {
        return jdbc.query(
                "SELECT id, session_id, role, peer_id, peer_name, content, reasoning, trace, "
                        + "NULL AS tool_rounds, kind, NULL AS context, created_at "
                        + "FROM chat_message WHERE session_id = ? ORDER BY id",
                GroupSessionStore::mapMessage, sessionId);
    }

    public List<GroupMessageRow> page(String session, Long before, int limit) {
        return jdbc.query("""
                SELECT id, session_id, role, peer_id, peer_name, content, reasoning, trace,
                       NULL tool_rounds, kind, NULL context, created_at
                FROM chat_message WHERE session_id=? AND id<? ORDER BY id DESC LIMIT ?
                """, GroupSessionStore::mapMessage, session, before == null ? Long.MAX_VALUE : before,
                Math.clamp(limit,1,100)).reversed();
    }

    public record MessageStats(int count, long lastInteractionAt) {}

    public MessageStats messageStats(GroupRow group) {
        return jdbc.queryForObject("""
                SELECT COUNT(*), COALESCE(MAX(created_at), ?) FROM chat_message
                WHERE session_id = ? AND role IN ('user', 'peer', 'assistant')
                """, (rs, n) -> new MessageStats(rs.getInt(1), rs.getLong(2)), group.createdAt(), group.id());
    }

    public Optional<String> messageContext(String sessionId, long messageId) {
        List<String> rows = jdbc.query(
                "SELECT context FROM chat_message WHERE session_id = ? AND id = ?",
                (rs, n) -> rs.getString(1), sessionId, messageId);
        return rows.isEmpty() || rows.getFirst() == null ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<GroupMessageRow> timeline(String id, long after) {
        return jdbc.query("""
                SELECT id, session_id, role, peer_id, peer_name, content, NULL reasoning, NULL trace,
                       NULL tool_rounds, kind, NULL context, created_at
                FROM chat_message WHERE session_id=? AND id>? AND role<>'event' ORDER BY id
                """, GroupSessionStore::mapMessage, id, after);
    }

    public void linkTurn(String id, long trigger, String turnId) {
        jdbc.update("INSERT INTO group_turn VALUES(?,?,?)", turnId, id, trigger);
    }

    public record Discard(List<Long> messages, List<String> turns, long fromTime) {}

    /** Take the SQLite write lock before validating the exact target and observed tail. */
    @Transactional
    public int rewind(String id, long from, Long expectedLast, java.util.function.Consumer<Discard> retract) {
        int changed = jdbc.update("""
                UPDATE hub_session SET context_scope_revision=COALESCE(context_scope_revision,0)+1,
                    context_stage=NULL, updated_at=?
                WHERE id=? AND mode IN ('group','multi-agent')
                  AND EXISTS (SELECT 1 FROM chat_message WHERE session_id=? AND id=? AND role='user')
                  AND (? IS NULL OR ?=(SELECT max(id) FROM chat_message WHERE session_id=?))
                """, System.currentTimeMillis(), id, id, from, expectedLast, expectedLast, id);
        if (changed != 1) throw new DomainException(DomainException.ErrorKind.CONFLICT, "群聊记录已变化，请刷新后再回退");
        var ids = jdbc.queryForList("SELECT id FROM chat_message WHERE session_id=? AND id>=?", Long.class, id, from);
        var turns = jdbc.queryForList("SELECT turn_id FROM group_turn WHERE session_id=? AND trigger_id>=?", String.class, id, from);
        // Earlier versions stored only the group:<session>:<trigger>:... replay key.
        for (String key : jdbc.queryForList("SELECT turn_id FROM memory_snapshot WHERE session_id=?", String.class, id)) {
            String prefix = "group:" + id + ":";
            if (key.startsWith(prefix)) {
                String trigger = key.substring(prefix.length()).split(":", 2)[0];
                if (trigger.matches("[0-9]{1,18}") && Long.parseLong(trigger) >= from) turns.add(key);
            }
        }
        long time = jdbc.queryForObject("SELECT created_at FROM chat_message WHERE id=?", Long.class, from);
        retract.accept(new Discard(ids, turns.stream().distinct().toList(), time));
        jdbc.update("DELETE FROM group_turn WHERE session_id=? AND trigger_id>=?", id, from);
        return jdbc.update("DELETE FROM chat_message WHERE session_id=? AND id>=?", id, from);
    }

    public CompactionStage readStage(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            CompactionStage stage = om.readValue(json, CompactionStage.class);
            return stage != null && stage.cutoffMessageId() > 0 && stage.summary() != null && !stage.summary().isBlank()
                    ? stage : null;
        } catch (Exception e) {
            return null;
        }
    }

    public boolean saveCompactionStage(GroupRow expected, CompactionStage stage) {
        try {
            return jdbc.update("""
                    UPDATE hub_session SET context_stage=?, updated_at=?
                    WHERE id=? AND COALESCE(context_scope_revision,0)=?
                      AND project_id IS ? AND context_stage IS ?
                    """, om.writeValueAsString(stage), System.currentTimeMillis(), expected.id(),
                    expected.revision(), expected.projectId(), expected.contextStage()) == 1;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("群聊摘要序列化失败", e);
        }
    }

    public void clearCompactionStage(String sessionId) {
        jdbc.update("UPDATE hub_session SET context_stage = NULL, updated_at = ? WHERE id = ?",
                System.currentTimeMillis(), sessionId);
    }

    public static String normalizeRouting(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_ROUTING;
        }
        return switch (raw.strip().toLowerCase()) {
            case "all", "mention", "round_robin", "auto" -> raw.strip().toLowerCase();
            default -> DEFAULT_ROUTING;
        };
    }

    private String writeMembers(List<String> memberIds) {
        if (memberIds == null || memberIds.isEmpty()) {
            return null;
        }
        List<String> clean = memberIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::strip)
                .distinct()
                .toList();
        if (clean.isEmpty()) {
            return null;
        }
        try {
            return om.writeValueAsString(clean);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> readMembers(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            List<String> parsed = om.readValue(raw, new TypeReference<List<String>>() {
            });
            return parsed == null ? List.of() : parsed;
        } catch (Exception e) {
            return List.of();
        }
    }

    private GroupRow mapSession(ResultSet rs, int rowNum) throws SQLException {
        String rm = rs.getString("routing_mode");
        String routing = (rm != null && !rm.isBlank()) ? rm : rs.getString("prompt_id");
        return new GroupRow(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("mode"),
                rs.getString("project_id"),
                rs.getString("model_id"),
                normalizeRouting(routing),
                readMembers(rs.getString("member_ids")),
                rs.getString("context_stage"),
                rs.getInt("memory_off") != 0, rs.getLong("revision"),
                rs.getLong("created_at"),
                rs.getObject("updated_at") == null ? null : rs.getLong("updated_at"));
    }

    private static GroupMessageRow mapMessage(ResultSet rs, int rowNum) throws SQLException {
        return new GroupMessageRow(
                rs.getLong("id"),
                rs.getString("session_id"),
                rs.getString("role"),
                rs.getString("peer_id"),
                rs.getString("peer_name"),
                rs.getString("content"),
                rs.getString("reasoning"),
                rs.getString("trace"),
                rs.getString("tool_rounds"),
                rs.getString("kind"),
                rs.getString("context"),
                rs.getLong("created_at"));
    }
}
