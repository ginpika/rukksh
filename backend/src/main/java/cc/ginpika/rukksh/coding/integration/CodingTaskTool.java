package cc.ginpika.rukksh.coding.integration;

import cc.ginpika.rukksh.ai.core.tool.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Shared agent gateway; project execution remains in the coding runtime. */
@Component
public class CodingTaskTool implements AiTool {
    public static final String NAME="coding_task";
    public String name(){return NAME;}
    public String description(){return """
            以你当前身份执行项目编程任务。用户要求调查仓库、修复或实现功能时优先使用此工具。
            list 查可用目录与本对话的任务。目录不明确时请用户选择。start 以 repositoryId 和完整 prompt
            在独立副本开始 PLAN 只读或 EDIT 修改，已应用后可传编程 sessionId 接续下一轮。
            受理后用 read 等待同一 runId（每次最多 30 秒），核对状态、diff 和 operations 后汇报。
            message 补充运行中要求，resume 接续原副本，cancel 停止。不要重复开工。
            需要运行命令或应用变更时请用户在首页编程会话或 IDE 中确认。禁止自行提交、推送或部署。
            """;}

    public Set<ToolSurface> surfaces(){return Set.of(ToolSurface.CHAT);}
    public ToolRisk risk(){return ToolRisk.WRITE;}
    public ToolDomain domain(){return ToolDomain.CODING;}
    public boolean agentsMayCall(){return true;}
    public String validate(JsonNode args){
        try { CodingTaskCommand.parse(args); return null; }
        catch (IllegalArgumentException error) { return error.getMessage(); }
    }
    public ObjectNode parameters(ObjectMapper om){
        ObjectNode p=om.createObjectNode().put("type","object"), fields=p.putObject("properties");
        fields.putObject("action").put("type","string").putArray("enum").add("list").add("start").add("read").add("diff").add("operations").add("message").add("resume").add("cancel");
        for(String key:Set.of("repositoryId","runId","prompt","input","sessionId")){fields.putObject(key).put("type","string");}
        fields.withObject("/sessionId").put("description","仅 start 接续已完成编程会话时填写，用 list 返回的 sessionId，不是聊天 ID");
        fields.withObject("/prompt").put("description","仅 start 的初始目标；message/resume 补充要求使用 input");
        fields.withObject("/input").put("description","message/resume 的实际补充要求；回执可核对实际接收内容");
        fields.putObject("mode").put("type","string").putArray("enum").add("PLAN").add("EDIT");
        p.put("additionalProperties",false);p.putArray("required").add("action");return p;
    }
}
