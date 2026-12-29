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
            简单问题直接答。多步任务在阶段开始或目标改变时自主调用 speak，用 text 说明进展，purpose 概括下一组动作，如「核对草稿保留」。不逐步播报，不泄露推理或敏感信息。最终用正常回复交付。
            可自然使用 express 或附带 expression，不替代回答或确认，不在正文写表情指令。
            """;

    @Override public String name() { return NAME; }
    @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    @Override public boolean agentsMayCall() { return false; }
    @Override public String description() {
        return "发布阶段进展，可附表情，继续工作。";
    }

    @Override public ObjectNode parameters(ObjectMapper om) {
        var args = om.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = args.putObject("properties");
        ExpressTool.addExpression(properties);
        properties.putObject("text").put("type", "string")
                .put("description", "对用户说的话");
        properties.putObject("purpose").put("type", "string").put("maxLength", 48)
                .put("description", "公开目的，简短动宾短语");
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
        boolean hasPurpose = args != null && args.has("purpose");
        String purpose = hasPurpose ? args.path("purpose").textValue() : null;
        if (!handles(name) || args == null || !args.isObject()
                || (speaking && (text == null || text.isBlank()))
                || ((!speaking || args.has("expression")) && (face == null || !ExpressTool.EXPRESSIONS.contains(face)))
                || (hasPurpose && (!speaking || purpose == null || purpose.isBlank()
                    || purpose.codePointCount(0, purpose.length()) > 48 || purpose.chars().anyMatch(Character::isISOControl)))
                || args.size() != (speaking ? 1 : 0) + (face == null ? 0 : 1) + (hasPurpose ? 1 : 0)) {
            return new ToolResult(name, raw, ToolResult.failed(speaking
                    ? "需要非空 text，可选预设 expression 和 48 字内的单行 purpose" : "仅接受预设 expression"), false, ToolResult.Status.FAILED);
        }
        if (!deliver.test(speaking ? text.strip() : null, face)) {
            return new ToolResult(name, raw, ToolResult.denied("当前发言已停止、被打断或没有实时接收方"),
                    false, ToolResult.Status.DENIED);
        }
        return new ToolResult(name, raw, speaking ? "已发送。请继续处理任务。" : "表情已展示。", false, ToolResult.Status.DONE);
    }
}
