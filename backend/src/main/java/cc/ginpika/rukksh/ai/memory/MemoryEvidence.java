package cc.ginpika.rukksh.ai.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.LinkedHashMap;

/** 来源由调用方提供；模型只能选择可核对的原话，不能自造来源 ID。 */
public final class MemoryEvidence {
    private static final ObjectMapper JSON = new ObjectMapper();
    private MemoryEvidence() { }

    public static String ref(String kind, long id, String text) {
        return ref(kind, id, text, System.currentTimeMillis());
    }

    public static String ref(String kind, long id, String text, long observedAt) {
        ArrayNode refs = JSON.createArrayNode();
        refs.addObject().put("ref", kind + ":" + id).put("text", text == null ? "" : text)
                .put("observedAt", observedAt);
        return refs.toString();
    }

    /** Only the caller that persisted a human message can supply this source. */
    public static String userInput(long id, String text, long observedAt) {
        if (id <= 0) { return "[]"; }
        ArrayNode refs = JSON.createArrayNode();
        refs.addObject().put("ref", "chat_message:" + id).put("role", "user")
                .put("text", text == null ? "" : text).put("observedAt", observedAt);
        return refs.toString();
    }

    public static String merge(String a, String b) {
        LinkedHashMap<String, JsonNode> distinct = new LinkedHashMap<>();
        for (String value : new String[]{a, b}) {
            try {
                JsonNode arr = JSON.readTree(value == null ? "[]" : value);
                if (!arr.isArray()) { continue; }
                for (JsonNode node : arr) {
                    String key = node.isObject() ? node.path("ref").asText("") : node.asText();
                    if (!key.isBlank()) { distinct.put(key, node); }
                }
            } catch (Exception ignored) { }
        }
        ArrayNode out = JSON.createArrayNode(); distinct.values().forEach(out::add);
        return out.toString();
    }

    public static int count(String refs) {
        try { return JSON.readTree(merge(null, refs)).size(); }
        catch (Exception ignored) { return 0; }
    }

    /** 兼容早期的事件 ID 数组和现在的带类型证据引用。 */
    public static java.util.Set<String> references(String refs) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        try {
            JsonNode arr = JSON.readTree(refs == null ? "[]" : refs);
            if (arr != null && arr.isArray()) {
                for (JsonNode n : arr) {
                    String ref = n.isObject() ? n.path("ref").asText("")
                            : n.isNumber() ? "memory_event:" + n.asLong() : n.asText("");
                    if (!ref.isBlank()) { out.add(ref); }
                }
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static long latestObservation(String refs) {
        long at = 0;
        try { for (JsonNode n : JSON.readTree(merge(null, refs))) { at = Math.max(at, n.path("observedAt").asLong()); } }
        catch (Exception ignored) { }
        return at;
    }

    public static String userQuote(String refs, String quote) {
        ArrayNode out = JSON.createArrayNode();
        if (quote == null || quote.isBlank()) { return out.toString(); }
        try {
            for (JsonNode n : JSON.readTree(merge(null, refs))) {
                if (userSource(n) && n.path("text").asText("").contains(quote)) {
                    out.add(((com.fasterxml.jackson.databind.node.ObjectNode) n).deepCopy().put("quote", quote));
                }
            }
        } catch (Exception ignored) { }
        return out.toString();
    }

    public static boolean hasUserQuote(String refs) {
        try {
            for (JsonNode n : JSON.readTree(merge(null, refs))) {
                String quote = n.path("quote").asText("");
                if (userSource(n) && !quote.isBlank() && n.path("text").asText("").contains(quote)) {
                    return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Explicit intent from a different message in an extraction batch cannot authorize this quote. */
    public static boolean singleUserStatement(String refs, String quote) {
        if (quote == null || quote.isBlank() || quote.length() > 100 || quote.contains("\n")) return false;
        try {
            int messages = 0;
            for (JsonNode n : JSON.readTree(merge(null, refs))) {
                if (!n.path("ref").asText().startsWith("chat_message:")) continue;
                if (!userSource(n) || !n.path("text").asText().strip().equals(quote)) return false;
                messages++;
            }
            return messages == 1;
        } catch (Exception ignored) { return false; }
    }

    private static boolean userSource(JsonNode ref) {
        return "user".equals(ref.path("role").asText())
                && ref.path("ref").asText("").startsWith("chat_message:");
    }
}
