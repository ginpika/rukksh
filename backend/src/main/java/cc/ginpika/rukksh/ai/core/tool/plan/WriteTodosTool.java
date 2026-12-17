package cc.ginpika.rukksh.ai.core.tool.plan;

import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.ToolRisk;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import cc.ginpika.rukksh.ai.core.tool.subagent.DelegateSubagentTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 兼容原工具名，仅维护本轮临时执行步骤。 */
@Component
public class WriteTodosTool implements AiTool {

    public static final String NAME = "set_turn_steps";
    public static final String LEGACY_NAME = "write_todos";

    /** 清单条数上限：拆分是为了可跟踪，不是越多越好——超过这个数该合并同类项 */
    public static final int MAX_ITEMS = 20;

    /** 单条内容长度上限：一句「可判断做没做完」的祈使句用不了这么长，超了就是在写小作文 */
    public static final int MAX_CONTENT_LEN = 200;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "仅维护本轮临时执行步骤，例如检索、读文件、运行测试。每次提供完整步骤覆盖旧步骤。"
                + "用户要求记录、安排或更新待办时，使用 read_personal_todos 和 manage_personal_todos。"
                + "这里的步骤不会写入会话待办和项目看板。每条 content 最多 " + MAX_CONTENT_LEN + " 字。"
                + "委派工作使用 " + DelegateSubagentTool.NAME + "。";
    }

    @Override
    public Set<ToolSurface> surfaces() {
        return Set.of(ToolSurface.CHAT);
    }

    /** 控制类：只在主对话面上由大模型自己维护，子代理不写别人的清单 */
    @Override
    public boolean agentsMayCall() {
        return false;
    }

    /** 写会话内的清单状态：算写入（只读授权下应被挡），但不进知识库，故 {@link #writes()} 仍为 false */
    @Override
    public ToolRisk risk() {
        return ToolRisk.WRITE;
    }

    /** 历史工具调用仍可用原来的 todos 数组。新定义只暴露 steps。 */
    public static JsonNode steps(JsonNode args) {
        return args.has("steps") ? args.path("steps") : args.path("todos");
    }

    @Override
    public String validate(JsonNode args) {
        JsonNode items = args == null ? null : steps(args);
        if (items == null || !items.isArray() || items.isEmpty()) {
            return "steps 不能为空：请给出当前完整清单（至少一条）。若这轮已收尾，留一条"
                    + "标 done 的收尾项说明结论即可。";
        }
        if (items.size() > MAX_ITEMS) {
            return "steps 最多 " + MAX_ITEMS + " 条：请合并同类项，拆分是为了可跟踪而不是事无巨细。";
        }
        for (JsonNode n : items) {
            String content = n.path("content").asText("");
            if (content.length() > MAX_CONTENT_LEN) {
                return "单条内容最多 " + MAX_CONTENT_LEN + " 字（当前 " + content.length()
                        + " 字）：请压缩成一句可判断做没做完的祈使句（细节写进 note，或拆成另一步）。";
            }
        }
        return null;
    }

    @Override
    public ObjectNode parameters(ObjectMapper om) {
        ObjectNode params = om.createObjectNode();
        params.put("type", "object");
        ObjectNode props = params.putObject("properties");
        ObjectNode steps = props.putObject("steps");
        steps.put("type", "array");
        steps.put("description", "当前完整清单（覆盖式：本次调用后的清单就是它）");
        ObjectNode item = steps.putObject("items");
        item.put("type", "object");
        ObjectNode ip = item.putObject("properties");
        ip.putObject("content").put("type", "string")
                .put("description", "这一步要做什么（一句祈使句，具体到可判断做没做完）");
        ObjectNode status = ip.putObject("status");
        status.put("type", "string");
        status.put("description", "这一步的状态");
        ArrayNode states = status.putArray("enum");
        states.add("pending").add("in_progress").add("done").add("failed");
        ip.putObject("note").put("type", "string")
                .put("description", "结果 / 失败原因（可选；收尾时写上更可读）");
        item.putArray("required").add("content").add("status");
        params.putArray("required").add("steps");
        return params;
    }
}
