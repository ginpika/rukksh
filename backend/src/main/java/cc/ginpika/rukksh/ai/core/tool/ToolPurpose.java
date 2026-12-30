package cc.ginpika.rukksh.ai.core.tool;

import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.RequestUserInputTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.plan.WriteTodosTool;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;

/**
 * 为面向用户的对话执行类工具统一注入并剥离 {@code purpose} 字段。
 *
 * <p>模型在每组工作阶段的首个工具调用填写公开、简短的动宾短语；同一阶段的后续调用
 * （含跨轮或并行）填写「继续」或重复原目的。分发前提取记录并与业务参数彻底隔离。
 */
public final class ToolPurpose {

    public static final String FIELD = "purpose";
    public static final int MAX_CODE_POINTS = 48;

    public static final String SCHEMA_DESCRIPTION = "本组目的或「继续」";

    public static final String GUIDANCE =
            "【工具目的】阶段首步填公开简短动宾短语，同阶段续步填「继续」或重复原目的，目标改变再换。";

    private static final Set<String> EXCLUDED = Set.of(
            SpeakTool.NAME,
            ExpressTool.NAME,
            "finish_turn",
            RequestUserInputTool.NAME,
            WriteTodosTool.NAME,
            WriteTodosTool.LEGACY_NAME
    );

    private static final ObjectMapper JSON = new ObjectMapper();

    private ToolPurpose() {
    }

    /** 该工具是否应在用户可见的对话工具面上注入必填 {@code purpose}。 */
    public static boolean supports(String name) {
        return name != null && !name.isBlank() && !EXCLUDED.contains(name);
    }

    /** 幂等地为工具数组中的执行类工具注入必填 {@code purpose}（保持原有属性与工具顺序，稳定前缀缓存）。 */
    public static ArrayNode attach(ArrayNode schemas) {
        if (schemas == null) {
            return null;
        }
        for (JsonNode entry : schemas) {
            attach(entry);
        }
        return schemas;
    }

    /** 为单个工具定义节点注入必填 {@code purpose}。 */
    public static void attach(JsonNode schema) {
        if (!(schema instanceof ObjectNode root)) {
            return;
        }
        JsonNode fn = root.path("function");
        if (!supports(fn.path("name").asText(""))) {
            return;
        }
        ObjectNode params = fn.path("parameters") instanceof ObjectNode existing
                ? existing
                : ((ObjectNode) fn).putObject("parameters");
        if (!params.has("type")) {
            params.put("type", "object");
        }
        ObjectNode props = params.path("properties") instanceof ObjectNode existingProps
                ? existingProps
                : params.putObject("properties");
        if (!props.has(FIELD)) {
            props.putObject(FIELD)
                    .put("type", "string")
                    .put("maxLength", MAX_CODE_POINTS)
                    .put("description", SCHEMA_DESCRIPTION);
        }
        ArrayNode required = params.path("required") instanceof ArrayNode existingReq
                ? existingReq
                : params.putArray("required");
        boolean found = false;
        for (JsonNode item : required) {
            if (FIELD.equals(item.asText())) {
                found = true;
                break;
            }
        }
        if (!found) {
            required.add(FIELD);
        }
    }

    /** 提取并清洗 {@code purpose}；缺失、空白、超长或含控制字符时返回 null（不阻断工具执行）。 */
    public static String extract(JsonNode call) {
        if (call == null || !supports(call.path("function").path("name").asText(""))) {
            return null;
        }
        return extractFromArgs(call.path("function").path("arguments").asText(""));
    }

    public static String extractFromArgs(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return null;
        }
        try {
            JsonNode args = JSON.readTree(rawArgs);
            if (!(args instanceof ObjectNode obj) || !obj.has(FIELD)) {
                return null;
            }
            return sanitize(obj.get(FIELD).textValue());
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (raw.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        String trimmed = raw.strip().replaceAll("\\s+", " ");
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > MAX_CODE_POINTS) {
            return null;
        }
        return trimmed;
    }

    /** 判断目的值是否为「继续」继承标记（仅作分组继承，不可直接显示为标题）。 */
    public static boolean isContinuation(String purpose) {
        if (purpose == null) {
            return false;
        }
        String normalized = purpose.strip().replaceAll("[。！!，,.;；:：]+$", "").strip();
        return "继续".equals(normalized) || "continue".equalsIgnoreCase(normalized);
    }

    /** 返回移除 {@code purpose} 后的调用副本，供参数校验与业务执行器使用；无变更则返回原节点。 */
    public static JsonNode strip(JsonNode call) {
        if (call == null || !(call instanceof ObjectNode)
                || !supports(call.path("function").path("name").asText(""))) {
            return call;
        }
        String rawArgs = call.path("function").path("arguments").asText("");
        String cleaned = stripArgs(rawArgs);
        if (cleaned == rawArgs || cleaned.equals(rawArgs)) {
            return call;
        }
        ObjectNode copy = ((ObjectNode) call).deepCopy();
        ((ObjectNode) copy.get("function")).put("arguments", cleaned);
        return copy;
    }

    /** 移除参数 JSON 对象中的 {@code purpose} 字段；无该字段或解析失败时原样返回。 */
    public static String stripArgs(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank() || !rawArgs.contains("\"" + FIELD + "\"")) {
            return rawArgs;
        }
        try {
            JsonNode args = JSON.readTree(rawArgs);
            if (!(args instanceof ObjectNode obj) || obj.remove(FIELD) == null) {
                return rawArgs;
            }
            return JSON.writeValueAsString(obj);
        } catch (JsonProcessingException ignored) {
            return rawArgs;
        }
    }
}
