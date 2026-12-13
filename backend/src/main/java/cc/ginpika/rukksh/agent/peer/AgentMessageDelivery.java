package cc.ginpika.rukksh.agent.peer;

import cc.ginpika.rukksh.agent.chat.ChatThreads;
import cc.ginpika.rukksh.agent.chat.SessionEventBus;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.runtime.AgentRunner;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEvent;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventType;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 把成员答复写回来源会话（单聊与群聊统一落 chat_message）。 */
@Component
public class AgentMessageDelivery {
    private final HubSessionStore sessions;
    private final ChatThreads chats;
    private final TurnStore turns;
    private final JdbcTemplate jdbc;
    private final SessionEventBus sessionEvents;
    private final RuntimeEventBus runtimeEvents;
    private final TransactionTemplate transactions;

    public AgentMessageDelivery(HubSessionStore sessions, ChatThreads chats, TurnStore turns,
                                JdbcTemplate jdbc,
                                SessionEventBus sessionEvents, RuntimeEventBus runtimeEvents,
                                TransactionTemplate transactions) {
        this.sessions = sessions;
        this.chats = chats;
        this.turns = turns;
        this.jdbc = jdbc;
        this.sessionEvents = sessionEvents;
        this.runtimeEvents = runtimeEvents;
        this.transactions = transactions;
    }

    public void deliver(String hubId, String recipientId, String recipientName, AgentRunner.Outcome outcome,
                        String sourceTurnId) {
        var session = sessions.findById(hubId).orElse(null);
        if (session == null) return;
        String result = TaskStore.ST_DONE.equals(outcome.status()) ? outcome.output()
                : (outcome.error() == null ? "执行失败。" : outcome.error());
        String body = "【" + recipientName + " · 工作消息 #" + outcome.execId() + "】\n\n" + result;
        if ("group".equals(session.mode()) || "multi-agent".equals(session.mode())) {
            Long messageId = transactions.execute(status -> {
                if (sourceTurnId == null || !Boolean.TRUE.equals(jdbc.query("""
                        SELECT 1 FROM group_turn t JOIN chat_message m
                          ON m.session_id=t.session_id AND m.id=t.trigger_id AND m.role='user'
                        WHERE t.session_id=? AND t.turn_id=?
                        """, rs -> { return rs.next(); }, hubId, sourceTurnId))) return null;
                long now = System.currentTimeMillis();
                jdbc.update("INSERT INTO chat_message(session_id, role, peer_id, peer_name, content, kind, created_at) "
                                + "VALUES(?, 'peer', ?, ?, ?, ?, ?)",
                        hubId, recipientId, recipientName, body, ChatMessageStore.KIND_AGENT_MESSAGE, now);
                Long id = jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
                sessions.touch(hubId, null);
                return id;
            });
            if (messageId != null) {
                runtimeEvents.publish(RuntimeEvent.of(RuntimeEventType.AGENT_MESSAGE, hubId, recipientId,
                        null, Long.toString(outcome.execId()), null, Map.of("messageId", messageId)));
                sessionEvents.publish(new SessionEventBus.Event(hubId,
                        SessionEventBus.KIND_DELIVERED, true, session.title()));
            }
        } else {
            var title = transactions.execute(status -> {
                if (sourceTurnId != null && !turns.triggerPresent(hubId, sourceTurnId)) return null;
                return chats.appendAssistantMessage(hubId, body, ChatMessageStore.KIND_AGENT_MESSAGE);
            });
            if (title != null) {
                title.ifPresent(value -> sessionEvents.publish(new SessionEventBus.Event(hubId,
                        SessionEventBus.KIND_DELIVERED, true, value)));
            }
        }
    }
}
