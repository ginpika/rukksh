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
    public String description(){return "编码任务入口。list 列出已登记仓库与编程任务；start 发起新的独立副本编码任务（对话入口支持 PLAN/EDIT，EXECUTE 命令执行请在编程工作台发起）；read 等待同一 runId 进展（最多 30 秒）；diff/operations 读取实际差异与工具执行证据；message 向运行中任务发送补充指令；resume 继续已暂停/可审查的同一副本；cancel 停止任务。不能自行提交、推送或部署。";}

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
        for(String key:Set.of("repositoryId","runId","prompt","input")){fields.putObject(key).put("type","string");}
        fields.withObject("/prompt").put("description","仅 start 的初始目标；message/resume 补充要求使用 input");
        fields.withObject("/input").put("description","message/resume 的实际补充要求；回执可核对实际接收内容");
        fields.putObject("mode").put("type","string").putArray("enum").add("PLAN").add("EDIT").add("EXECUTE");
        p.put("additionalProperties",false);p.putArray("required").add("action");return p;
    }
}
