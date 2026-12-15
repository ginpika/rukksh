package cc.ginpika.rukksh.agent.chat;

import static cc.ginpika.rukksh.shared.error.DomainException.*;
import static cc.ginpika.rukksh.todo.TodoDtos.*;

import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.todo.TodoService;
import cc.ginpika.rukksh.todo.TodoStore;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/** Conversations select existing tasks by ID. Only the replaceable execution plan lives in chat_todo. */
@Service
public class SessionTasks {
    private final JdbcTemplate db;
    private final TodoService todos;
    private final HubSessionStore sessions;
    private final ApplicationEventPublisher events;
    private final SessionEventBus bus;

    public SessionTasks(JdbcTemplate db, TodoService todos, HubSessionStore sessions,
                        ApplicationEventPublisher events, SessionEventBus bus) {
        this.db=db; this.todos=todos; this.sessions=sessions; this.events=events; this.bus=bus;
    }

    @TransactionalEventListener
    public void refresh(TodoStore.Changed changed) {
        bus.publish(new SessionEventBus.Event(changed.sessionId(),SessionEventBus.KIND_TODO,false,null));
    }

    public java.util.List<Item> list(String owner,String session) {
        return todos.sessionItems(owner,session);
    }

    private HubSessionStore.HubRow session(String id) {
        var row=sessions.findById(id).orElseThrow(()->notFound("会话不存在"));
        if (row.memoryOff() || !"ai".equals(row.mode())) throw forbidden("仅普通单聊可以关联待办");
        return row;
    }

    @Transactional
    public Item create(String owner, String session, ItemRequest req) {
        var row=session(session);
        var input=new ItemRequest(req.title(),req.note(),req.projectId()==null ? row.projectId() : req.projectId(),
                req.plannedOn(),req.dueAt(),null);
        var task=todos.create(owner,input);
        link(row,task,null);
        return task;
    }

    @Transactional
    public Item attach(String owner,String id,String todoId) {
        var task=todos.get(owner,todoId);
        link(session(id),task,null);
        return task;
    }

    private void link(HubSessionStore.HubRow row,Item task,Long step) {
        if (row.projectId()!=null && !row.projectId().equals(task.projectId()))
            throw conflict("请关联当前项目的待办");
        if (db.update("""
                INSERT INTO todo_session(session_id,todo_id,scope,step_id) VALUES(?,?,?,?)
                ON CONFLICT(session_id,todo_id) DO UPDATE SET scope=excluded.scope,step_id=excluded.step_id
                WHERE todo_session.scope<>excluded.scope
                """,row.id(),task.id(),sessions.contextScopeRevision(row.id()),step)>0)
            events.publishEvent(new TodoStore.Changed(row.id()));
    }

    @Transactional
    public void detach(String owner,String id,String todoId) {
        session(id);
        todos.get(owner,todoId);
        if (db.update("DELETE FROM todo_session WHERE session_id=? AND todo_id=?",id,todoId)>0)
            events.publishEvent(new TodoStore.Changed(id));
    }

    public record Step(long id, String content, String status, String note, String todoId) {}

    public java.util.List<Step> steps(String owner,String id) {
        var row=sessions.findById(id).orElseThrow(()->notFound("会话不存在"));
        if (!"ai".equals(row.mode())) throw forbidden("仅支持单聊");
        return db.query("""
                SELECT c.id,c.content,c.status,c.note,t.id FROM chat_todo c
                LEFT JOIN todo_session l ON l.session_id=c.session_id AND l.step_id=c.id AND l.scope=?
                LEFT JOIN personal_todo t ON t.id=l.todo_id AND t.owner_id=?
                WHERE c.session_id=? AND c.owner IS ? ORDER BY c.seq
                """,(r,n)->new Step(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5)),
                sessions.contextScopeRevision(id),owner,id,ChatSessionService.ownerOf(row.agentId()));
    }

    @Transactional
    public Item promote(String owner,String id,long stepId) {
        var row=session(id);
        var step=steps(owner,id).stream().filter(s->s.id()==stepId).findFirst()
                .orElseThrow(()->conflict("执行步骤已变化，请刷新后重试"));
        if (step.todoId()!=null) return todos.get(owner,step.todoId());
        String title=step.content();
        String note=Objects.toString(step.note(),"");
        if (title.length()>160) {
            note=title+"\n"+note;
            title=title.substring(0,159)+"…";
        }
        var task=todos.create(owner,new ItemRequest(title,note,row.projectId(),null,null,null));
        link(row,task,stepId);
        return task;
    }
}
