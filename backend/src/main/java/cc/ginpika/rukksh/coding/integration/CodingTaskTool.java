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
            list 查目录和当前成员在本对话的编程会话。projects 是 IDE 目录，repositoryId 对应 repositories.id。
            repositories.workProjectIds 是已绑定的看板项目，projectId 为空也可有 IDE 目录。目录不明确时请用户选择。
            start 用 repositoryId 和完整 prompt 在独立副本开始 PLAN 只读或 EDIT 修改。首次省略 sessionId。
            仅 sessions 中 canContinue=true 可用原 repositoryId 和 sessionId 开始下一轮。会话标题仅作识别。
            受理后用 read 等待同一 runId（每次最多 30 秒），核对状态、diff 和 operations 后汇报。
            message 补充运行中要求，resume 接续原副本，cancel 停止。不要重复开工。
            直接在当前对话说明改了什么和验证结果。修改完成后系统会在回复下展示实际变更文件，待应用的副本须说明尚未写入项目。
            用户可在回复下查看并确认应用。执行命令需另行授权。禁止自行提交、推送或部署。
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
        fields.putObject("sessionOffset").put("type","integer").put("minimum",0)
                .put("description","仅 list 翻页用，传上页的 nextSessionOffset");
        fields.withObject("/sessionId").put("description","仅 start 接续时填写 list.sessions 中可接续的 sessionId，勿传聊天 ID");
        fields.withObject("/prompt").put("description","仅 start 的初始目标；message/resume 补充要求使用 input");
        fields.withObject("/input").put("description","message/resume 的实际补充要求；回执可核对实际接收内容");
        fields.putObject("mode").put("type","string").putArray("enum").add("PLAN").add("EDIT");
        p.put("additionalProperties",false);p.putArray("required").add("action");return p;
    }
}
