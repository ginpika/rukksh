package cc.ginpika.rukksh.agent.work;

import static cc.ginpika.rukksh.agent.work.Work.*;
import static cc.ginpika.rukksh.shared.error.DomainException.*;

import cc.ginpika.rukksh.agent.chat.ChatSessionService;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.heartbeat.store.PlanStore;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.project.ProjectStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkService {
    private final JdbcTemplate db;
    private final ProjectStore projects;
    private final AgentStore agents;
    private final PlanStore plans;
    private final CognitiveEvolutionStore evolution;
    private final WorkFlow flow;
    private final HubSessionStore sessions;
    private final ProjectTasks tasks;
    private final WorkContext context;
    private final WorkCoding coding;
    private final WorkChat chat;

    public WorkService(JdbcTemplate db, ProjectStore projects, AgentStore agents, PlanStore plans,
                       CognitiveEvolutionStore evolution, WorkFlow flow, HubSessionStore sessions,
                       ProjectTasks tasks, WorkContext context, WorkCoding coding, WorkChat chat) {
        this.chat=chat;
        this.coding = coding;
        this.db = db;
        this.projects = projects;
        this.agents = agents;
        this.plans = plans;
        this.evolution = evolution;
        this.flow = flow;
        this.sessions = sessions;
        this.tasks = tasks;
        this.context = context;
    }

    private static Goal map(ResultSet r, int n) throws SQLException {
        return new Goal(r.getString("id"),r.getString("project_id"),r.getString("agent_id"),r.getString("mode"),
                r.getString("objective"),r.getString("source_session"),r.getString("phase"),r.getBoolean("paused"),
                r.getLong("version"),r.getLong("next_at"),r.getString("direction"),r.getString("error"),
                r.getLong("updated_at"),r.getLong("lease_until") > System.currentTimeMillis());
    }

    public Goal find(String owner, String id) {
        return db.query("SELECT * FROM work_goal WHERE owner_id=? AND id=?",WorkService::map,owner,id)
                .stream().findFirst().orElseThrow(() -> notFound("目标不存在"));
    }

    private String unavailable(String owner, String projectId, String agentId) {
        var project = projects.findVisible(projectId,owner);
        if (project.isEmpty() || !"active".equals(project.get().status())) return "项目不可用或已暂停";
        if (agents.peer(agentId).isEmpty()) return "负责人已移除";
        if (!BuiltinAgents.CORE.equals(agentId) && !projects.members(projectId).contains(agentId)) return "负责人不是项目成员";
        return null;
    }

    public String automatic(String agentId) {
        if (!plans.heartbeat(agentId).map(PlanStore.HeartbeatRow::enabled).orElse(false)) return "负责人心跳未开启";
        if ("manual".equals(evolution.policy(agentId).mode())) return "负责人处于手动模式";
        if (!evolution.withinBudget(agentId)) return "成员自动运行预算不足或模型未定价";
        return null;
    }

    @Transactional
    public Goal create(String owner, Create req) {
        if (req == null || req.projectId() == null || req.objective() == null || req.objective().isBlank()
                || req.objective().length() > 1200 || req.mode() == null || !List.of("A","B","C","D").contains(req.mode()))
            throw badRequest("请指定项目、自主等级和 1200 字以内的目标");
        String agent = req.agentId() == null ? BuiltinAgents.CORE : req.agentId();
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        try {
            db.update("""
                    INSERT INTO work_goal(id,owner_id,project_id,agent_id,mode,objective,source_session,phase,next_at,created_at,updated_at)
                    VALUES(?,?,?,?,?,?,?,'discover',?,?,?)
                    """,id,owner,req.projectId(),agent,req.mode(),req.objective().strip(),req.sessionId(),now,now,now);
        } catch (DuplicateKeyException e) { throw conflict("该项目还有进行中的目标，请先结束或调整原目标"); }
        String reason = unavailable(owner,req.projectId(),agent);
        if (reason != null) throw forbidden(reason);
        if (req.sessionId() != null) {
            var s = sessions.findById(req.sessionId()).orElseThrow(() -> notFound("会话不存在"));
            if (!req.projectId().equals(s.projectId()) || s.memoryOff() || !"ai".equals(s.mode()))
                throw forbidden("仅可从本项目的非临时单聊转入");
            if (req.todoId()==null) throw badRequest("请指定关联的待办");
        }
        if (req.todoId()!=null) tasks.delegate(owner,id,req);
        if (req.coding()!=null) coding.enable(owner,find(owner,id),req.coding());
        var goal=find(owner,id);
        String recipient=req.reportSession()==null ? req.sessionId() : req.reportSession();
        if (recipient!=null && !recipient.isBlank()) chat.route(owner,goal,recipient);
        if (req.todoId()!=null) tasks.sync(owner,goal,null,chat.channel(goal));
        return goal;
    }

    public List<Notice> notices(String owner,String session) { return chat.notices(owner,session); }
    public void flushNotices() { chat.flush(); }
    public void refreshChannel(String id) { chat.refresh(id); }
    public Channel channel(Goal g) { return chat.channel(g); }

    private void notifyStage(Goal g) {
        var recipient=chat.channel(g);
        if (recipient==null || !recipient.valid()) return;
        var item=items(g.id()).stream().findFirst().orElse(null);
        var decision=decisions(g.id()).stream().filter(d->d.answer()==null).findFirst().orElse(null);
        chat.enqueue(g,item,decision,coding.history(g.id()).stream().findFirst().orElse(null),coding.config(g.id()));
    }

    public boolean isCoding(String id) { return coding.config(id)!=null; }

    /** Fast dashboard projection. No reports, evidence, attempts or model context in the polling response. */
    public List<Summary> inbox(String owner) {
        return db.query("""
                SELECT g.id,g.project_id,p.name AS project,COALESCE(a.name,'已移除') AS agent,
                       g.phase,g.paused,g.next_at,g.updated_at,COALESCE(d.question,i.title,g.objective) AS title,i.status,
                       EXISTS(SELECT 1 FROM work_coding c WHERE c.goal_id=g.id) AS coding
                FROM work_goal g JOIN project p ON p.id=g.project_id
                LEFT JOIN agent a ON a.id=g.agent_id
                LEFT JOIN work_decision d ON d.goal_id=g.id AND d.answer IS NULL
                LEFT JOIN work_item i ON i.id=(SELECT MAX(id) FROM work_item WHERE goal_id=g.id)
                WHERE g.owner_id=? AND (p.user_id IS NULL OR p.user_id=g.owner_id)
                  AND (g.phase <> 'done' OR i.status='done')
                ORDER BY (g.phase='done'),g.updated_at DESC
                """,(r,n) -> new Summary(r.getString("id"),r.getString("project_id"),r.getString("project"),
                r.getString("agent"),r.getString("phase"),r.getBoolean("paused"),r.getLong("next_at"),
                r.getLong("updated_at"),r.getString("title"),r.getString("status"),r.getBoolean("coding")),owner);
    }

    @Transactional(readOnly = true)
    public List<Board> boards(String owner, String projectId) {
        return db.query("""
                SELECT * FROM work_goal WHERE owner_id=? AND (? IS NULL OR project_id=?)
                ORDER BY (phase='waiting') DESC, (phase='done'), updated_at DESC
                """,WorkService::map,owner,projectId,projectId).stream()
                .filter(g -> projects.findVisible(g.projectId(),owner).isPresent())
                .map(g -> board(owner,g)).toList();
    }

    private Board board(String owner, Goal g) {
        String reason = unavailable(owner,g.projectId(),g.agentId());
        var attempts = db.query("""
                SELECT * FROM work_attempt WHERE goal_id=? ORDER BY started_at DESC LIMIT 12
                """,(r,n) -> new Attempt(r.getString("phase"),r.getObject("task_id")==null ? null : r.getLong("task_id"),
                r.getString("status"),r.getLong("started_at")),g.id());
        return new Board(g,projects.findById(g.projectId()).orElseThrow().name(),
                agents.peer(g.agentId()).map(AgentStore.AgentRow::name).orElse("已移除"),
                reason == null ? automatic(g.agentId()) : reason,items(g.id()),decisions(g.id()),attempts,coding.config(g.id()),coding.history(g.id()),chat.channel(g));
    }

    List<Item> items(String id) {
        return db.query("""
                SELECT i.*,w.todo_id FROM work_item i LEFT JOIN todo_work w ON w.goal_id=i.goal_id AND w.item_id=i.id
                WHERE i.goal_id=? ORDER BY i.id DESC
                """,(r,n) ->
                new Item(r.getLong("id"),r.getString("title"),r.getString("reason"),r.getString("plan"),
                        r.getString("criteria"),r.getString("status"),r.getString("report"),r.getString("evidence"),
                        r.getString("review"),r.getInt("revisions"),r.getString("source_digest"),r.getString("todo_id")),id);
    }

    private List<Decision> decisions(String id) {
        return db.query("SELECT * FROM work_decision WHERE goal_id=? ORDER BY id DESC",(r,n) ->
                new Decision(r.getLong("id"),r.getString("kind"),r.getString("question"),
                        r.getString("recommendation"),r.getString("answer"),r.getString("note")),id);
    }

    private Goal lock(String owner, String id) {
        db.update("UPDATE work_goal SET version=version WHERE id=? AND owner_id=?",id,owner);
        return find(owner,id);
    }

    @Transactional
    public Goal act(String owner, String id, Action req) {
        if (req == null || req.action() == null) throw badRequest("请选择操作");
        Goal g = lock(owner,id);
        long now = System.currentTimeMillis();
        String note = req.note() == null ? "" : req.note().strip();
        if (note.length() > 1200) throw badRequest("答复最多 1200 字");
        if (!"route".equals(req.action()) && (req.sessionId()!=null || req.messageId()!=null || req.advance()))
            chat.checkReply(owner,g,req);
        Decision d = null;
        if (req.decisionId() != null) {
            d = decisions(id).stream().filter(v -> v.id() == req.decisionId()).findFirst()
                    .orElseThrow(() -> conflict("决策不属于这个目标"));
            if (d.answer() != null && d.answer().equals(req.action()) && Objects.equals(d.note(),note)) return g;
            if (d.answer() != null) throw conflict("该决策已有答复");
        }
        if (g.version() != req.version() || g.phase().equals("done")) throw conflict("目标已变化，请刷新");
        if (g.busy() && coding.delivering(id)) throw conflict("正在写入已验收的变更，请稍后刷新");
        if ("route".equals(req.action())) {
            if (g.busy() || req.decisionId()!=null || req.messageId()!=null) throw conflict("请等待当前步骤结束");
            if (unavailable(owner,g.projectId(),g.agentId())!=null) throw forbidden("项目或成员不可用");
            chat.route(owner,g,req.sessionId());
            db.update("UPDATE work_goal SET version=version+1,updated_at=? WHERE id=?",now,id);
        } else if (req.action().equals("pause") || req.action().equals("resume")) {
            boolean pause = req.action().equals("pause");
            if (!pause && unavailable(owner,g.projectId(),g.agentId()) != null) throw conflict("项目或成员不可用");
            interrupt(id,now);
            coding.clear(id);
            db.update("""
                    UPDATE work_goal SET paused=?,lease_id=NULL,lease_until=NULL,error=NULL,
                    version=version+1,updated_at=?,next_at=? WHERE id=?
                    """,pause,now,now,id);
        } else if ("replan".equals(req.action()) && g.paused() && isCoding(id) && !g.phase().equals("waiting")) {
            db.update("UPDATE work_item SET status='dropped',updated_at=? WHERE goal_id=? AND status<>'done'",now,id);
            db.update("UPDATE work_goal SET paused=0 WHERE id=?",id);
            update(id,new Step("discover","请重新核对当前仓库和已交付内容。"+note,now),now);
        } else if (d != null && g.phase().equals("waiting")) {
            var current = items(id).stream().findFirst().orElse(null);
            if ("approve".equals(req.action())) {
                if (unavailable(owner,g.projectId(),g.agentId()) != null) throw conflict("项目或成员不可用");
                if (current != null && !current.sourceDigest().equals(context.read(owner,g).digest()))
                    throw conflict("项目资料已变化，请调整方向后重新分析");
            }
            update(id,flow.answer(g,d,current,req.action(),note,now),now);
        } else if ("end".equals(req.action()) && !g.phase().equals("waiting")) {
            interrupt(id,now);
            db.update("UPDATE work_item SET status='dropped',updated_at=? WHERE goal_id=? AND status<>'done'",now,id);
            update(id,new Step("done"),now);
        } else throw conflict("当前状态不支持此操作");
        Goal next=find(owner,id);
        tasks.sync(owner,next,items(id).stream().findFirst().orElse(null),
                "route".equals(req.action()) ? chat.channel(next) : null);
        if (req.advance() && req.messageId()!=null && d!=null && !next.paused()
                && List.of("discover","execute","verify").contains(next.phase())) {
            db.update("INSERT OR REPLACE INTO work_reply_run(goal_id,version) VALUES(?,?)",id,next.version());
        }
        if (("route".equals(req.action()) && (next.phase().equals("waiting") || next.error()!=null))
                || (d!=null && "approve".equals(req.action()) && d.kind().startsWith("review"))) notifyStage(next);
        return next;
    }

    /** The project deletion transaction holds the write lock. Retain attempts and delivered messages. */
    void endProject(String projectId) {
        var active = db.query("""
                SELECT owner_id,id,version FROM work_goal WHERE project_id=? AND phase<>'done'
                """, (r,n) -> new Target(r.getString(1),r.getString(2),r.getLong(3)), projectId);
        for (var goal : active) {
            Long pending = decisions(goal.id()).stream().filter(d -> d.answer()==null)
                    .map(Decision::id).findFirst().orElse(null);
            act(goal.owner(),goal.id(),new Action(goal.version(),"end",pending,"项目已删除"));
        }
        db.update("DELETE FROM work_reply_run WHERE goal_id IN (SELECT id FROM work_goal WHERE project_id=?)",projectId);
        db.update("""
                UPDATE work_notice SET discarded=1 WHERE message_id IS NULL AND channel_id IN
                (SELECT c.id FROM work_channel c JOIN work_goal g ON g.id=c.goal_id WHERE g.project_id=?)
                """,projectId);
        db.update("""
                UPDATE work_channel SET active=0 WHERE active=1 AND goal_id IN
                (SELECT id FROM work_goal WHERE project_id=?)
                """,projectId);
    }

    private void interrupt(String id,long now) {
        db.update("UPDATE work_attempt SET status='interrupted',finished_at=? WHERE goal_id=? AND status='running'",now,id);
    }

    private void update(String id, Step step, long now) {
        coding.clear(id);
        db.update("""
                UPDATE work_goal SET phase=?,direction=COALESCE(?,direction),next_at=?,updated_at=?,version=version+1,
                error=NULL,lease_id=NULL,lease_until=NULL WHERE id=?
                """,step.phase(),step.direction(),Math.max(now,step.nextAt()),now,id);
    }

    public record Target(String owner, String id, long version) {}
    public record Continuation(String agent,Target target) {}
    List<Continuation> continuations() {
        return db.query("""
                SELECT g.agent_id,g.owner_id,g.id,g.version FROM work_reply_run r
                JOIN work_goal g ON g.id=r.goal_id AND g.version=r.version
                JOIN project p ON p.id=g.project_id AND p.status='active' AND (p.user_id IS NULL OR p.user_id=g.owner_id)
                WHERE g.paused=0 AND g.phase IN ('discover','execute','verify')
                ORDER BY g.updated_at LIMIT 32
                """,(r,n)->new Continuation(r.getString(1),new Target(r.getString(2),r.getString(3),r.getLong(4))));
    }

    public Target due(String agent) {
        long now = System.currentTimeMillis();
        return db.query("""
                SELECT g.owner_id,g.id,g.version FROM work_goal g JOIN project p ON p.id=g.project_id
                JOIN agent a ON a.id=g.agent_id
                WHERE g.agent_id=? AND g.phase IN ('discover','execute','verify') AND g.paused=0
                AND p.status='active' AND (p.user_id IS NULL OR p.user_id=g.owner_id)
                AND (g.agent_id=? OR EXISTS(SELECT 1 FROM collaboration_project_member m
                    WHERE m.project_id=g.project_id AND m.agent_id=g.agent_id))
                AND g.next_at<=? AND COALESCE(g.lease_until,0)<=? ORDER BY g.next_at,g.created_at LIMIT 1
                """,(r,n) -> new Target(r.getString(1),r.getString(2),r.getLong(3)),agent,BuiltinAgents.CORE,now,now)
                .stream().findFirst().orElse(null);
    }

    @Transactional
    Job claim(Target target, boolean auto) {
        Goal g = lock(target.owner(),target.id());
        long now = System.currentTimeMillis();
        if (g.version() != target.version() || g.busy() || g.paused() || List.of("waiting","done").contains(g.phase())
                || unavailable(target.owner(),g.projectId(),g.agentId()) != null
                || auto && (g.nextAt()>now || automatic(g.agentId()) != null)) throw conflict("目标已变化或暂不可推进");
        String lease = UUID.randomUUID().toString();
        interrupt(g.id(),now);
        db.update("DELETE FROM work_reply_run WHERE goal_id=?",g.id());
        db.update("UPDATE work_goal SET lease_id=?, lease_until=?,version=version+1 WHERE id=?",lease,now+600000,g.id());
        db.update("INSERT INTO work_attempt(id,goal_id,phase,status,started_at) VALUES(?,?,?,'running',?)",
                lease,g.id(),g.phase(),now);
        return new Job(target.owner(),g,lease);
    }

    void registered(Job job, long task) {
        if (db.update("UPDATE work_attempt SET task_id=? WHERE id=? AND status='running'",task,job.lease()) != 1)
            throw conflict("执行已失效");
    }

    void authorized(Job job,boolean auto) {
        var g = find(job.owner(),job.goal().id());
        if (!g.busy() || g.version()!=job.goal().version()+1 ||
                unavailable(job.owner(),g.projectId(),g.agentId())!=null ||
                auto && (!plans.heartbeat(g.agentId()).map(PlanStore.HeartbeatRow::enabled).orElse(false)
                        || "manual".equals(evolution.policy(g.agentId()).mode()))) throw conflict("执行期间授权或状态已变化");
    }

    void checkModelBudget(Job job) {
        if (!evolution.withinBudget(job.goal().agentId(),true)) throw conflict("负责人自动运行预算不足或模型未定价");
    }

    void renew(Job job) {
        long now=System.currentTimeMillis();
        if (db.update("UPDATE work_goal SET lease_until=? WHERE id=? AND lease_id=? AND lease_until>?",
                now+600000,job.goal().id(),job.lease(),now)!=1) throw conflict("执行已失效");
    }

    @Transactional
    Goal commit(Job job, WorkContext.Snapshot source, com.fasterxml.jackson.databind.JsonNode result, boolean auto) {
        return finish(job,source,result,null,auto);
    }

    @Transactional
    Goal finish(Job job, WorkContext.Snapshot source, com.fasterxml.jackson.databind.JsonNode result,
                WorkCoding.Result code, boolean auto) {
        String id = job.goal().id();
        var g = lock(job.owner(),id);
        authorized(job,auto);
        boolean delivered = code!=null && code.delivered();
        if (!delivered && !source.digest().equals(context.read(job.owner(),g).digest())) throw conflict("项目资料已变化，请重新分析");
        var items = items(id);
        long now = System.currentTimeMillis();
        Step step;
        if (!delivered && !"discover".equals(g.phase()) && !items.getFirst().sourceDigest().equals(source.digest())) {
            db.update("UPDATE work_item SET status='dropped',updated_at=? WHERE id=?",now,items.getFirst().id());
            step = new Step("discover","资料发生变化，请重新核对。",now);
        } else if (code!=null && !"discover".equals(g.phase())) {
            step = coding.apply(g,items.getFirst(),code,now);
        } else step = flow.apply(g,items,source,code==null?result:code.answer(),now);
        db.update("UPDATE work_attempt SET status='done',finished_at=? WHERE id=?",now,job.lease());
        update(id,step,now);
        var next=find(job.owner(),id);
        tasks.sync(job.owner(),next,items(id).stream().findFirst().orElse(null),
                "discover".equals(g.phase()) ? chat.channel(next) : null);
        if (step.phase().equals("waiting") || step.phase().equals("done") ||
                step.phase().equals("discover") && !g.phase().equals("discover")) notifyStage(next);
        return next;
    }

    @Transactional
    void failed(Job job, String error) {
        long now = System.currentTimeMillis();
        db.update("UPDATE work_attempt SET status='failed',finished_at=? WHERE id=? AND status='running'",now,job.lease());
        if (db.update("""
                UPDATE work_goal SET lease_id=NULL,lease_until=NULL,paused=1,error=?,updated_at=?,version=version+1
                WHERE id=? AND lease_id=?
                """,error,now,job.goal().id(),job.lease())==1) {
            coding.clear(job.goal().id());
            notifyStage(find(job.owner(),job.goal().id()));
        }
    }
}
