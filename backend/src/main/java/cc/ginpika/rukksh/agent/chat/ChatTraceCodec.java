package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 执行留痕的编解码：思考分段（trace）与工具轮原生消息（tool_rounds）的 JSON 序列化 / 反序列化。
 *
 * <p>这套格式原本有两份实现——{@code 旧会话执行器} 的 writeTrace / readTrace / writeRounds 与
 * {@code AgentRunner} 的 writeStr——同一个 JSON 形状各写一遍。收在这里，两条流共用一份。
 *
 * <p>纯函数：不持有状态，也不需要成为 bean（故为静态工具，调用方把 {@link ObjectMapper} 传进来）。
 *
 * <p>序列化失败一律降级为 null（不抛）：留痕是旁路，不该拖垮一次生成；反序列化失败由读方退回纯文本。
 */
public final class ChatTraceCodec {

    private static final Logger log = LoggerFactory.getLogger(ChatTraceCodec.class);

    private ChatTraceCodec() {
    }

    /** 思考分段序列化为 JSON；无分段返回 null */
    public static String writeTrace(ObjectMapper om, List<ChatDtos.TraceSegment> trace) {
        return write(om, trace, "思考分段");
    }

    /** 工具轮原生消息序列化为 JSON；无工具轮返回 null */
    public static String writeRounds(ObjectMapper om, List<JsonNode> rounds) {
        if (rounds == null || rounds.isEmpty()) return null;
        // Keep the actual exchange intact for the running model. Remove ephemeral calls and their
        // matching results from later turns together, preserving the ordinal of every visible tool.
        var replay = new ArrayList<JsonNode>(rounds.size());
        JsonNode calls = null;
        int result = 0;
        for (JsonNode message : rounds) {
            if ("assistant".equals(message.path("role").asText())) {
                calls = message.path("tool_calls");
                result = 0;
                message = withoutExpressions(om, message, calls);
                if (message == null) continue;
            } else if ("tool".equals(message.path("role").asText()) && calls != null
                    && ExpressTool.NAME.equals(calls.path(result++).path("function").path("name").asText())) {
                continue;
            }
            replay.add(message);
        }
        return write(om, replay, "工具轮消息");
    }

    private static JsonNode withoutExpressions(ObjectMapper om, JsonNode message, JsonNode calls) {
        if (!(calls instanceof ArrayNode)) return message;
        ObjectNode copy = null;
        for (int i = calls.size() - 1; i >= 0; i--) {
            JsonNode function = calls.get(i).path("function");
            String name = function.path("name").asText();
            if (!SpeakTool.handles(name)) continue;
            String arguments = null;
            if (SpeakTool.NAME.equals(name)) {
                try {
                    if (!(om.readTree(function.path("arguments").asText()) instanceof ObjectNode args)
                            || args.remove("expression") == null) continue;
                    arguments = args.toString();
                } catch (JsonProcessingException ignored) {
                    continue; // Keep malformed calls paired with the model's validation error.
                }
            }
            if (copy == null) {
                copy = ((ObjectNode) message).deepCopy();
                copy.remove(List.of("_anthropic_content", "_google_content"));
            }
            ArrayNode kept = (ArrayNode) copy.get("tool_calls");
            if (arguments == null) kept.remove(i);
            else ((ObjectNode) kept.get(i).get("function")).put("arguments", arguments);
        }
        if (copy == null) return message;
        if (copy.path("tool_calls").isEmpty()) {
            if (copy.path("content").asText("").isBlank()) return null;
            copy.remove("tool_calls");
        }
        return copy;
    }

    /** 反序列化落库的思考分段；无 / 解析失败回退 null（前端退回纯文本思维链展示） */
    public static List<ChatDtos.TraceSegment> readTrace(ObjectMapper om, String trace) {
        if (trace == null || trace.isBlank()) {
            return null;
        }
        try {
            return om.readValue(trace, new TypeReference<List<ChatDtos.TraceSegment>>() {
            });
        } catch (Exception e) {
            log.warn("思考分段反序列化失败（回退纯文本思维链）: {}", e.getMessage());
            return null;
        }
    }

    static String visibleResult(JsonNode call, String text) {
        String name = call.path("function").path("name").asText();
        return !name.isBlank() && ChatContextSources.preservesToolResult(name)
                ? text : "为保护隐私，此工具的结果已隐藏。";
    }

    // ModelLoop writes each batch in request order, even when tools finish out of order.
    // IDs can repeat in later batches. Never search across the next assistant message.
    static String readToolResult(ObjectMapper om, String rounds, int index) {
        if (rounds == null || index < 0) return null;
        try {
            JsonNode rows = om.readTree(rounds);
            for (int i = 0; i < rows.size(); i++) {
                JsonNode row = rows.path(i);
                if (!"assistant".equals(row.path("role").asText())) continue;
                JsonNode calls = row.path("tool_calls");
                if (!calls.isArray()) continue;
                if (index >= calls.size()) {
                    index -= calls.size();
                    continue;
                }
                JsonNode call = calls.path(index);
                JsonNode result = rows.path(i + 1 + index);
                if (!"tool".equals(result.path("role").asText())
                        || !call.path("id").asText("").equals(result.path("tool_call_id").asText(""))) return null;
                return visibleResult(call, result.path("content").textValue());
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // Older or incomplete turns may have no replayable output.
        }
        return null;
    }

    /** 一个 Turn 的全部 LLM 调用留痕（请求体 + 响应体）序列化为 JSON；无则返回 null */
    public static String writeCalls(ObjectMapper om, List<ChatDtos.LlmCall> calls) {
        return write(om, calls, "LLM 调用留痕");
    }

    /** 反序列化落库的 LLM 调用留痕；无 / 解析失败回退 null */
    public static List<ChatDtos.LlmCall> readCalls(ObjectMapper om, String calls) {
        if (calls == null || calls.isBlank()) {
            return null;
        }
        try {
            return om.readValue(calls, new TypeReference<List<ChatDtos.LlmCall>>() {
            });
        } catch (Exception e) {
            log.warn("LLM 调用留痕反序列化失败: {}", e.getMessage());
            return null;
        }
    }

    private static String write(ObjectMapper om, List<?> rows, String what) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        try {
            return om.writeValueAsString(rows);
        } catch (Exception e) {
            log.warn("{}序列化失败（不落库，仅本次请求内生效）: {}", what, e.getMessage());
            return null;
        }
    }
}
