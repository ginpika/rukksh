package cc.ginpika.rukksh.ai.llm;

import cc.ginpika.rukksh.ai.core.util.LlmJson;
import cc.ginpika.rukksh.config.ModelReasoning;
import cc.ginpika.rukksh.config.ModelTarget;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.Request;

/** Converts the shared conversation representation to the Google AI (Gemini) GenerateContent REST wire format. */
public final class GoogleGenerateContentRequest {
    public static final String NATIVE_CONTENT = "_google_content";
    static final String SKIP_THOUGHT_SIGNATURE = "skip_thought_signature_validator";
    private static final Set<String> IMAGE_MEDIA = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");
    private static final Pattern VERSION_SUFFIX = Pattern.compile("(?i).*/v\\d+(?:alpha|beta)?$");
    private static final Pattern MODELS_TAIL = Pattern.compile("(?i)/models(?:/[^/]+)?$");

    private GoogleGenerateContentRequest() {}

    static String normalizeModelId(String model) {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Google AI API 模型名不能为空");
        }
        String id = model.strip();
        if (id.regionMatches(true, 0, "models/", 0, 7)) {
            id = id.substring(7);
        }
        if (id.isEmpty() || id.contains("/") || id.contains("?") || id.contains("#")
                || id.contains(":") || id.contains("..") || id.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Google AI API 模型名格式无效: " + model);
        }
        return id;
    }

    private static String normalizeModelIdOrEmpty(String model) {
        if (model == null || model.isBlank()) return "";
        String id = model.strip();
        return id.regionMatches(true, 0, "models/", 0, 7) ? id.substring(7) : id;
    }

    static HttpUrl generateUrl(String baseUrl, String model) {
        HttpUrl base = HttpUrl.get(baseUrl.strip());
        String modelId = normalizeModelId(model);
        String path = base.encodedPath().replaceFirst("/+$", "");
        String nextPath;
        if (path.endsWith(":streamGenerateContent")) {
            nextPath = path;
        } else if (path.endsWith(":generateContent")) {
            nextPath = path.substring(0, path.length() - ":generateContent".length()) + ":streamGenerateContent";
        } else if (path.endsWith("/models")) {
            nextPath = path + "/" + modelId + ":streamGenerateContent";
        } else if (VERSION_SUFFIX.matcher(path).matches()) {
            nextPath = path + "/models/" + modelId + ":streamGenerateContent";
        } else {
            nextPath = path + "/v1beta/models/" + modelId + ":streamGenerateContent";
        }
        return base.newBuilder()
                .encodedPath(nextPath)
                .setQueryParameter("alt", "sse")
                .fragment(null)
                .build();
    }

    static HttpUrl modelInfoUrl(String baseUrl, String model) {
        HttpUrl base = HttpUrl.get(baseUrl.strip());
        String modelId = normalizeModelId(model);
        String root = versionedRoot(base.encodedPath());
        return base.newBuilder()
                .encodedPath(root + "/models/" + modelId)
                .query(null)
                .fragment(null)
                .build();
    }

    static HttpUrl modelsListUrl(String baseUrl) {
        HttpUrl base = HttpUrl.get(baseUrl.strip());
        String root = versionedRoot(base.encodedPath());
        return base.newBuilder()
                .encodedPath(root + "/models")
                .query(null)
                .fragment(null)
                .build();
    }

    private static String versionedRoot(String rawPath) {
        String path = rawPath.replaceFirst("/+$", "");
        int action = path.lastIndexOf(':');
        int slash = path.lastIndexOf('/');
        if (action > slash) {
            path = path.substring(0, action);
        }
        path = MODELS_TAIL.matcher(path).replaceFirst("");
        if (!VERSION_SUFFIX.matcher(path).matches()) {
            path += "/v1beta";
        }
        return path;
    }

    static Request.Builder request(ModelTarget target) {
        return new Request.Builder()
                .url(generateUrl(target.baseUrl(), target.model()))
                .header("x-goog-api-key", target.apiKey())
                .header("Accept", "text/event-stream");
    }

    /** 原生请求与发送前窗口检查共享同一输出上限计算；未配置且请求未指定时返回 null（跟随模型服务默认）。 */
    public static Integer maxOutputTokens(ObjectNode source, Integer configured) {
        int requested = source.path("max_completion_tokens").asInt();
        if (requested <= 0) requested = source.path("max_tokens").asInt();
        if (configured != null && configured > 0) {
            return requested > 0 ? Math.min(requested, configured) : configured;
        }
        return requested > 0 ? requested : null;
    }

    public static ObjectNode body(ObjectNode source, ModelTarget target) {
        ObjectNode body = source.objectNode();
        ArrayNode systemParts = body.arrayNode();
        ArrayNode contents = body.putArray("contents");
        Map<String, String> toolNamesById = new HashMap<>();
        Map<String, String> nativeCallIdsById = new HashMap<>();
        String targetModelId = normalizeModelId(target.model());
        boolean needsThoughtSignature = ModelReasoning.requiresGoogleThoughtSignature(targetModelId);

        JsonNode history = source.path("messages");
        for (int i = 0; i < history.size(); i++) {
            JsonNode message = history.get(i);
            String role = message.path("role").asText();
            switch (role) {
                case "system", "developer" -> addContent(systemParts, message.path("content"), true);
                case "user" -> {
                    ArrayNode parts = body.arrayNode();
                    addContent(parts, message.path("content"), false);
                    appendContent(contents, "user", parts, false);
                }
                case "assistant" -> {
                    registerToolCallNames(message, toolNamesById);
                    ArrayNode parts = body.arrayNode();
                    JsonNode nativeMessage = message.path(NATIVE_CONTENT);
                    if (targetModelId.equals(normalizeModelIdOrEmpty(nativeMessage.path("model").asText()))
                            && nativeMessage.path("parts") instanceof ArrayNode nativeParts
                            && !nativeParts.isEmpty()) {
                        parts.addAll(nativeParts.deepCopy());
                        registerNativeCallIds(nativeMessage.path("callIds"), nativeCallIdsById);
                    } else {
                        addContent(parts, message.path("content"), false);
                        JsonNode calls = message.path("tool_calls");
                        for (int c = 0; c < calls.size(); c++) {
                            addFunctionCall(parts, calls.get(c), c == 0 && needsThoughtSignature);
                        }
                    }
                    appendContent(contents, "model", parts, false);
                }
                case "tool" -> {
                    ArrayNode parts = body.arrayNode();
                    ArrayNode extraParts = body.arrayNode();
                    addFunctionResponse(parts, extraParts, message, toolNamesById, nativeCallIdsById);
                    appendContent(contents, "user", parts, true);
                    if (!extraParts.isEmpty()) {
                        appendContent(contents, "user", extraParts, false);
                    }
                }
                default -> throw new IllegalArgumentException("Google AI API 不支持消息角色 " + role);
            }
        }
        if (contents.isEmpty()) {
            throw new IllegalArgumentException("Google AI API 至少需要一条对话消息");
        }
        // Gemini 要求对话以 user 开头且以 user 结尾（Steering 可能在尾部留下临时 assistant 回复）。
        if ("model".equals(contents.get(0).path("role").asText())) {
            ObjectNode lead = body.objectNode().put("role", "user");
            lead.putArray("parts").addObject().put("text", "请根据当前对话继续。");
            contents.insert(0, lead);
        }
        if ("model".equals(contents.get(contents.size() - 1).path("role").asText())) {
            contents.addObject().put("role", "user")
                    .putArray("parts").addObject().put("text", "请根据当前对话继续。");
        }
        if (!systemParts.isEmpty()) {
            body.putObject("systemInstruction").set("parts", systemParts);
        }
        addTools(body, source);
        addGenerationConfig(body, source, target, targetModelId);
        return body;
    }

    private static void registerToolCallNames(JsonNode message, Map<String, String> toolNamesById) {
        JsonNode calls = message.path("tool_calls");
        if (!calls.isArray()) return;
        for (JsonNode call : calls) {
            String id = call.path("id").asText("");
            String name = call.path("function").path("name").asText("");
            if (!id.isBlank() && !name.isBlank()) {
                toolNamesById.put(id, name);
            }
        }
    }

    private static void registerNativeCallIds(JsonNode callIds, Map<String, String> nativeCallIdsById) {
        if (!callIds.isObject()) return;
        callIds.fields().forEachRemaining(entry -> {
            if (entry.getValue().isTextual() && !entry.getValue().asText().isBlank()) {
                nativeCallIdsById.put(entry.getKey(), entry.getValue().asText());
            }
        });
    }

    private static void appendContent(ArrayNode contents, String role, ArrayNode parts, boolean functionResponse) {
        if (parts.isEmpty()) return;
        JsonNode previous = contents.isEmpty() ? null : contents.get(contents.size() - 1);
        if (previous == null || !role.equals(previous.path("role").asText())) {
            contents.addObject().put("role", role).set("parts", parts);
            return;
        }
        ArrayNode existing = (ArrayNode) previous.path("parts");
        if (functionResponse) {
            // Keep all parallel functionResponse parts contiguous before any trailing observation text/images.
            int index = 0;
            while (index < existing.size() && existing.get(index).has("functionResponse")) {
                index++;
            }
            for (int i = 0; i < parts.size(); i++) {
                existing.insert(index + i, parts.get(i));
            }
        } else {
            existing.addAll(parts);
        }
    }

    private static void addContent(ArrayNode parts, JsonNode content, boolean textOnly) {
        if (content.isTextual()) {
            addText(parts, content.asText());
            return;
        }
        for (JsonNode item : content) {
            String type = item.path("type").asText();
            if ("text".equals(type)) {
                addText(parts, item.path("text").asText());
            } else if (!textOnly && "image_url".equals(type)) {
                addImage(parts, item.path("image_url").path("url").asText());
            } else {
                throw new IllegalArgumentException("Google AI API 不支持此内容类型 " + type);
            }
        }
    }

    private static void addText(ArrayNode parts, String text) {
        if (!text.isBlank()) {
            parts.addObject().put("text", text);
        }
    }

    private static void addImage(ArrayNode parts, String url) {
        if (url.startsWith("data:")) {
            int delimiter = url.indexOf(";base64,");
            if (delimiter > 5 && IMAGE_MEDIA.contains(url.substring(5, delimiter))) {
                parts.addObject().putObject("inlineData")
                        .put("mimeType", url.substring(5, delimiter))
                        .put("data", url.substring(delimiter + 8));
                return;
            }
            throw new IllegalArgumentException("Google AI API 图片需使用 PNG、JPEG、GIF 或 WebP Base64 数据");
        }
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed != null && "generativelanguage.googleapis.com".equalsIgnoreCase(parsed.host())
                && parsed.encodedPath().contains("/files/")) {
            parts.addObject().putObject("fileData").put("fileUri", url);
            return;
        }
        throw new IllegalArgumentException("Google AI API 图片需使用 Base64 数据 URL（PNG、JPEG、GIF 或 WebP）");
    }

    private static void addFunctionCall(ArrayNode parts, JsonNode call, boolean attachSkipSignature) {
        JsonNode function = call.path("function");
        String name = function.path("name").asText("");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Google AI API 工具调用缺少函数名");
        }
        JsonNode args = function.path("arguments");
        if (args.isTextual()) {
            args = LlmJson.readTree(args.asText());
        }
        ObjectNode part = parts.addObject();
        part.putObject("functionCall")
                .put("name", name)
                .set("args", args.isObject() ? args.deepCopy() : parts.objectNode());
        if (attachSkipSignature) {
            part.put("thoughtSignature", SKIP_THOUGHT_SIGNATURE);
        }
    }

    private static void addFunctionResponse(ArrayNode parts, ArrayNode extraParts, JsonNode message,
                                            Map<String, String> toolNamesById,
                                            Map<String, String> nativeCallIdsById) {
        String callId = message.path("tool_call_id").asText("");
        String name = toolNamesById.get(callId);
        if (name == null || name.isBlank()) {
            name = message.path("name").asText("");
        }
        if (name.isBlank()) {
            throw new IllegalArgumentException("Google AI API 工具结果缺少对应的函数名");
        }
        ObjectNode fnResp = parts.addObject().putObject("functionResponse").put("name", name);
        String nativeId = nativeCallIdsById.get(callId);
        if (nativeId != null && !nativeId.isBlank()) {
            fnResp.put("id", nativeId);
        }
        boolean isError = message.path("is_error").asBoolean(false);
        JsonNode content = message.path("content");
        ObjectNode payload = parts.objectNode();
        if (content.isTextual()) {
            String raw = content.asText();
            if (isError) {
                payload.put("error", raw);
            } else {
                JsonNode parsed = tryParseObject(raw);
                if (parsed != null) {
                    payload = (ObjectNode) parsed;
                } else {
                    payload.put("result", raw);
                }
            }
        } else if (content.isArray()) {
            StringBuilder textOut = new StringBuilder();
            for (JsonNode item : content) {
                String type = item.path("type").asText();
                if ("text".equals(type)) {
                    if (!textOut.isEmpty()) textOut.append('\n');
                    textOut.append(item.path("text").asText());
                } else if ("image_url".equals(type)) {
                    addImage(extraParts, item.path("image_url").path("url").asText());
                }
            }
            payload.put(isError ? "error" : "result", textOut.toString());
        } else if (content.isObject()) {
            payload = (ObjectNode) content.deepCopy();
        } else {
            payload.put(isError ? "error" : "result", "");
        }
        fnResp.set("response", payload);
    }

    private static JsonNode tryParseObject(String raw) {
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null;
        JsonNode node = LlmJson.readTree(trimmed);
        return node.isObject() ? node : null;
    }

    private static void addTools(ObjectNode body, ObjectNode source) {
        JsonNode tools = source.path("tools");
        if (!tools.isArray() || tools.isEmpty()) return;
        ArrayNode declarations = body.putArray("tools").addObject().putArray("functionDeclarations");
        for (JsonNode tool : tools) {
            JsonNode function = tool.path("function");
            String name = function.path("name").asText("");
            if (!"function".equals(tool.path("type").asText()) || name.isBlank()) {
                throw new IllegalArgumentException("Google AI API 工具需要有效的函数定义");
            }
            ObjectNode decl = declarations.addObject().put("name", name);
            if (function.path("description").isTextual() && !function.path("description").asText().isEmpty()) {
                decl.set("description", function.get("description"));
            }
            JsonNode schema = function.path("parameters");
            if (hasDeclaredParameters(schema)) {
                ObjectNode cleaned = (ObjectNode) schema.deepCopy();
                cleaned.remove("$schema");
                decl.set("parametersJsonSchema", cleaned);
            }
        }
        JsonNode choice = source.path("tool_choice");
        if (choice.isMissingNode() || choice.isNull()) return;
        ObjectNode fcc = body.putObject("toolConfig").putObject("functionCallingConfig");
        if (choice.isObject() && "function".equals(choice.path("type").asText())) {
            String fnName = choice.path("function").path("name").asText("");
            if (fnName.isBlank()) {
                throw new IllegalArgumentException("Google AI API 指定工具调用缺少函数名");
            }
            fcc.put("mode", "ANY").putArray("allowedFunctionNames").add(fnName);
        } else {
            String mode = switch (choice.asText("auto")) {
                case "required" -> "ANY";
                case "none" -> "NONE";
                default -> "AUTO";
            };
            fcc.put("mode", mode);
        }
    }

    private static boolean hasDeclaredParameters(JsonNode schema) {
        if (!schema.isObject() || schema.isEmpty()) return false;
        JsonNode properties = schema.path("properties");
        if (properties.isObject()) {
            return !properties.isEmpty();
        }
        return !("object".equals(schema.path("type").asText()) && schema.size() == 1);
    }

    private static void addGenerationConfig(ObjectNode body, ObjectNode source, ModelTarget target, String modelId) {
        ObjectNode gen = body.objectNode();
        Integer maxTokens = maxOutputTokens(source, target.maxOutputTokens());
        if (maxTokens != null && maxTokens > 0) {
            gen.put("maxOutputTokens", maxTokens);
        }
        if (source.path("temperature").isNumber()) {
            gen.set("temperature", source.get("temperature"));
        }
        if (source.path("top_p").isNumber()) {
            gen.set("topP", source.get("top_p"));
        }
        JsonNode stop = source.path("stop");
        if (stop.isTextual() && !stop.asText().isEmpty()) {
            gen.putArray("stopSequences").add(stop.asText());
        } else if (stop.isArray() && !stop.isEmpty()) {
            gen.set("stopSequences", stop.deepCopy());
        }
        String effort = source.path("reasoning_effort").asText(null);
        if (effort != null && !effort.isBlank()) {
            String level = toThinkingLevel(effort);
            gen.putObject("thinkingConfig")
                    .put("thinkingLevel", level)
                    .put("includeThoughts", true);
        } else if (ModelReasoning.supportsGoogleThoughts(modelId)) {
            gen.putObject("thinkingConfig").put("includeThoughts", true);
        }
        if (!gen.isEmpty()) {
            body.set("generationConfig", gen);
        }
    }

    private static String toThinkingLevel(String effort) {
        return switch (effort.strip().toLowerCase(Locale.ROOT)) {
            case "minimal" -> "MINIMAL";
            case "low" -> "LOW";
            case "medium" -> "MEDIUM";
            case "high" -> "HIGH";
            case "xhigh" -> "XHIGH";
            default -> throw new IllegalArgumentException("Google AI API 不支持的思考强度: " + effort);
        };
    }
}
