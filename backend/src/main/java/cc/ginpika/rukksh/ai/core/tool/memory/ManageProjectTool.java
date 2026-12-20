package cc.ginpika.rukksh.ai.core.tool.memory;

import cc.ginpika.rukksh.ai.core.tool.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class ManageProjectTool implements AiTool {
    public static final String NAME="manage_project";
    public String name() { return NAME; }
    public String description() {
        return "根据对话自主判断是否需要项目整理或会话续接。list 只列可见项目和已授权来源，progress 读进度，"
                +"read 按 page 或 message_id 和 offset 读取已授权来源。suggest 向用户建议在对话管理中操作。"
                +"创建并绑定、绑定、选择来源或撤销须用户在界面操作，任何文字答复均不能授权。";
    }
    public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    public ToolDomain domain() { return ToolDomain.MEMORY; }
    public boolean writes() { return false; }
    public boolean agentsMayCall() { return false; }
    public String validate(JsonNode args) {
        if (args==null || !Set.of("list","suggest","progress","read")
                .contains(args.path("action").asText(""))) { return "请提供有效的 action"; }
        return null;
    }
    public ObjectNode parameters(ObjectMapper om) {
        ObjectNode root=om.createObjectNode(); root.put("type","object");
        ObjectNode props=root.putObject("properties");
        props.putObject("action").put("type","string").putArray("enum")
                .add("list").add("suggest").add("progress").add("read");
        props.putObject("source_session_id").put("type","string");
        props.putObject("page").put("type","integer").put("minimum",1);
        props.putObject("message_id").put("type","integer").put("description","read 时读取指定来源消息");
        props.putObject("offset").put("type","integer").put("minimum",0).put("description","指定消息的字符偏移，默认 0");
        root.putArray("required").add("action"); return root;
    }
}
