package cc.ginpika.rukksh.ai.core.tool.chat;

import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** A transient reaction. Only the foreground speaker can address their own avatar. */
@Component
public final class ExpressTool implements AiTool {
    public static final String NAME = "express";
    static final List<String> EXPRESSIONS = List.of(
            "neutral", "attentive", "surprised", "excited", "happy", "laughing", "angry", "sad",
            "scared", "wary", "confused", "curious", "proud", "shy", "unimpressed", "sleepy");

    @Override public String name() { return NAME; }
    @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    @Override public boolean agentsMayCall() { return false; }
    @Override public String description() {
        return "让自己的头像短暂做表情，不发消息或结束任务。";
    }

    static void addExpression(ObjectNode properties) {
        var values = properties.putObject("expression").put("type", "string")
                .putArray("enum");
        EXPRESSIONS.forEach(values::add);
    }

    @Override public ObjectNode parameters(ObjectMapper om) {
        var args = om.createObjectNode().put("type", "object").put("additionalProperties", false);
        addExpression(args.putObject("properties"));
        args.putArray("required").add("expression");
        return args;
    }
}
