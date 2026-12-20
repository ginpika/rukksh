package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;

import cc.ginpika.rukksh.agent.runtime.AgentToolRouter;
import cc.ginpika.rukksh.ai.computer.terminal.TerminalService;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.peer.AgentMessageService;
import cc.ginpika.rukksh.ai.core.AgentScope;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolRisk;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import cc.ginpika.rukksh.ai.core.tool.ToolValidator;
import cc.ginpika.rukksh.ai.core.tool.chat.RequestUserInputTool;
import cc.ginpika.rukksh.ai.core.tool.memory.ManageProjectTool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.ZoneId;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/** 单聊工具路由：先校验参数，再交给相应能力；授权仍由能力域负责。 */
@Service
public class ChatToolDispatcher {
    private final ObjectMapper om;
    private ConversationToolExecutor conversations;

    @Autowired
    public void setConversations(ConversationToolExecutor conversations) { this.conversations = conversations; }
    private final ToolValidator validator;
    private final SessionTodoService todo;
    private final HeartbeatToolPort heartbeat;
    private final SubagentToolPort subagent;
    private final TerminalService terminal;
    private final AgentToolRouter toolbox;
    private final ProjectWorkflowService projectWorkflows;
    private cc.ginpika.rukksh.coding.CodingService coding;
    private cc.ginpika.rukksh.ai.computer.integration.ComputerTools computer;
    private AgentMessageService agentMessages;
    private ProjectTools workProjects;
    private PersonalTodoTools personalTodos;
    private ToolRegistry workToolDefinitions;

    @Autowired
    public void setAgentMessages(AgentMessageService agentMessages) {
        this.agentMessages = agentMessages;
    }

    @Autowired
    public void setWorkTools(@Lazy ProjectTools workProjects, PersonalTodoTools personalTodos, ToolRegistry definitions) {
        this.workProjects = workProjects;
        this.personalTodos = personalTodos;
        this.workToolDefinitions = definitions;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setComputer(cc.ginpika.rukksh.ai.computer.integration.ComputerTools computer) { this.computer = computer; }

    @org.springframework.beans.factory.annotation.Autowired
    public void setCoding(@org.springframework.context.annotation.Lazy cc.ginpika.rukksh.coding.CodingService coding) { this.coding=coding; }


    public ChatToolDispatcher(ObjectMapper om,
            ToolValidator validator,
            SessionTodoService todo,
            HeartbeatToolPort heartbeat,
            SubagentToolPort subagent,
            TerminalService terminal,
            AgentToolRouter toolbox,
            ProjectWorkflowService projectWorkflows) {
        this.om = om;
        this.validator = validator;
        this.todo = todo;
        this.heartbeat = heartbeat;
        this.subagent = subagent;
        this.terminal = terminal;
        this.toolbox = toolbox;
        this.projectWorkflows = projectWorkflows;
    }

    public ToolResult dispatch(JsonNode call, String batchRunId, String hubId) {
        String name = call.path("function").path("name").asText("");
        String args = call.path("function").path("arguments").asText("");
        if (cc.ginpika.rukksh.coding.integration.CodingTaskTool.NAME.equals(name)) {
            String invalid = validator.validate(name,args);
            if (invalid != null) return new ToolResult(name,args,invalid,false,ToolResult.Status.DENIED);
            String owner = UserScope.get();
            if (owner == null || owner.isBlank() || coding == null) {
                return new ToolResult(name,args,"缺少已认证用户身份或编程服务未就绪。",false,ToolResult.Status.DENIED);
            }
            try {
                var scope = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.get();
                String turn = scope == null ? "" : scope.turnId();
                return coding.assistantResult(owner, om.readTree(args),
                        "chat:" + hubId + ":" + turn + ":" + call.path("id").asText(),hubId);
            } catch (JsonProcessingException error) {
                return new ToolResult(name,args,"编程任务参数无效",false,ToolResult.Status.DENIED);
            }
        }
        if (TerminalService.handles(name)) {
            String invalid = validator.validate(name, args);
            if (invalid != null) return new ToolResult(name,args,invalid,false,ToolResult.Status.DENIED);
            return terminal.run(call, TerminalService.SOURCE_CHAT);
        }
        return new ToolResult(name,args,runTool(call,batchRunId,hubId),false);
    }

    public String runTool(JsonNode call, String batchRunId, String hubId) {
        return runTool(call, batchRunId, hubId, false, null);
    }

    String runTool(JsonNode call, String batchRunId, String hubId, boolean scoped, String actorId) {
        String name = call.path("function").path("name").asText("");
        if (handlesWorkTool(name)) {
            return "项目与个人待办工具仅在已认证的用户直接对话中可用。";
        }
        /* 校验节点（STEP 4）：写入 / 执行类工具落地前过一道参数自检（只读放行），拒了不落执行 */
        String invalid = validator.validate(name,
                call.path("function").path("arguments").asText(""));
        if (invalid != null) {
            return ToolResult.denied(invalid);
        }
        if (RequestUserInputTool.NAME.equals(name)) {
            try {
                var question = RequestUserInputTool.read(om,
                        call.path("function").path("arguments").asText("{}"));
                question.put("status", "waiting_for_user");
                return question.toString();
            } catch (IllegalArgumentException error) {
                return ToolResult.denied("询问参数无效：" + error.getMessage());
            }
        }
        if (cc.ginpika.rukksh.ai.computer.integration.ComputerTools.handles(name)) {
            if (computer == null) return ToolResult.failed("computer 能力未就绪");
            try {
                JsonNode args = om.readTree(call.path("function").path("arguments").asText("{}"));
                if (args == null || !args.isObject()) return ToolResult.denied("computer 工具参数必须是 JSON 对象");
                return computer.run(name, args, hubId);
            } catch (java.io.IOException error) { return ToolResult.denied("computer 工具参数不是有效 JSON"); }
        }
        if (cc.ginpika.rukksh.coding.integration.CodingTaskTool.NAME.equals(name)) {
            return dispatch(call,batchRunId,hubId).content();
        }
        if (ConversationTools.handles(name)) {
            try {
                return conversations.run(hubId, name, om.readTree(call.path("function").path("arguments").asText("{}")));
            } catch (cc.ginpika.rukksh.shared.error.DomainException e) {
                return ToolResult.denied(e.getMessage());
            } catch (JsonProcessingException e) {
                return ToolResult.denied("跨会话查阅参数无效");
            }
        }
        if (ManageProjectTool.NAME.equals(name)) {
            try {
                JsonNode args = om.readTree(call.path("function").path("arguments").asText("{}"));
                return projectWorkflows.runTool(hubId, args);
            } catch (Exception e) {
                return ToolResult.denied("项目工具参数无效：" + e.getMessage());
            }
        }
        if (SessionTodoService.TOOLS.contains(name)) {
            /* 个人清单归属当前 Agent：首页 = 内置 Agent，圆桌执行态 = 当前发言成员（见 AgentScope）。
               刻意与下方 agentId（含内置兜底）分开——TodoProvider 回灌时用同一口径 AgentScope#get()，
               两边必须逐字一致，否则写进去的清单读不回来 */
            return todo.runTool(call, hubId, AgentScope.get());
        }
        /* 归属 Agent：首页对话 = 内置 Agent；圆桌那条流由 RoundtableChatService 在 AgentScope 里设好成员身份 */
        String agentId = AgentScope.get() == null ? AgentDirectory.BUILTIN_ID : AgentScope.get();
        if (AgentMessageService.handles(name)) {
            return agentMessages == null ? "Agent 消息服务未就绪" : agentMessages.runTool(agentId, call, hubId);
        }
        if (ChatToolPolicy.PLAN_TOOLS.contains(name)) {
            return heartbeat.runTool(agentId, call);
        }
        if (ChatToolPolicy.SUBAGENT_TOOLS.contains(name)) {
            return scoped ? subagent.runScopedChatTool(agentId, call, batchRunId, hubId, actorId)
                    : subagent.runChatTool(agentId, call, batchRunId, hubId);
        }
        if (TerminalService.handles(name)) {
            return terminal.run(call, TerminalService.SOURCE_CHAT).content();
        }
        return toolbox.run(call, "chat").content();
    }

    public static boolean handlesWorkTool(String name) {
        return ProjectTools.handles(name) || PersonalTodoTools.handles(name);
    }

    /** The project and todo adapters return structured JSON including an HTTP status on refusal. */
    public ToolResult workResult(JsonNode call, String actorId, ZoneId clientZone, Predicate<String> userRequested) {
        String name = call.path("function").path("name").asText("");
        String args = call.path("function").path("arguments").asText("");
        if (actorId == null || !actorId.equals(UserScope.get())) {
            return new ToolResult(name,args,"项目与个人待办工具需要本轮发起人的认证身份。",false,ToolResult.Status.DENIED);
        }
        String content = runWorkTool(call,userRequested,clientZone);
        boolean write = workToolDefinitions != null && workToolDefinitions.isWriteTool(name);
        try {
            var payload = om.readTree(content);
            if (payload != null && payload.isContainerNode()) {
                int code = payload.path("status").asInt(200);
                ToolResult.Status state = code >= 500 ? ToolResult.Status.FAILED
                        : code >= 400 ? ToolResult.Status.DENIED : ToolResult.Status.DONE;
                return new ToolResult(name,args,content,write,state);
            }
        } catch (JsonProcessingException invalid) {
            // The dispatcher only returns plain text for pre-execution validation failures.
        }
        return new ToolResult(name,args,content,false,ToolResult.Status.DENIED);
    }

    public String runWorkTool(JsonNode call) {
        return runWorkTool(call, null);
    }

    public String runWorkTool(JsonNode call, Predicate<String> userRequested) {
        return runWorkTool(call, userRequested, null);
    }

    private String runWorkTool(JsonNode call, Predicate<String> userRequested, ZoneId clientZone) {
        String user = UserScope.get();
        if (user == null || user.isBlank()) return "当前执行缺少已认证用户身份。";
        JsonNode function = call.path("function");
        String name = function.path("name").asText("");
        var definition = workToolDefinitions == null ? null : workToolDefinitions.find(name)
                .filter(tool -> tool.domain() == ToolDomain.WORK && tool.available()).orElse(null);
        if (definition == null || !definition.surfaces().contains(ToolSurface.CHAT)
                || !handlesWorkTool(name)) return "当前工具不可用。";
        String raw = function.path("arguments").asText("");
        JsonNode args;
        try {
            args = om.readTree(raw);
        } catch (JsonProcessingException error) {
            return "工具参数必须是有效的 JSON 对象。";
        }
        if (args == null || !args.isObject()) return "工具参数必须是有效的 JSON 对象。";
        if (definition.risk() != ToolRisk.READ) {
            String invalid = validator.validate(name, raw);
            if (invalid != null) return invalid;
        }
        if (ProjectTools.handles(name)) {
            return workProjects == null ? "项目工具未就绪。" : workProjects.run(name, args);
        }
        return personalTodos == null ? "个人待办工具未就绪。" : personalTodos.execute(name, args, clientZone);
    }
}
