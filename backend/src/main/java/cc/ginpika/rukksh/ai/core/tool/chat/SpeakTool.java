package cc.ginpika.rukksh.ai.core.tool.chat;

import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/** A public, ordered message to the current conversation. The caller owns its destination. */
@Component
public final class SpeakTool implements AiTool {
    public static final String NAME = "speak";
    public static final String KIND = "progress";
    public static final String GUIDANCE = """
            【任务中的交流】
            你可以自主调用 speak，向当前对话发送一小段话后继续工作。考虑用户是否需要了解你的计划、
            新发现、判断变化、困难或等待原因。只说有用且有依据的信息，区分计划和已完成的事。
            简单问题直接回答，尊重用户的沟通偏好。避免逐步播报、重复、空泛安抚和透露内部推理或敏感信息。
            阶段消息只放在 speak 的 text 里，按执行顺序发送。最终结果用正常回复交付，无需复述过程。
            """;

    @Override public String name() { return NAME; }
    @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    @Override public boolean agentsMayCall() { return false; }
    @Override public String description() {
        return "立即向当前对话所有参与者公开一条简短进展，然后继续执行。可与普通工具按顺序调用。"
                + "不会结束本轮、等待用户答复或调度其他成员。不要代替最终回答。";
    }

    @Override public ObjectNode parameters(ObjectMapper om) {
        var args = om.createObjectNode().put("type", "object").put("additionalProperties", false);
        args.putObject("properties").putObject("text").put("type", "string")
                .put("description", "直接说给用户听的一句话或一小段话");
        args.putArray("required").add("text");
        return args;
    }

    public static ToolResult send(ObjectMapper om, JsonNode call, Predicate<String> deliver) {
        String raw = call.path("function").path("arguments").asText("");
        JsonNode args;
        try {
            args = om.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(raw);
        } catch (java.io.IOException invalid) {
            args = null;
        }
        if (args == null || !args.isObject() || args.size() != 1 || !args.path("text").isTextual()
                || args.path("text").asText().isBlank()) {
            return new ToolResult(NAME, raw, ToolResult.failed("仅接受非空字符串 text"), false, ToolResult.Status.FAILED);
        }
        if (!deliver.test(args.path("text").asText().strip())) {
            return new ToolResult(NAME, raw, ToolResult.denied("当前任务已停止或用户已补充消息，本次未发送"),
                    false, ToolResult.Status.DENIED);
        }
        return new ToolResult(NAME, raw, "已发送。请继续处理任务。", false, ToolResult.Status.DONE);
    }
}
