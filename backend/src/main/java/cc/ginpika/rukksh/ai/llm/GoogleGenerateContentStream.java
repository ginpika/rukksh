package cc.ginpika.rukksh.ai.llm;

import cc.ginpika.rukksh.stats.TokenUsageService.Usage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Decodes Google AI (Gemini) streamGenerateContent?alt=sse while preserving thought signatures for tool turns. */
final class GoogleGenerateContentStream {
    private final ObjectMapper json;
    private final OpenAiChatClient.DeltaListener listener;
    private final Runnable onChunk;
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final List<ToolCall> toolCalls = new ArrayList<>();
    private final ArrayNode nativeParts;
    private final Map<String, String> nativeCallIds = new LinkedHashMap<>();
    private boolean hasSignature;
    private boolean received;
    private String rawFinishReason;
    private String finishReason;
    private Usage usage;

    private record ToolCall(String id, String name, JsonNode args) {}

    GoogleGenerateContentStream(ObjectMapper json, OpenAiChatClient.DeltaListener listener, Runnable onChunk) {
        this.json = json;
        this.listener = listener;
        this.onChunk = onChunk;
        this.nativeParts = json.createArrayNode();
    }

    void read(BufferedReader reader) throws IOException {
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                flushEvent(data);
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) data.append('\n');
                data.append(line, 5, line.length());
            }
        }
        flushEvent(data);
        if (!received || rawFinishReason == null) {
            throw new IOException("流式响应在完成前断开；未接收完整模型结果");
        }
        if ("MALFORMED_FUNCTION_CALL".equals(rawFinishReason)) {
            throw new IOException("Google AI 工具调用格式异常（MALFORMED_FUNCTION_CALL）");
        }
        finishReason = normalizeFinishReason(rawFinishReason, !toolCalls.isEmpty());
    }

    private void flushEvent(StringBuilder data) throws IOException {
        if (data.isEmpty()) return;
        String payload = data.toString().strip();
        data.setLength(0);
        if (payload.isEmpty() || "[DONE]".equals(payload)) return;
        JsonNode event = json.readTree(payload);
        if (event != null && event.isObject()) {
            accept(event);
        }
    }

    private void accept(JsonNode event) throws IOException {
        if (event.path("error").isObject()) {
            throw streamError(event.path("error"));
        }
        Usage parsedUsage = parseUsage(event.path("usageMetadata"));
        if (parsedUsage != null) {
            usage = parsedUsage;
        }
        JsonNode candidates = event.path("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            String blockReason = event.path("promptFeedback").path("blockReason").asText("");
            if (!blockReason.isEmpty()) {
                String detail = event.path("promptFeedback").path("blockReasonMessage").asText("");
                String suffix = detail.isBlank() ? blockReason : blockReason + " (" + detail + ")";
                throw new OpenAiChatClient.ChatFailure(400, "Google AI 请求被安全策略拦截: " + suffix, null);
            }
            return;
        }
        JsonNode candidate = candidates.get(0);
        if (!candidate.isObject()) return;
        received = true;
        JsonNode parts = candidate.path("content").path("parts");
        if (parts.isArray()) {
            for (JsonNode part : parts) {
                if (part.isObject()) {
                    acceptPart(part);
                }
            }
        }
        String reason = candidate.path("finishReason").asText(null);
        if (reason != null && !reason.isEmpty() && !"FINISH_REASON_UNSPECIFIED".equals(reason)) {
            rawFinishReason = reason;
        }
    }

    private void acceptPart(JsonNode part) throws IOException {
        boolean isThought = part.path("thought").asBoolean(false);
        String signature = extractSignature(part);
        if (signature != null) {
            hasSignature = true;
        }

        if (part.path("functionCall").isObject()) {
            JsonNode fc = part.path("functionCall");
            String name = fc.path("name").asText("");
            if (name.isBlank()) {
                throw new IOException("Google AI 流式响应包含缺少函数名的工具调用");
            }
            JsonNode args = fc.path("args");
            if (args.isMissingNode() || args.isNull()) {
                args = json.createObjectNode();
            } else if (!args.isObject()) {
                throw new IOException("Google AI 流式响应包含无效的工具参数");
            }
            String nativeId = fc.path("id").asText(null);
            if (nativeId != null && nativeId.isBlank()) {
                nativeId = null;
            }
            String internalId = nativeId != null ? nativeId : "gemini_call_" + (toolCalls.size() + 1);
            toolCalls.add(new ToolCall(internalId, name, args.deepCopy()));
            if (nativeId != null) {
                nativeCallIds.put(internalId, nativeId);
            }
            ObjectNode nativePart = json.createObjectNode();
            ObjectNode nativeCall = nativePart.putObject("functionCall").put("name", name);
            if (nativeId != null) {
                nativeCall.put("id", nativeId);
            }
            nativeCall.set("args", args.deepCopy());
            if (signature != null) {
                nativePart.put("thoughtSignature", signature);
            }
            nativeParts.add(nativePart);
            onChunk.run();
            return;
        }

        if (part.has("text") && part.path("text").isTextual()) {
            String chunk = part.path("text").asText();
            if (!chunk.isEmpty()) {
                publish(chunk, isThought);
            }
            appendNativeTextPart(chunk, isThought, signature);
            return;
        }

        if (signature != null) {
            nativeParts.addObject().put("thoughtSignature", signature);
        }
    }

    private void appendNativeTextPart(String chunk, boolean isThought, String signature) {
        if (chunk.isEmpty() && signature == null) return;
        if (!nativeParts.isEmpty()) {
            JsonNode lastNode = nativeParts.get(nativeParts.size() - 1);
            if (lastNode instanceof ObjectNode last
                    && last.has("text")
                    && !last.has("functionCall")
                    && !last.has("thoughtSignature")
                    && last.path("thought").asBoolean(false) == isThought) {
                if (!chunk.isEmpty()) {
                    last.put("text", last.path("text").asText() + chunk);
                }
                if (signature != null) {
                    last.put("thoughtSignature", signature);
                }
                return;
            }
        }
        ObjectNode node = nativeParts.addObject();
        if (isThought) {
            node.put("thought", true);
        }
        node.put("text", chunk);
        if (signature != null) {
            node.put("thoughtSignature", signature);
        }
    }

    private static String extractSignature(JsonNode part) {
        String sig = part.path("thoughtSignature").asText(null);
        if (sig == null || sig.isEmpty()) {
            sig = part.path("thought_signature").asText(null);
        }
        return sig == null || sig.isEmpty() ? null : sig;
    }

    private void publish(String chunk, boolean thinking) {
        (thinking ? reasoning : text).append(chunk);
        onChunk.run();
        if (listener != null) {
            if (thinking) listener.onDelta(chunk, null);
            else listener.onDelta(null, chunk);
        }
    }

    ObjectNode message(String model) {
        ObjectNode message = json.createObjectNode().put("role", "assistant");
        if (text.isEmpty()) message.putNull("content");
        else message.put("content", text.toString());
        if (!reasoning.isEmpty()) message.put("reasoning_content", reasoning.toString());
        // Only non-truncated responses authorize tool execution.
        if ("tool_calls".equals(finishReason) && !toolCalls.isEmpty()) {
            ArrayNode calls = message.putArray("tool_calls");
            for (ToolCall call : toolCalls) {
                calls.addObject()
                        .put("id", call.id())
                        .put("type", "function")
                        .putObject("function")
                        .put("name", call.name())
                        .put("arguments", call.args().toString());
            }
            attachNativeContent(message, model);
        } else if (hasSignature && !nativeParts.isEmpty()) {
            attachNativeContent(message, model);
        }
        return message;
    }

    private void attachNativeContent(ObjectNode message, String model) {
        ObjectNode nativeContent = message.putObject(GoogleGenerateContentRequest.NATIVE_CONTENT)
                .put("model", GoogleGenerateContentRequest.normalizeModelId(model));
        nativeContent.set("parts", nativeParts.deepCopy());
        if (!nativeCallIds.isEmpty()) {
            ObjectNode ids = nativeContent.putObject("callIds");
            nativeCallIds.forEach(ids::put);
        }
    }

    static Usage parseUsage(JsonNode meta) {
        if (!meta.isObject()) return null;
        Long prompt = number(meta, "promptTokenCount");
        Long toolUsePrompt = number(meta, "toolUsePromptTokenCount");
        Long candidates = number(meta, "candidatesTokenCount");
        Long thoughts = number(meta, "thoughtsTokenCount");
        Long total = number(meta, "totalTokenCount");
        Long cached = number(meta, "cachedContentTokenCount");

        Long input = prompt;
        if (input != null && toolUsePrompt != null && toolUsePrompt > 0) {
            input += toolUsePrompt;
        }
        long thoughtTokens = thoughts == null ? 0L : Math.max(0L, thoughts);
        Long output;
        if (candidates != null && thoughtTokens > 0) {
            // Google AI API reports candidatesTokenCount excluding thoughtsTokenCount (total = input + candidates + thoughts);
            // handle gateways that already fold thoughts into candidatesTokenCount as well.
            if (total != null && input != null && input + candidates == total && candidates >= thoughtTokens) {
                output = candidates;
            } else {
                output = candidates + thoughtTokens;
            }
        } else if (candidates != null) {
            output = candidates;
        } else if (thoughtTokens > 0) {
            output = thoughtTokens;
        } else {
            output = null;
        }
        return Usage.reported(input, output, total, false,
                cached == null ? 0L : cached, thoughtTokens, 0L);
    }

    private static Long number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null;
    }

    Usage usage() { return usage; }
    boolean received() { return received; }
    String finishReason() { return finishReason; }

    void appendObservedText(StringBuilder target) {
        target.append(text).append(reasoning);
        for (ToolCall call : toolCalls) {
            target.append(call.name()).append(call.args().toString());
        }
    }

    private static String normalizeFinishReason(String reason, boolean hasTools) {
        return switch (reason) {
            case "STOP" -> hasTools ? "tool_calls" : "stop";
            case "MAX_TOKENS" -> "length";
            case "SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII",
                    "IMAGE_SAFETY", "IMAGE_PROHIBITED_CONTENT", "IMAGE_RECITATION" -> "content_filter";
            default -> hasTools ? "tool_calls" : reason.toLowerCase(Locale.ROOT);
        };
    }

    private static OpenAiChatClient.ChatFailure streamError(JsonNode error) {
        int status = error.path("code").asInt(0);
        String grpcStatus = error.path("status").asText("");
        if (status <= 0) {
            status = switch (grpcStatus) {
                case "INVALID_ARGUMENT", "FAILED_PRECONDITION", "OUT_OF_RANGE" -> 400;
                case "UNAUTHENTICATED" -> 401;
                case "PERMISSION_DENIED" -> 403;
                case "NOT_FOUND" -> 404;
                case "RESOURCE_EXHAUSTED" -> 429;
                case "INTERNAL", "DATA_LOSS" -> 500;
                case "UNAVAILABLE" -> 503;
                case "DEADLINE_EXCEEDED" -> 504;
                default -> 0;
            };
        }
        String detail = error.path("message").asText(grpcStatus.isEmpty() ? "unknown error" : grpcStatus);
        return new OpenAiChatClient.ChatFailure(status, "Google AI SSE: " + detail, null);
    }
}
