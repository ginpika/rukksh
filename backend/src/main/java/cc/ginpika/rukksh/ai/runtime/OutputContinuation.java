package cc.ginpika.rukksh.ai.runtime;

import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.function.Consumer;

/**
 * 统一输出截断自动续接器（从 CodingOutput 反哺到主线共享运行时）。
 *
 * <p>当上游模型因为单次输出上限截断（{@code finish_reason = "length" | "max_tokens"}）时：
 * <ul>
 *   <li>绝不把半截、残缺的 {@code tool_calls} 放进工具分发层；</li>
 *   <li>若为纯文本分段输出，累积历史正文片段并在最终非截断回复时自动拼合；</li>
 *   <li>向工作消息序列追加安全的截断占位与续写提示，触发下一轮续接，最多连续 {@code maxContinuations} 次。</li>
 * </ul>
 */
public final class OutputContinuation {

    private static final String TRUNCATED_PLACEHOLDER = "[本轮输出被模型服务截断，未执行本轮未完整的工具调用。]";
    private static final String CONTINUE_PROMPT = """
            [运行时自动续接] 上轮达到单次模型输出限制（并非整个任务失败）。
            若上轮包含工具调用，这些不完整的工具调用均未执行，请勿假定操作已生效。
            请紧接上文未完成的部分继续输出；不要重复已完整输出的内容。
            如需要调用工具，请缩小单次参数规模或分批调用。""";

    private final int maxContinuations;
    private int consecutive;
    private final StringBuilder answerParts = new StringBuilder();

    public OutputContinuation(int maxContinuations) {
        this.maxContinuations = Math.max(0, maxContinuations);
    }

    public static boolean isTruncated(OpenAiChatClient.RawResult raw) {
        if (raw == null) {
            return false;
        }
        String reason = raw.finishReason();
        return "length".equals(reason) || "max_tokens".equals(reason);
    }

    /**
     * 处理本轮响应。
     *
     * @return {@code true} 表示已追加续接提示，调用方应立刻进入下一轮模型请求而不执行本轮截断工具或结束对话；
     *         {@code false} 表示未截断或已达续接上限，按正常路径处理。
     */
    public boolean handle(ObjectNode body, OpenAiChatClient.RawResult raw, Consumer<JsonNode> onMessage) {
        if (maxContinuations <= 0 || raw == null) {
            return false;
        }
        if (!isTruncated(raw)) {
            consecutive = 0;
            if (!raw.message().path("tool_calls").isEmpty()) {
                answerParts.setLength(0);
            }
            return false;
        }
        consecutive++;
        String partial = raw.message().path("content").asText("");
        if (raw.message().path("tool_calls").isEmpty() && !partial.isBlank()) {
            appendPart(partial);
        }
        if (consecutive > maxContinuations) {
            return false;
        }
        ArrayNode messages = (ArrayNode) body.get("messages");
        ObjectNode safe = ModelLoop.assistant(raw.message());
        safe.remove("tool_calls");
        safe.put("content", partial.isBlank() ? TRUNCATED_PLACEHOLDER : partial);
        messages.add(safe);
        if (onMessage != null) {
            onMessage.accept(safe);
        }
        ObjectNode cont = messages.addObject()
                .put("role", "user")
                .put("content", CONTINUE_PROMPT);
        if (onMessage != null) {
            onMessage.accept(cont);
        }
        return true;
    }

    /** 将累积的截断正文段与最终一段正文合并。 */
    public String mergeAnswer(String finalContent) {
        if (answerParts.isEmpty()) {
            return finalContent;
        }
        if (finalContent == null || finalContent.isBlank()) {
            return answerParts.toString();
        }
        String accumulated = answerParts.toString();
        if (accumulated.endsWith(finalContent)) {
            return accumulated;
        }
        return accumulated + "\n" + finalContent;
    }

    /** 清空跨轮累积片段（例如用户插话或进入新工具链）。 */
    public void reset() {
        consecutive = 0;
        answerParts.setLength(0);
    }

    public int consecutiveCount() {
        return consecutive;
    }

    private void appendPart(String partial) {
        if (!answerParts.isEmpty()) {
            answerParts.append('\n');
        }
        answerParts.append(partial);
    }
}
