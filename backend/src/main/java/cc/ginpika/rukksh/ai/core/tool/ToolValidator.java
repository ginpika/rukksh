package cc.ginpika.rukksh.ai.core.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 调用写入和执行类工具的参数自检，返回可读的拒绝理由。
 *
 * <p>只读工具和未登记的工具名跳过参数自检。
 */
@Component
public class ToolValidator {

    private final ToolRegistry tools;
    private final ObjectMapper om;

    public ToolValidator(ToolRegistry tools, ObjectMapper om) {
        this.tools = tools;
        this.om = om;
    }

    /**
     * 复核一次工具调用是否可落地。
     *
     * @param toolName 模型请求调用的工具名
     * @param argsJson 调用参数原文（JSON 字符串；空 / 坏数据按空对象处理）
     * @return 拒绝理由（可读，直接作为 tool 结果回给模型）；放行返回 null
     */
    public String validate(String toolName, String argsJson) {
        Optional<AiTool> found = tools.find(toolName == null ? "" : toolName);
        if (found.isEmpty()) {
            return null;
        }
        AiTool tool = found.get();
        /* 只读工具无副作用，不出自检；写入 / 执行才校验参数 */
        if (tool.risk() == ToolRisk.READ) {
            return null;
        }
        return tool.validate(read(argsJson));
    }

    /** 参数原文 → JsonNode；空 / 解析失败退化为空对象（工具的自检须自行容错缺失字段） */
    private JsonNode read(String argsJson) {
        if (argsJson == null || argsJson.isBlank()) {
            return om.createObjectNode();
        }
        try {
            return om.readTree(argsJson);
        } catch (Exception e) {
            return om.createObjectNode();
        }
    }
}
