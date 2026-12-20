package cc.ginpika.rukksh.ai.core.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * load_tools：按需加载延迟工具的完整参数定义（Deferred Tool Loading）。
 *
 * <p>单聊默认只注入高频核心工具（~15 个），其余专用工具以极简目录列在静态前缀中。
 * 模型需要调用目录里的某个专用工具时，先调本工具按名称或任务描述加载，下一轮即拥有完整 function schema。
 */
@Component
public class LoadToolsTool implements AiTool {

    public static final String NAME = "load_tools";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "按需加载「按需扩展工具目录」中的专用工具参数定义。需要调用未展开的工具（如浏览器、图谱、"
                + "心跳计划、生图、项目管理、Agent 间通信等）时，传 names 精确加载，或传 query 按任务语义搜索并加载。"
                + "加载成功后下一轮即可直接调用这些工具。";
    }

    @Override
    public Set<ToolSurface> surfaces() {
        return Set.of(ToolSurface.CHAT);
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.READ;
    }

    @Override
    public boolean agentsMayCall() {
        return false;
    }

    @Override
    public ObjectNode parameters(ObjectMapper om) {
        ObjectNode params = om.createObjectNode();
        params.put("type", "object");
        ObjectNode props = params.putObject("properties");
        AiTool.putStringArraySchema(props, "names",
                "要加载的精确工具名列表（来自按需扩展工具目录，如 [\"web_browser\", \"create_document\"]）");
        props.putObject("query").put("type", "string")
                .put("description", "可选任务描述或关键词（如 \"图谱\"、\"心跳\"、\"浏览器\"）；会自动加载最匹配的最多 6 个工具");
        return params;
    }
}
