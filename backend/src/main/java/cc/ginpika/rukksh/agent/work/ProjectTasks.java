package cc.ginpika.rukksh.agent.work;

import static cc.ginpika.rukksh.shared.error.DomainException.*;

import cc.ginpika.rukksh.todo.TodoDtos.ItemRequest;
import cc.ginpika.rukksh.todo.TodoService;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Called inside WorkService's write transaction. Work items keep verification evidence and execution detail only. */
@Component
class ProjectTasks {
    private final JdbcTemplate db;
    private final TodoService todos;

    ProjectTasks(JdbcTemplate db, TodoService todos) { this.db=db; this.todos=todos; }

    void delegate(String owner,String goal,Work.Create request) {
        var task=todos.get(owner,request.todoId());
        if (!Objects.equals(task.projectId(),request.projectId()) || task.activeGoalId()!=null ||
                !Objects.equals(request.todoVersion(),task.version()) || !task.title().equals(request.objective())
                || task.closedAt()!=null) throw conflict("待办已变化，请刷新后核对");
        if (request.sessionId()!=null && todos.sessionItems(owner,request.sessionId()).stream()
                .noneMatch(t->t.id().equals(task.id()))) throw conflict("此待办未关联到当前会话");
        db.update("INSERT INTO todo_work(goal_id,item_id,todo_id,delegated,active) VALUES(?,0,?,1,1)",goal,task.id());
        todos.projectProgress(owner,task.id(),goal,task.state(),"已委托项目推进");
    }

    private record Link(long item,String todo,boolean delegated) {}

    void sync(String owner,Work.Goal goal,Work.Item item,Work.Channel channel) {
        String id=goal.id();
        Link link=db.query("SELECT item_id,todo_id,delegated FROM todo_work WHERE goal_id=? AND active=1",
                (r,n)->new Link(r.getLong(1),r.getString(2),r.getBoolean(3)),id).stream().findFirst().orElse(null);
        if (item!=null && item.todoId()==null) {
            if (link==null) {
                var task=todos.create(owner,new ItemRequest(item.title(),item.reason(),goal.projectId(),null,null,null));
                link=new Link(item.id(),task.id(),false);
                db.update("INSERT INTO todo_work(goal_id,item_id,todo_id,delegated,active) VALUES(?,?,?,0,1)",
                        id,item.id(),task.id());
            } else if (link.item()==0) {
                db.update("UPDATE todo_work SET item_id=? WHERE goal_id=? AND item_id=0",item.id(),id);
                link=new Link(item.id(),link.todo(),true);
            }
        }
        if (link==null) return;
        String taskId=link.todo();
        // A manual unlink must survive subsequent approvals, pauses and retries.
        boolean attached=channel!=null && channel.valid() && db.update("""
                INSERT INTO todo_session(session_id,todo_id,scope)
                SELECT session_id,?,scope FROM work_channel WHERE goal_id=? AND active=1
                ON CONFLICT(session_id,todo_id) DO UPDATE SET scope=excluded.scope,step_id=NULL
                WHERE todo_session.scope<>excluded.scope
                """,taskId,id)>0;
        var task=todos.get(owner,taskId);
        boolean planned=item!=null && link.item()==item.id();
        String status=planned ? item.status() : "";
        boolean delivered="done".equals(status);
        boolean release=delivered || "dropped".equals(status) || "done".equals(goal.phase());
        String state=task.state();
        String message="项目推进已更新";
        if (delivered) {
            state="done";
            message="项目已验收交付";
        } else if (release) {
            // Ending an assignment never discards the user's own task.
            state=link.delegated() ? (task.firstStartedAt()!=null ? "doing" : task.plannedOn()!=null ? "ready" : "idea") : "dropped";
            message=link.delegated() ? "委托结束，保留原待办" : "项目已放下该工作项";
        } else if (planned && !"candidate".equals(status)) {
            state="doing";
            message="Agent 正在推进";
        }
        if (release || attached || !state.equals(task.state()) || planned && item.todoId()==null)
            todos.projectProgress(owner,taskId,id,state,message);
        if (release) {
            db.update("UPDATE todo_work SET active=0 WHERE goal_id=? AND active=1",id);
            if (link.delegated() && !delivered && !"done".equals(goal.phase()))
                db.update("INSERT INTO todo_work(goal_id,item_id,todo_id,delegated,active) VALUES(?,0,?,1,1)",id,taskId);
        }
    }
}
