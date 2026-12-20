package cc.ginpika.rukksh.ai.core;

import cc.ginpika.rukksh.config.MemoryProps;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Shared decision for memory tools, derived records and recall traces, including delegated work. */
@Component
public class MemoryAccess {
    private final JdbcTemplate jdbc;
    private final MemoryProps props;

    public MemoryAccess(JdbcTemplate jdbc, MemoryProps props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public boolean enabled() { return props.isEnabled(); }

    public boolean allowed(MemoryExec scope) {
        if (!enabled() || scope == null) return false;
        if (scope.taskId() != null && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM memory_retracted_source WHERE ref=?)",
                Boolean.class, "task:" + scope.taskId()))) return false;
        if (scope.sessionId() == null) return true;
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM hub_session WHERE id=? AND COALESCE(memory_off,0)=0)",
                Boolean.class, scope.sessionId()));
    }

    /** Check the live binding again after a model call, including a switch to temporary mode. */
    public boolean currentConversation(MemoryExec scope) {
        if (!allowed(scope)) return false;
        if (scope.surface()!=MemorySurface.CHAT || scope.sessionId()==null) return true;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM hub_session WHERE id=? AND project_id IS ? AND COALESCE(memory_off,0)=0
                  AND ((mode='ai' AND COALESCE(NULLIF(agent_id,''),'builtin')=?)
                    OR (mode IN ('group','multi-agent') AND EXISTS (SELECT 1 FROM json_each(CASE WHEN json_valid(member_ids) THEN member_ids ELSE '[]' END) WHERE value=?))))
                """,Boolean.class,scope.sessionId(),scope.projectId(),scope.agentOrBuiltin(),scope.agentOrBuiltin()));
    }

    /** Verify a completed user turn in the write transaction. Copied messages never vote again. */
    public String inputMode(MemoryExec scope, long messageId, String text, long observedAt) {
        if (!allowed(scope)) return null;
        return jdbc.query("""
                SELECT s.mode FROM hub_session s JOIN chat_message m ON m.session_id=s.id
                WHERE s.id=? AND s.project_id IS ? AND m.id=? AND m.role='user' AND m.content=? AND m.created_at=?
                  AND s.active_scene_id IS NULL
                  AND NOT EXISTS (SELECT 1 FROM chat_turn t WHERE t.trigger_message_id=m.id AND t.scene_id IS NOT NULL)
                  AND (s.mode<>'ai' OR COALESCE(NULLIF(s.agent_id,''),'builtin')=?)
                  AND NOT EXISTS (SELECT 1 FROM chat_message_origin o WHERE o.message_id=m.id)
                """, rs -> rs.next() ? rs.getString(1) : null, scope.sessionId(), scope.projectId(),
                messageId, text, observedAt, scope.agentOrBuiltin());
    }

    /** Background only. Never expose another conversation, branch or role-play as clarification context. */
    public String previousReply(MemoryExec scope, long messageId) {
        if (scope.surface()!=MemorySurface.CHAT || scope.identityOrInferred()!=MemoryIdentity.REAL
                || scope.sessionId()==null || !allowed(scope)) return null;
        return jdbc.query("""
                SELECT substr(m.content,-1200) FROM hub_session s JOIN chat_message u ON u.session_id=s.id
                JOIN chat_message m ON m.id=(SELECT max(id) FROM chat_message WHERE session_id=s.id AND id<u.id)
                JOIN chat_turn t ON t.session_id=s.id AND t.reply_message_id=m.id
                WHERE s.id=? AND s.mode='ai' AND s.project_id IS ? AND COALESCE(NULLIF(s.agent_id,''),'builtin')=?
                  AND s.active_scene_id IS NULL AND t.scene_id IS NULL AND t.trigger_source='USER_INPUT'
                  AND m.role='assistant' AND m.kind IS NULL AND u.id=? AND u.role='user'
                  AND NOT EXISTS (SELECT 1 FROM chat_message_origin WHERE message_id IN (m.id,u.id))
                  AND NOT EXISTS (SELECT 1 FROM memory_retracted_source WHERE ref='chat_message:'||m.id)
                  AND NOT EXISTS (SELECT 1 FROM session_continuation WHERE target_session_id=s.id AND status='user_confirmed')
                """, rs -> rs.next()?rs.getString(1):null, scope.sessionId(),scope.projectId(),scope.agentOrBuiltin(),messageId);
    }

    public boolean traceAllowed() {
        MemoryExec scope = MemoryScopeCtx.get();
        return scope == null ? enabled() : allowed(scope);
    }
}
