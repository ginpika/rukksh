package cc.ginpika.rukksh.ai.core.tool.chat;

import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import java.util.function.BiPredicate;
import org.springframework.stereotype.Component;

/** A public, ordered message to the current conversation. The caller owns its destination. */
@Component
public final class SpeakTool implements AiTool {
    public static final String NAME = "speak";
    public static final String KIND = "progress";
    public static final String GUIDANCE = """
            【任务中的交流】
            你可以自主调用 speak，用 text 公开有依据的进展、发现或困难，之后继续工作。简单问题直接回答，
            避免重复播报、空泛安抚、泄露内部推理或敏感信息。最终结果用正常回复交付。
            依你的性格和语境自主选择 express 无声表情或 speak 附带 expression。自然适度，不必每轮使用，
            不替代必要的回答或确认，不在正文中输出表情指令。
            """;

    @Override public String name() { return NAME; }
    @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    @Override public boolean agentsMayCall() { return false; }
    @Override public String description() {
        return "按顺序向当前对话发送阶段进展，可附表情。不结束任务或移交发言。";
    }

    @Override public ObjectNode parameters(ObjectMapper om) {
        var args = om.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = args.putObject("properties");
        ExpressTool.addExpression(properties);
        properties.putObject("text").put("type", "string")
                .put("description", "直接说给用户听的一句话或一小段话");
        args.putArray("required").add("text");
        return args;
    }

    public static boolean handles(String name) {
        return NAME.equals(name) || ExpressTool.NAME.equals(name);
    }

    /** One ordered delivery for either tool. Only express omits text, only speak may omit the face. */
    public static ToolResult send(ObjectMapper om, JsonNode call, BiPredicate<String, String> deliver) {
        String name = call.path("function").path("name").asText();
        boolean speaking = NAME.equals(name);
        String raw = call.path("function").path("arguments").asText("");
        JsonNode args;
        try {
            args = om.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(raw);
        } catch (java.io.IOException invalid) {
            args = null;
        }
        String text = args == null ? null : args.path("text").textValue();
        String face = args == null ? null : args.path("expression").textValue();
        if (!handles(name) || args == null || !args.isObject()
                || (speaking && (text == null || text.isBlank()))
                || ((!speaking || args.has("expression")) && (face == null || !ExpressTool.EXPRESSIONS.contains(face)))
                || args.size() != (speaking ? 1 : 0) + (face == null ? 0 : 1)) {
            return new ToolResult(name, raw, ToolResult.failed(speaking
                    ? "需要非空 text，可选预设 expression" : "仅接受预设 expression"), false, ToolResult.Status.FAILED);
        }
        if (!deliver.test(speaking ? text.strip() : null, face)) {
            return new ToolResult(name, raw, ToolResult.denied("当前发言已停止、被打断或没有实时接收方"),
                    false, ToolResult.Status.DENIED);
        }
        return new ToolResult(name, raw, speaking ? "已发送。请继续处理任务。" : "表情已展示。", false, ToolResult.Status.DONE);
    }
}
