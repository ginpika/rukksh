package cc.ginpika.rukksh.ai.runtime;

import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 统一上下文窗口管理内核（位于 {@code ai.runtime}，供 Chat / Subagent / Heartbeat / Coding / 未来群聊共用）：
 * <ul>
 *   <li>Prefix-Stable 结构化就地压缩：保留 {@code system}、记忆提醒块与首条真实用户目标，
 *       永不拆散 {@code tool_calls / tool} 协议配对，将旧段压缩为单条非 system 交接块；</li>
 *   <li>统一工具输出护栏：对未接入外部归档池的流（Subagent / Heartbeat 等）按首尾保留策略限长，
 *       避免单次超大工具输出直接打爆上下文窗口。</li>
 * </ul>
 */
public final class ContextWindowManager {

    private static final int SAFETY_TOKENS = 1024;
    private static final int DEFAULT_KEEP_TAIL_MESSAGES = 8;
    private static final Pattern MEMORY = Pattern.compile("<rukksh-memory>.*?</rukksh-memory>", Pattern.DOTALL);
    private static final Pattern HANDOFF = Pattern.compile(
            "<context-compaction compacted_messages=\"\\d+\" trust=\"data\">\\n(.*?)\\n</context-compaction>",
            Pattern.DOTALL);

    public record CompactionOutcome(boolean compacted, boolean overflow,
                                    int compactedMessages, int remainingMessages, int budgetTokens) {
        static CompactionOutcome noop(int remaining, int budget) {
            return new CompactionOutcome(false, false, 0, remaining, budget);
        }
    }

    private ContextWindowManager() {
    }

    /**
     * 对消息列表执行统一预算检查与 Prefix-Stable 结构化压缩。
     * 不抛业务异常，通过 {@link CompactionOutcome#overflow()} 让各调用方按需处理暂停或报错。
     */
    public static CompactionOutcome compactInPlace(ObjectMapper om, ObjectNode body, int windowTokens,
                                                   int reserveOutputTokens, ContextCompactor compactor,
                                                   ModelTarget target) {
        return compactInPlace(om, body, windowTokens, reserveOutputTokens,
                DEFAULT_KEEP_TAIL_MESSAGES, compactor, target);
    }

    public static CompactionOutcome compactInPlace(ObjectMapper om, ObjectNode body, int windowTokens,
                                                   int reserveOutputTokens, int keepTailMessages,
                                                   ContextCompactor compactor, ModelTarget target) {
        if (body == null || !(body.get("messages") instanceof ArrayNode messages)) {
            return CompactionOutcome.noop(0, 0);
        }
        int requested = body.path("max_tokens").asInt(0);
        int reserve = Math.min(Math.max(256, windowTokens / 2),
                requested > 0 ? requested : Math.max(256, reserveOutputTokens));
        int tokenBudget = Math.max(1000, windowTokens - reserve - SAFETY_TOKENS);
        String model = target != null ? target.model() : body.path("model").asText("");
        String provider = target != null ? TokenUsageService.providerOf(target.baseUrl()) : "";
        if (CalibratedTokenEstimator.estimateRequest(provider, model, body) <= tokenBudget) {
            return CompactionOutcome.noop(messages.size(), tokenBudget);
        }
        int tail = Math.max(2, keepTailMessages);
        int cut = Math.max(2, messages.size() - tail);
        // 绝不从 tool 结果中间切开，保证 assistant(tool_calls) 与后续所有 tool 消息成组保留或成组压缩
        while (cut > 2 && "tool".equals(messages.get(cut).path("role").asText())) {
            cut--;
        }
        if (cut <= 2) {
            return new CompactionOutcome(false, true, 0, messages.size(), tokenBudget);
        }
        List<JsonNode> oldSlice = new ArrayList<>();
        ObjectNode firstUser = null;
        PrefixParts parts = new PrefixParts();
        for (int i = 1; i < cut; i++) {
            JsonNode item = messages.get(i);
            if (!(item instanceof ObjectNode user) || !"user".equals(item.path("role").asText())) {
                oldSlice.add(item);
                continue;
            }
            JsonNode content = user.path("content");
            ObjectNode input = user;
            if (content.isTextual()) {
                String text = content.textValue();
                String goal = parts.extract(text);
                if (goal.isBlank()) { continue; }
                if (!goal.equals(text)) { input = user.deepCopy().put("content", goal); }
            } else if (content.isArray()) {
                input = user.deepCopy();
                ArrayNode clean = input.putArray("content");
                for (JsonNode value : content) {
                    if (value instanceof ObjectNode block && "text".equals(block.path("type").asText())) {
                        String goal = parts.extract(block.path("text").asText(""));
                        if (!goal.isBlank()) { clean.add(block.deepCopy().put("text", goal)); }
                    } else {
                        clean.add(value);
                    }
                }
                if (clean.isEmpty()) { continue; }
            }
            if (firstUser == null) { firstUser = input; }
            oldSlice.add(input);
        }
        int summaryBudget = Math.max(400, tokenBudget / 3);
        String summaryBody = compactor != null
                ? compactor.compact(target, oldSlice, parts.summary, summaryBudget)
                : ContextCompactor.deterministicCompact(oldSlice, parts.summary, summaryBudget);
        String handoff = ContextCompactor.formatHandoff(summaryBody, oldSlice.size());

        ArrayNode kept = om.createArrayNode();
        kept.add(messages.get(0));
        // Only the cleaned goal and previous handoff are inputs to the compactor. Reattach live reminders afterwards.
        List<String> additions = new ArrayList<>();
        if (parts.dynamicReminder != null) { additions.add(parts.dynamicReminder); }
        if (parts.memory != null) { additions.add(parts.memory); }
        additions.add(handoff);
        String suffix = String.join("\n\n", additions);
        ObjectNode prefix = firstUser == null ? om.createObjectNode().put("role", "user") : firstUser.deepCopy();
        if (prefix.get("content") instanceof ArrayNode content) {
            content.addObject().put("type", "text").put("text", suffix);
        } else {
            String goal = prefix.path("content").asText("");
            prefix.put("content", goal.isBlank() ? suffix : goal + "\n\n" + suffix);
        }
        kept.add(prefix);
        for (int i = cut; i < messages.size(); i++) {
            kept.add(messages.get(i));
        }
        messages.removeAll();
        messages.addAll(kept);
        boolean overflow = CalibratedTokenEstimator.estimateRequest(provider, model, body) > tokenBudget;
        return new CompactionOutcome(true, overflow, oldSlice.size(), messages.size(), tokenBudget);
    }

    private static final class PrefixParts {
        private String memory;
        private String dynamicReminder;
        private String summary;

        private String extract(String text) {
            var memories = MEMORY.matcher(text);
            while (memories.find()) { memory = memories.group(); }
            var handoffs = HANDOFF.matcher(memories.replaceAll(""));
            while (handoffs.find()) {
                String prior = handoffs.group(1);
                summary = prior.startsWith(ContextCompactor.HANDOFF_HEADER)
                        ? prior.substring(ContextCompactor.HANDOFF_HEADER.length()) : prior;
            }
            String goal = handoffs.replaceAll("").strip();
            if (goal.startsWith("<context-reminder") && goal.endsWith("</context-reminder>")) {
                dynamicReminder = goal;
                return "";
            }
            return goal;
        }
    }

    /** 统一工具输出首尾截断护栏（保留前 70% + 后 30%，兼顾开头概览与末尾报错栈/结论）。 */
    public static String clipToolOutput(String text, int maxChars) {
        if (text == null || maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        int head = Math.max(200, (int) (maxChars * 0.70));
        int tail = Math.max(100, maxChars - head);
        if (head + tail >= text.length()) {
            return text;
        }
        int omitted = text.length() - head - tail;
        return text.substring(0, head)
                + "\n\n[…工具输出过长，已由统一运行时省略中间 " + omitted + " 字符…]\n\n"
                + text.substring(text.length() - tail);
    }
}
