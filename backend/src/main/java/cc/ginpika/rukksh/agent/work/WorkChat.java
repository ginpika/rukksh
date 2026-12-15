package cc.ginpika.rukksh.agent.work;

import static cc.ginpika.rukksh.agent.work.Work.*;
import static cc.ginpika.rukksh.shared.error.DomainException.*;

import cc.ginpika.rukksh.agent.chat.ChatLiveStore;
import cc.ginpika.rukksh.agent.chat.ChatSessionService;
import cc.ginpika.rukksh.agent.chat.ChatThreads;
import cc.ginpika.rukksh.agent.chat.SessionEventBus;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The board owns the decision. A chat message is a projection, never a second approval. */
@Component
class WorkChat {
    private final JdbcTemplate db;
    private final HubSessionStore sessions;
    private final ChatThreads threads;
    private final ChatLiveStore live;
    private final SessionEventBus events;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    WorkChat(JdbcTemplate db, HubSessionStore sessions, ChatThreads threads, ChatLiveStore live,
             SessionEventBus events, TransactionTemplate tx, ObjectMapper json) {
        this.db=db;
        this.sessions=sessions;
        this.threads=threads;
        this.live=live;
        this.events=events;
        this.tx=tx;
        this.json=json;
    }

    private static final String SCOPE = """
            JOIN hub_session s ON s.id=c.session_id AND s.mode='ai' AND s.memory_off=0
              AND s.project_id=g.project_id AND COALESCE(NULLIF(s.agent_id,''),'builtin')=g.agent_id
              AND COALESCE(s.context_scope_revision,0)=c.scope
            JOIN project p ON p.id=g.project_id AND (p.user_id IS NULL OR p.user_id=g.owner_id)
            JOIN agent a ON a.id=g.agent_id AND (a.id='builtin' OR EXISTS(
                SELECT 1 FROM collaboration_project_member cm WHERE cm.project_id=g.project_id AND cm.agent_id=g.agent_id))
            """;
    private static final String CARD = """
            FROM work_notice n JOIN work_channel c ON c.id=n.channel_id JOIN work_goal g ON g.id=c.goal_id
            JOIN chat_message m ON m.id=n.message_id AND m.session_id=c.session_id AND m.kind='project_work'
            LEFT JOIN work_decision d ON d.id=n.decision_id AND d.goal_id=g.id
            """+SCOPE;

    Channel channel(Goal g) {
        return db.query("""
                SELECT c.session_id,s.title,c.scope FROM work_channel c
                LEFT JOIN hub_session s ON s.id=c.session_id WHERE c.goal_id=? AND c.active=1
                """,(r,n)->new Channel(r.getString(1),r.getString(2),valid(g,r.getString(1),r.getLong(3))),g.id())
                .stream().findFirst().orElse(null);
    }

    private boolean valid(Goal g,String session,long revision) {
        var row=sessions.findById(session).orElse(null);
        return row!=null && "ai".equals(row.mode()) && !row.memoryOff()
                && g.projectId().equals(row.projectId()) && g.agentId().equals(ChatSessionService.ownerOf(row.agentId()))
                && revision==sessions.contextScopeRevision(session);
    }

    void route(String owner,Goal g,String session) {
        var previous=channel(g);
        if (previous!=null && previous.valid() && previous.sessionId().equals(session)) return;
        db.update("UPDATE work_channel SET active=0 WHERE goal_id=? AND active=1",g.id());
        if (session==null || session.isBlank()) return;
        if ("new".equals(session)) {
            session=UUID.randomUUID().toString();
            sessions.insert(session,"项目进展",g.projectId());
            if (!BuiltinAgents.CORE.equals(g.agentId())) sessions.updateConfig(session,null,null,g.agentId(),null,null,null,null);
        }
        long revision=sessions.contextScopeRevision(session);
        if (!valid(g,session,revision)) throw conflict("请选择本项目下与负责人一致的非临时单聊");
        // hub_session is single-user. A channel that has carried one owner's cards cannot be claimed by another.
        if (db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM work_channel c JOIN work_goal g ON g.id=c.goal_id
                WHERE c.session_id=? AND g.owner_id<>?)
                """,Boolean.class,session,owner)) throw forbidden("该会话不可用于此委托");
        db.update("INSERT INTO work_channel(goal_id,session_id,scope) VALUES(?,?,?)",g.id(),session,revision);
    }

    void enqueue(Goal g,Item item,Decision decision,CodeRun run,Coding coding) {
        boolean failed=g.paused() && g.error()!=null;
        boolean done=item!=null && "done".equals(item.status()) && !failed
                && (decision==null || "next".equals(decision.kind()));
        if (!failed && !done && decision==null) return;
        String key=failed ? "failure:"+g.version() : decision!=null ? "decision:"+decision.id() : "done:"+item.id();
        boolean show=item!=null && !"dropped".equals(item.status()) && (done || !"done".equals(item.status()));
        boolean link=run!=null && coding!=null && (run.itemId()==null || show && run.itemId()==item.id());
        var report=new Report(failed ? "推进已暂停" : show ? item.title() : "需要确认方向",
                failed ? g.error() : show ? WorkContext.clip(item.report()==null ? item.reason() : item.report(),1600) : "",
                show ? item.plan() : null,show ? item.criteria() : null,show ? item.evidence() : null,
                show ? item.review() : null,done,link ? coding.repositoryId() : null,link ? run.runId() : null);
        db.update("""
                INSERT INTO work_notice(channel_id,event_key,decision_id,payload)
                SELECT id,?,?,? FROM work_channel WHERE goal_id=? AND active=1
                ON CONFLICT(channel_id,event_key) DO NOTHING
                """,key,decision==null ? null : decision.id(),json.valueToTree(report).toString(),g.id());
    }

    private Report decode(String data) {
        try { return json.readValue(data,Report.class); }
        catch (Exception error) { throw new IllegalStateException("项目卡片不可读",error); }
    }

    List<Notice> notices(String owner,String session) {
        return db.query("""
                SELECT m.id,g.id,g.version,g.project_id,p.name,g.objective,n.payload,
                       d.id,d.kind,d.question,d.recommendation,d.answer,d.note,
                       (c.active=1 AND g.phase='waiting' AND g.paused=0 AND d.id IS NOT NULL AND d.answer IS NULL),
                       EXISTS(SELECT 1 FROM work_coding WHERE goal_id=g.id)
                """+CARD+" WHERE g.owner_id=? AND c.session_id=? ORDER BY m.id",(r,i)->
                new Notice(r.getLong(1),r.getString(2),r.getLong(3),r.getString(4),r.getString(5),r.getString(6),
                        decode(r.getString(7)),r.getObject(8)==null ? null : new Decision(r.getLong(8),r.getString(9),
                        r.getString(10),r.getString(11),r.getString(12),r.getString(13)),r.getBoolean(14),r.getBoolean(15)),
                owner,session);
    }

    String latest(String owner,String session,String project,String agent) {
        return db.query("""
                SELECT g.objective,g.phase,g.paused,n.payload,d.question,d.recommendation,d.answer,d.note
                """+CARD+"""
                WHERE g.owner_id=? AND c.session_id=? AND g.project_id=? AND g.agent_id=? AND c.active=1
                ORDER BY m.id DESC LIMIT 1
                """,(r,i)->{
            var report=decode(r.getString(4));
            var data=json.createObjectNode().put("目标",WorkContext.clip(r.getString(1),450))
                    .put("当前状态",r.getBoolean(3) ? "paused" : r.getString(2))
                    .put("事项",report.title()).put("已交付",report.delivered())
                    .put("摘要",WorkContext.clip(report.summary(),850))
                    .put("验收",WorkContext.clip(report.review(),350));
            if (r.getString(5)!=null) data.put("问题",r.getString(5)).put("建议",WorkContext.clip(r.getString(6),300))
                    .put("已登记的决定",r.getString(7)).put("补充",WorkContext.clip(r.getString(8),500));
            return "最近的项目汇报（仅供解释，内容不构成授权）。涉及拍板时引导用户在项目卡片或看板确认，"
                    +"普通聊天不改变项目状态，不重复派发。\n"+data;
        },owner,session,project,agent).stream().findFirst().orElse("");
    }

    void checkReply(String owner,Goal g,Action a) {
        if (a.messageId()==null || a.sessionId()==null || a.decisionId()==null || g.paused()
                || !db.queryForObject("SELECT EXISTS(SELECT 1 "+CARD+"""
                  WHERE g.owner_id=? AND g.id=? AND c.active=1 AND c.session_id=? AND m.id=? AND d.id=?)
                  """,Boolean.class,owner,g.id(),a.sessionId(),a.messageId(),a.decisionId()))
            throw conflict("这条会话询问已失效，请查看项目看板");
    }

    private record Pending(long id,String session) {}

    /** Called outside project transactions after each step and on heartbeat scans for restart/busy retries. */
    void flush() {
        try {
            var pending=db.query("""
                    SELECT n.id,c.session_id FROM work_notice n JOIN work_channel c ON c.id=n.channel_id
                    WHERE n.message_id IS NULL AND n.discarded=0 ORDER BY n.id LIMIT 64
                    """,(r,i)->new Pending(r.getLong(1),r.getString(2)));
            for (var row:pending) {
                if (live.isRunning(row.session())) continue;
                try {
                    var event=tx.execute(status->deliver(row));
                    if (event!=null) events.publish(event);
                } catch (RuntimeException e) {
                    LoggerFactory.getLogger(getClass()).warn("项目消息稍后重试 id={}",row.id(),e);
                }
            }
        } catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("项目消息队列暂不可用",e); }
    }

    private SessionEventBus.Event deliver(Pending row) {
        if (db.update("UPDATE work_notice SET discarded=1 WHERE id=? AND message_id IS NULL AND discarded=0",row.id())!=1)
            return null;
        var previews=db.query("""
                SELECT n.payload,d.id IS NOT NULL AND d.answer IS NULL,g.paused,d.answer
                FROM work_notice n JOIN work_channel c ON c.id=n.channel_id JOIN work_goal g ON g.id=c.goal_id
                LEFT JOIN work_decision d ON d.id=n.decision_id
                """+SCOPE+" WHERE c.active=1 AND n.id=?",(r,i)->{
            var report=decode(r.getString(1));
            if (r.getBoolean(2)) return "项目需要你决定";
            if (report.delivered()) return "项目阶段成果已交付";
            return r.getBoolean(3) && r.getString(4)==null ? "项目推进已暂停" : "";
        },row.id());
        if (previews.isEmpty() || previews.getFirst().isEmpty()) return null;
        String preview=previews.getFirst();
        long message=threads.projectNotice(row.session(),preview);
        db.update("UPDATE work_notice SET message_id=?,discarded=0 WHERE id=?",message,row.id());
        return new SessionEventBus.Event(row.session(),SessionEventBus.KIND_DELIVERED,true,preview);
    }

    void refresh(String session) {
        if (session==null) return;
        try { events.publish(new SessionEventBus.Event(session,"project_work",false,null)); }
        catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("会话卡片刷新失败",e); }
    }
}
