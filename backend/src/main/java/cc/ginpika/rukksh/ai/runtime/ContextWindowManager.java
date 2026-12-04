package cc.ginpika.rukksh.ai.runtime;

import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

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
        while (cut > 1 && "tool".equals(messages.get(cut).path("role").asText())) {
            cut--;
        }
        if (cut <= 2) {
            return new CompactionOutcome(false, true, 0, messages.size(), tokenBudget);
        }
        List<JsonNode> oldSlice = new ArrayList<>();
        List<JsonNode> protectedInputs = new ArrayList<>();
        JsonNode memoryReminder = null;
        String previousSummary = null;
        for (int i = 1; i < cut; i++) {
            JsonNode item = messages.get(i);
            String role = item.path("role").asText("");
            String text = item.path("content").asText("");
            if ("user".equals(role) && text.contains("<context-compaction")) {
                previousSummary = text;
            } else if ("user".equals(role)
                    && (text.contains("<rukksh-memory>") || text.contains("<context-reminder"))) {
                // 记忆/动态提醒块不占用首条真实用户目标位
                memoryReminder = item;
            } else if ("user".equals(role)) {
                protectedInputs.add(item);
                oldSlice.add(item);
            } else {
                oldSlice.add(item);
            }
        }
        int summaryBudget = Math.max(400, tokenBudget / 3);
        String summaryBody = compactor != null
                ? compactor.compact(target, oldSlice, previousSummary, summaryBudget)
                : ContextCompactor.deterministicCompact(oldSlice, previousSummary, summaryBudget);
        String handoff = ContextCompactor.formatHandoff(summaryBody, oldSlice.size());

        ArrayNode kept = om.createArrayNode();
        kept.add(messages.get(0));
        // 合并前缀 user 块（初始目标 + 压缩交接 + 记忆提醒）为单条 user，避免产生 3-4 条连续 role="user" 破坏协议
        StringBuilder mergedPrefix = new StringBuilder();
        if (!protectedInputs.isEmpty()) {
            String firstText = protectedInputs.getFirst().path("content").asText("");
            if (!firstText.isBlank()) {
                mergedPrefix.append(firstText);
            }
        }
        if (memoryReminder != null) {
            String memText = memoryReminder.path("content").asText("");
            if (!memText.isBlank()) {
                if (!mergedPrefix.isEmpty()) mergedPrefix.append("\n\n");
                mergedPrefix.append(memText);
            }
        }
        if (!mergedPrefix.isEmpty()) mergedPrefix.append("\n\n");
        mergedPrefix.append(handoff);
        kept.addObject().put("role", "user").put("content", mergedPrefix.toString());
        for (int i = cut; i < messages.size(); i++) {
            kept.add(messages.get(i));
        }
        messages.removeAll();
        messages.addAll(kept);
        boolean overflow = CalibratedTokenEstimator.estimateRequest(provider, model, body) > tokenBudget;
        return new CompactionOutcome(true, overflow, oldSlice.size(), messages.size(), tokenBudget);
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
