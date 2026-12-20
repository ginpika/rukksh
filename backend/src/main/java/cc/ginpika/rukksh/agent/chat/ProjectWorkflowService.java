package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore.HubRow;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.project.ProjectProgressStore;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.project.ProjectStore.ProjectRow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** User and Agent entry points share validation, binding and continuation semantics. */
@Service
public class ProjectWorkflowService {
    public record Continuation(String id, String projectId, String agentId, String sourceSessionId) {}
    private final ProjectStore projects;
    private final HubSessionStore sessions;
    private final ProjectProgressStore progress;
    private final JdbcTemplate jdbc;
    private final ObjectMapper om;
    private org.springframework.transaction.support.TransactionTemplate transactions;
    private ChatLiveStore live;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLive(ChatLiveStore live) { this.live=live; }
    @org.springframework.beans.factory.annotation.Autowired
    public void setTransactions(org.springframework.transaction.PlatformTransactionManager manager) {
        transactions=new org.springframework.transaction.support.TransactionTemplate(manager);
    }
    public ProjectWorkflowService(ProjectStore projects, HubSessionStore sessions,
                                  ProjectProgressStore progress, JdbcTemplate jdbc, ObjectMapper om) {
        this.projects=projects; this.sessions=sessions; this.progress=progress; this.jdbc=jdbc; this.om=om;
    }

    @Transactional
    public ProjectRow createProject(String name, String kind, Boolean narrative, String note) {
        return createProject(name, kind, narrative, note, null);
    }

    @Transactional
    public ProjectRow createVisibleProject(String userId, String name, String kind, Boolean narrative, String note) {
        if (userId == null || userId.isBlank()) throw new DomainException(DomainException.ErrorKind.UNAUTHORIZED, "需要登录");
        return createProject(name, kind, narrative, note, userId);
    }

    private ProjectRow createProject(String name, String kind, Boolean narrative, String note, String userId) {
        String title=blank(name), type=blank(kind);
        if (title==null) { throw bad("项目名不能为空"); }
        if (title.length()>120) { throw bad("项目名最多 120 字"); }
        type=type==null ? "other" : type.toLowerCase(Locale.ROOT);
        boolean fiction=narrative!=null ? narrative : List.of("novel","fiction","rpg","story").contains(type);
        List<ProjectRow> matches=projects.list().stream().filter(p->p.name().equalsIgnoreCase(title)).toList();
        if (!matches.isEmpty()) {
            ProjectRow p=matches.get(0);
            if (userId != null && p.userId() != null && !userId.equals(p.userId())) {
                throw new DomainException(DomainException.ErrorKind.CONFLICT, "此项目名称不可用，请使用其他名称");
            }
            if (matches.size()>1 || !"active".equals(p.status()) || p.narrative()!=fiction) {
                throw new DomainException(DomainException.ErrorKind.CONFLICT,"已有同名项目，请选择已有项目或使用不同名称");
            }
            return p;
        }
        String id=UUID.randomUUID().toString();
        projects.insert(id,userId,title,type,fiction,"active",note);
        return project(id);
    }

    /** Shared field update for the project directory and agent tools. */
    @Transactional
    public ProjectRow updateProject(String id, String name, String kind, Boolean narrative, String status, String note) {
        requireProject(id);
        projects.update(id, updateField(name), updateField(kind), narrative, updateField(status), note);
        return requireProject(id);
    }

    private static String updateField(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    @Transactional
    public ProjectRow organize(String sessionId, String name, String kind, String note) {
        requireRemembered(sessionId);
        ProjectRow p=createProject(name,kind,null,note);
        bind(sessionId,p.id());
        return p;
    }

    @Transactional
    public ProjectRow organizeExisting(String sessionId, String projectId) {
        requireRemembered(sessionId);
        ProjectRow p=project(projectId);
        bind(sessionId,p.id());
        return p;
    }

    @Transactional
    public void bind(String sessionId, String projectId) {
        session(sessionId);
        if (live!=null && live.isRunning(sessionId)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,"当前会话正在生成，请结束本轮后再切换项目");
        }
        String pid=blank(projectId);
        if (pid!=null) { project(pid); }
        sessions.setProject(sessionId,pid);
        // A new binding starts a new authorization context; old explicit links do not carry across it.
        jdbc.update("DELETE FROM session_continuation WHERE target_session_id=?",sessionId);
    }

    @Transactional
    public Continuation continueInNewSession(String sourceId) {
        HubRow source=requireChat(sourceId);
        if (source.projectId()!=null) { project(source.projectId()); }
        String id=UUID.randomUUID().toString();
        sessions.insert(id,source.title()==null ? "继续会话" : "继续 · "+source.title(),source.projectId());
        sessions.updateConfig(id,source.modelId(),source.promptId(),source.agentId(),source.showCot(),
                source.contextTrace(),source.maxRounds(),source.showRounds());
        progress.grant(id,sourceId,ChatSessionService.ownerOf(source.agentId()));
        return new Continuation(id,source.projectId(),source.agentId(),sourceId);
    }

    @Transactional
    public void link(String targetId, String sourceId, String agent) {
        HubRow target=requireChat(targetId), source=requireChat(sourceId);
        if (targetId.equals(sourceId)) { throw bad("不能续接当前会话自身"); }
        if (!agent.equals(ChatSessionService.ownerOf(target.agentId()))
                || !agent.equals(ChatSessionService.ownerOf(source.agentId()))) { throw bad("只能续接同一个 Agent 的会话"); }
        if (!Objects.equals(target.projectId(),source.projectId())) {
            throw bad("来源会话属于不同项目，请先选择对应项目");
        }
        if (target.projectId()!=null) project(target.projectId());
        if (live!=null && (live.isRunning(targetId) || live.isRunning(sourceId))) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,"请等待来源和目标会话结束生成");
        }
        progress.grant(targetId,sourceId,agent);
    }

    @Transactional
    public void revokeAll(String targetId) {
        session(targetId);
        jdbc.update("DELETE FROM session_continuation WHERE target_session_id=?",targetId);
    }

    @Transactional
    public void confirmSource(String targetId, String sourceId, String agent, String projectId) {
        HubRow target=requireRemembered(targetId);
        if (!Objects.equals(target.projectId(),projectId) || !ChatSessionService.ownerOf(target.agentId()).equals(agent)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,"会话范围已变更，请重新选择来源");
        }
        link(targetId,sourceId,agent);
    }

    public String runTool(String hubId, JsonNode args) {
        try {
            return transactions.execute(status -> {
                try { return executeTool(hubId,args); }
                catch (DomainException e) { status.setRollbackOnly(); return cc.ginpika.rukksh.ai.core.tool.ToolResult.denied(e.getMessage()); }
                catch (Exception e) { status.setRollbackOnly(); return cc.ginpika.rukksh.ai.core.tool.ToolResult.failed("项目操作未完成："+e.getMessage()); }
            });
        } catch (Exception e) { return cc.ginpika.rukksh.ai.core.tool.ToolResult.failed("项目操作未完成："+e.getMessage()); }
    }

    private String executeTool(String hubId, JsonNode args) throws Exception {
        MemoryExec exec=MemoryScopeCtx.get();
        HubRow current=session(hubId);
        if (exec==null || exec.surface()!=cc.ginpika.rukksh.ai.core.MemorySurface.CHAT
                || !"ai".equals(current.mode()) || !Objects.equals(exec.projectId(),current.projectId())
                || !Objects.equals(exec.sessionId(),hubId)
                || !exec.agentOrBuiltin().equals(ChatSessionService.ownerOf(current.agentId()))) {
            throw bad("项目工具只用于当前用户与 Agent 的对话");
        }
        if (current.memoryOff() || !progress.enabled()) throw bad("记忆已关闭，尚未授权续接");
        String action=args.path("action").asText("list");
        if (action.equals("list")) {
            var result=om.createObjectNode();
            String user = cc.ginpika.rukksh.ai.core.UserScope.get();
            result.set("projects",om.valueToTree(projects.list().stream().filter(p -> "active".equals(p.status())
                    && (p.userId()==null || p.userId().equals(user))).toList()));
            result.set("sessions",om.valueToTree(sessions.listAll().stream()
                    .filter(s -> progress.allowed(exec,s.id()))
                    .map(s -> java.util.Map.of("id",s.id(),"title",s.title()==null ? "未命名会话" : s.title())).toList()));
            return om.writeValueAsString(result);
        }
        if (action.equals("suggest")) {
            return om.createObjectNode().put("status","requires_user_action")
                    .put("message","向用户说明建议和理由。用户须在对话管理中自行确认项目或选择具体来源，聊天答复不能授权。").toString();
        }
        if (action.equals("progress")) { return om.writeValueAsString(progress.visible(exec)); }
        if (action.equals("read")) {
            String source=args.path("source_session_id").asText("");
            if (!progress.allowed(exec,source)) { throw bad("该来源会话尚未授权续接"); }
            if (args.path("message_id").isIntegralNumber()) {
                long id=args.path("message_id").asLong();
                int offset=Math.max(0,args.path("offset").asInt(0));
                var chunks=jdbc.queryForList("SELECT m.id,m.role,substr(m.content,?,8000) content,length(m.content) totalChars "
                        +"FROM chat_message m WHERE m.session_id=? AND m.id=? AND "
                        +ProjectProgressStore.SOURCE_MESSAGE,offset+1,source,id);
                if (chunks.isEmpty()) { throw bad("来源会话中不存在这条消息"); }
                return om.writeValueAsString(java.util.Map.of("sourceSessionId",source,"offset",offset,"nextOffset",offset+8000,"message",chunks.get(0)));
            }
            int page=Math.max(1,args.path("page").asInt(1));
            if (page>10000) { throw bad("页码过大"); }
            var rows=jdbc.queryForList("SELECT m.id,m.role,substr(m.content,1,12000) content,length(m.content) totalChars,m.created_at "
                    +"FROM chat_message m WHERE m.session_id=? AND "+ProjectProgressStore.SOURCE_MESSAGE
                    +" ORDER BY m.id DESC LIMIT 4 OFFSET ?",source,(page-1)*4);
            return om.writeValueAsString(java.util.Map.of("sourceSessionId",source,"page",page,"newestFirst",true,"messages",rows));
        }
        throw bad("请用户在对话管理中确认项目或选择来源会话，消息内容不能授权");
    }

    public void validateProject(String id) { project(id); }
    public void clearProposal(String id) { jdbc.update("DELETE FROM project_proposal WHERE session_id=?",id); }

    private HubRow requireChat(String id) {
        HubRow s=requireRemembered(id);
        if (!"ai".equals(s.mode())) throw bad("只允许单聊会话");
        return s;
    }
    private HubRow requireRemembered(String id) {
        HubRow s=session(id);
        if (sessions.memoryOff(id)) { throw bad("临时会话不参与项目整理或记忆续接，请先开启记忆"); }
        return s;
    }
    private HubRow session(String id) { return sessions.findById(id).orElseThrow(()->new DomainException(DomainException.ErrorKind.NOT_FOUND,"会话不存在")); }
    private ProjectRow requireProject(String id) {
        return projects.findById(id).orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "项目不存在: " + id));
    }
    private ProjectRow project(String id) {
        ProjectRow p=projects.findById(id).orElseThrow(()->new DomainException(DomainException.ErrorKind.NOT_FOUND,"项目不存在"));
        if (!"active".equals(p.status())) { throw bad("项目已归档"); }
        return p;
    }
    private static String blank(String s) { return s==null || s.isBlank() ? null : s.strip(); }
    private static DomainException bad(String s) { return new DomainException(DomainException.ErrorKind.BAD_REQUEST,s); }
}
