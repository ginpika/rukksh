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
    private static final int MAX_SUMMARY_TOKENS = 2400;
    private static final int MAX_CONSECUTIVE_COMPACTIONS = 2;
    private static final Pattern MEMORY = Pattern.compile("<rukksh-memory>.*?</rukksh-memory>", Pattern.DOTALL);
    private static final Pattern HANDOFF = Pattern.compile(
            "<context-compaction compacted_messages=\"\\d+\" trust=\"data\">\\n(.*?)\\n</context-compaction>",
            Pattern.DOTALL);

    /**
     * 每运行实例的窗口准入熔断器（对标 Claude Code MAX_CONSECUTIVE_AUTOCOMPACT_FAILURES）：
     * 防止上下文持续不收敛时每轮同步重复压缩，击穿 KV-Cache 并造成反复摘要退化。
     */
    public static final class WindowGuard {
        private int consecutiveCompactions;

        public CompactionOutcome admit(ObjectMapper om, ObjectNode body, int windowTokens,
                                       int reserveOutputTokens, ContextCompactor compactor, ModelTarget target) {
            if (windowTokens <= 0) {
                return CompactionOutcome.noop(body == null ? 0 : body.path("messages").size(), 0);
            }
            if (consecutiveCompactions >= MAX_CONSECUTIVE_COMPACTIONS) {
                int budget = effectiveBudget(body, windowTokens, reserveOutputTokens, target);
                String model = target != null ? target.model() : body.path("model").asText("");
                String provider = target != null ? TokenUsageService.providerOf(target.baseUrl()) : "";
                boolean stillOver = CalibratedTokenEstimator.estimateRequest(provider, model, body) > budget;
                if (!stillOver) {
                    consecutiveCompactions = 0;
                    return CompactionOutcome.noop(body.path("messages").size(), budget);
                }
                return new CompactionOutcome(false, true, 0, body.path("messages").size(), budget);
            }
            CompactionOutcome outcome = compactInPlace(om, body, windowTokens, reserveOutputTokens, compactor, target);
            if (outcome.compacted()) {
                consecutiveCompactions++;
            } else if (!outcome.overflow()) {
                consecutiveCompactions = 0;
            }
            return outcome;
        }
    }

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
        return compactInPlace(om, body, windowTokens, reserveOutputTokens, keepTailMessages, compactor, target, false);
    }

    /** 手动整理使用本地交接摘要，可在写入前计算收益，不触发额外模型调用。 */
    public static CompactionOutcome compactLocally(ObjectMapper om, ObjectNode body, int windowTokens, int keepTailMessages) {
        return compactInPlace(om, body, windowTokens, 0, keepTailMessages, null, null, true);
    }

    private static CompactionOutcome compactInPlace(ObjectMapper om, ObjectNode body, int windowTokens,
                                                    int reserveOutputTokens, int keepTailMessages,
                                                    ContextCompactor compactor, ModelTarget target, boolean force) {
        if (body == null || !(body.get("messages") instanceof ArrayNode messages)) {
            return CompactionOutcome.noop(0, 0);
        }
        int tokenBudget = effectiveBudget(body, windowTokens, reserveOutputTokens, target);
        String model = target != null ? target.model() : body.path("model").asText("");
        String provider = target != null ? TokenUsageService.providerOf(target.baseUrl()) : "";
        if (!force && CalibratedTokenEstimator.estimateRequest(provider, model, body) <= tokenBudget) {
            return CompactionOutcome.noop(messages.size(), tokenBudget);
        }
        int tail = Math.max(2, keepTailMessages);
        int cut = Math.max(2, messages.size() - tail);
        // 绝不从 tool 结果或紧跟其后的截图观察中间切开，保证 assistant(tool_calls) 与后续 tool + 截图成组保留或压缩
        while (cut > 2 && isToolContinuation(messages.get(cut))) {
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
        // 控制摘要预算上限（最多 2400 tokens），确保压缩后真正释放空间并形成滞回带，避免下轮立刻二次压缩
        int summaryBudget = Math.min(MAX_SUMMARY_TOKENS, Math.max(400, tokenBudget / 4));
        String summaryBody = compactor != null
                ? compactor.compact(target, oldSlice, parts.summary, summaryBudget)
                : ContextCompactor.deterministicCompact(oldSlice, parts.summary, summaryBudget);
        String handoff = ContextCompactor.formatHandoff(summaryBody, oldSlice.size());

        ArrayNode kept = om.createArrayNode();
        kept.add(messages.get(0));
        // Only the cleaned goal and previous handoff are inputs to the compactor. Reattach live reminders afterwards.
        List<String> additions = new ArrayList<>(parts.dynamicReminders);
        if (parts.memory != null) { additions.add(parts.memory); }
        additions.add(handoff);
        String suffix = String.join("\n\n", additions);
        ObjectNode prefix = firstUser == null ? om.createObjectNode().put("role", "user") : firstUser.deepCopy();
        appendText(prefix, suffix);
        // 若 messages[cut] 也是纯文本 user 消息，与 prefix 合并以保持严格 user/assistant 交替（兼容 DeepSeek/Qwen/OpenAI）
        int tailStart = cut;
        if (tailStart < messages.size() && "user".equals(messages.get(tailStart).path("role").asText())
                && messages.get(tailStart).path("content").isTextual()) {
            String nextUser = messages.get(tailStart).path("content").textValue();
            if (!nextUser.isBlank()) {
                appendText(prefix, nextUser);
            }
            tailStart++;
        }
        kept.add(prefix);
        for (int i = tailStart; i < messages.size(); i++) {
            kept.add(messages.get(i));
        }
        messages.removeAll();
        messages.addAll(kept);
        boolean overflow = CalibratedTokenEstimator.estimateRequest(provider, model, body) > tokenBudget;
        return new CompactionOutcome(true, overflow, oldSlice.size(), messages.size(), tokenBudget);
    }

    public static int effectiveBudget(ObjectNode body, int windowTokens, int reserveOutputTokens, ModelTarget target) {
        int requested = Math.max(body.path("max_tokens").asInt(0), body.path("max_completion_tokens").asInt(0));
        // 只有启发式预留可以按窗口折半。供应商实际会收到的 max_tokens / maxOutputTokens 不能折半或被最小输入预算抵消。
        if (target != null && target.apiFormat() == cc.ginpika.rukksh.config.ModelApiFormat.ANTHROPIC_MESSAGES) {
            requested = cc.ginpika.rukksh.ai.llm.AnthropicMessagesRequest.maxTokens(body, target.maxOutputTokens());
        } else if (target != null && target.apiFormat() == cc.ginpika.rukksh.config.ModelApiFormat.GOOGLE_AI) {
            Integer googleMax = cc.ginpika.rukksh.ai.llm.GoogleGenerateContentRequest.maxOutputTokens(
                    body, target.maxOutputTokens());
            if (googleMax != null) {
                requested = googleMax;
            }
        }
        int softReserve = Math.min(windowTokens / 2, Math.max(256, reserveOutputTokens));
        return (int) Math.max(0L, (long) windowTokens - Math.max(softReserve, requested) - SAFETY_TOKENS);
    }

    private static boolean isToolContinuation(JsonNode message) {
        if (message == null) return false;
        String role = message.path("role").asText("");
        if ("tool".equals(role)) return true;
        if ("user".equals(role) && message.path("content").isArray()) {
            String label = message.path("content").path(0).path("text").asText("");
            return label.startsWith("工具调用 ") && label.contains(" 返回的截图观察");
        }
        return false;
    }

    private static void appendText(ObjectNode message, String suffix) {
        if (suffix == null || suffix.isBlank()) return;
        if (message.get("content") instanceof ArrayNode content) {
            content.addObject().put("type", "text").put("text", suffix);
        } else {
            String existing = message.path("content").asText("");
            message.put("content", existing.isBlank() ? suffix : existing + "\n\n" + suffix);
        }
    }

    private static final class PrefixParts {
        private String memory;
        private final List<String> dynamicReminders = new ArrayList<>();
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
                if (!dynamicReminders.contains(goal)) {
                    dynamicReminders.add(goal);
                }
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
