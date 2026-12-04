package cc.ginpika.rukksh.agent.group;

import cc.ginpika.rukksh.agent.group.GroupSessionStore.GroupMessageRow;
import cc.ginpika.rukksh.agent.member.AgentStore.AgentRow;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.config.ModelTarget;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Grok 风格轻量化群聊发言权调度器（无状态机膨胀、无话题锁）：
 * <ol>
 *   <li>显式 {@code @成员名} 永远最高优先级——支持中文与英文名，按名字最长优先匹配防前缀误伤；</li>
 *   <li>无显式点名时按群聊策略（{@code auto} / {@code all} / {@code round_robin} / {@code mention}）调度：
 *       {@code auto} 使用一次极短的 JSON 路由调用从名册中挑出 1–2 位最相关成员（模型不可用时自动退回角色/关键词匹配）；</li>
 *   <li>成员发言后若显式 {@code @另一成员}，在 {@code maxHops} 护栏内自动接力，否则自然把话筒还给用户；</li>
 *   <li>任何被点到但认为无增量信息的成员可输出 {@code [PASS]} 静默让过，不污染共享时间线。</li>
 * </ol>
 */
@Component
public class GroupFloorScheduler {

    private static final Logger log = LoggerFactory.getLogger(GroupFloorScheduler.class);
    public static final int DEFAULT_MAX_HOPS = 4;
    public static final int MAX_HOPS_CEILING = 8;
    private static final int AUTO_MAX_SPEAKERS = 2;

    private static final Pattern PASS_PATTERN = Pattern.compile(
            "^(?:\\[PASS]|【PASS】|\\(PASS\\)|PASS)(?:[\\s。.!！:：\\-—].*)?$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final String ROUTER_SYSTEM = """
            你是多智能体群聊的轻量化发言调度器。
            根据群成员名册（id、名字、角色、简介）与最近对话，选出最适合回应用户最新一条消息的 1 到 2 位成员。
            硬性规则：
            1. 仅输出合法 JSON：{"speakers":["<agent_id>",...],"reason":"简短理由"}
            2. speakers 必须从给定的成员 id 中选择，按发言先后排序，最多 2 位；若问题很直接、1 位最合适就只选 1 位。
            3. 不要输出任何 JSON 之外的解释或 Markdown 代码块。
            """;

    private final ObjectMapper om;

    public GroupFloorScheduler(ObjectMapper om) {
        this.om = om;
    }

    /**
     * 解析文本中显式 {@code @成员名}（支持 {@code @} 与全角 {@code ＠}），按出现顺序去重返回成员列表。
     * 按成员名字长度降序扫描，避免 {@code @AI} 误吞 {@code @AI研究员}。
     */
    public List<AgentRow> parseMentions(String text, List<AgentRow> members, String excludePeerId) {
        if (text == null || text.isBlank() || members == null || members.isEmpty()) {
            return List.of();
        }
        String normalized = text.replace('＠', '@');
        String lower = normalized.toLowerCase(Locale.ROOT);
        List<AgentRow> byLengthDesc = members.stream()
                .filter(m -> m.name() != null && !m.name().isBlank())
                .filter(m -> excludePeerId == null || !excludePeerId.equals(m.id()))
                .sorted(Comparator.comparingInt((AgentRow m) -> m.name().length()).reversed())
                .toList();

        record Hit(int pos, AgentRow member) {}
        List<Hit> hits = new ArrayList<>();
        int idx = 0;
        while (idx < lower.length()) {
            int at = lower.indexOf('@', idx);
            if (at < 0) {
                break;
            }
            AgentRow matched = null;
            for (AgentRow candidate : byLengthDesc) {
                String nameLower = candidate.name().toLowerCase(Locale.ROOT);
                if (lower.startsWith(nameLower, at + 1)) {
                    int end = at + 1 + nameLower.length();
                    // 英文名后面紧跟字母/数字时不算完整命中（如 @Max 不误匹配 @Maximum）
                    if (end < lower.length() && isAsciiWord(nameLower.charAt(nameLower.length() - 1))
                            && isAsciiWord(lower.charAt(end))) {
                        continue;
                    }
                    matched = candidate;
                    idx = end;
                    break;
                }
            }
            if (matched != null) {
                hits.add(new Hit(at, matched));
            } else {
                idx = at + 1;
            }
        }
        if (hits.isEmpty()) {
            return List.of();
        }
        hits.sort(Comparator.comparingInt(Hit::pos));
        Set<String> seen = new LinkedHashSet<>();
        List<AgentRow> ordered = new ArrayList<>();
        for (Hit hit : hits) {
            if (seen.add(hit.member().id())) {
                ordered.add(hit.member());
            }
        }
        return ordered;
    }

    /**
     * 用户发完一条消息后，决定本轮初始发言队列。
     */
    public List<AgentRow> selectInitialSpeakers(String routingMode, String userInput, List<AgentRow> members,
                                                List<GroupMessageRow> recentMessages,
                                                ModelTarget routerTarget, OpenAiChatClient client) {
        if (members == null || members.isEmpty()) {
            return List.of();
        }
        // 1. 显式 @提及永远优先
        List<AgentRow> mentioned = parseMentions(userInput, members, null);
        if (!mentioned.isEmpty()) {
            return mentioned;
        }
        if (members.size() == 1) {
            return List.of(members.getFirst());
        }
        String mode = GroupSessionStore.normalizeRouting(routingMode);
        return switch (mode) {
            case "all" -> List.copyOf(members);
            case "mention" -> List.of(members.getFirst());
            case "round_robin" -> List.of(nextRoundRobin(members, recentMessages));
            default -> selectAutoSpeakers(userInput, members, recentMessages, routerTarget, client);
        };
    }

    /**
     * 某位成员发言结束后，判断是否通过显式 {@code @成员名} 把话筒接力给另一位成员。
     */
    public Optional<AgentRow> selectNextHandoff(String lastSpeakerId, String replyText, List<AgentRow> members,
                                                Map<String, Integer> speakCounts, int hopsSoFar, int maxHops) {
        if (hopsSoFar >= maxHops || replyText == null || replyText.isBlank()) {
            return Optional.empty();
        }
        List<AgentRow> mentioned = parseMentions(replyText, members, lastSpeakerId);
        for (AgentRow candidate : mentioned) {
            // 同一轮内单成员最多被接力 2 次，防止两个成员互相 @ 死循环
            int spoken = speakCounts.getOrDefault(candidate.id(), 0);
            if (spoken < 2) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /** 检测成员是否主动选择静默让过（[PASS]）。 */
    public static boolean isPass(String replyText) {
        if (replyText == null || replyText.isBlank()) {
            return true;
        }
        String trimmed = replyText.strip();
        return trimmed.length() <= 40 && PASS_PATTERN.matcher(trimmed).matches();
    }

    public static int clampMaxHops(Integer requested) {
        if (requested == null || requested <= 0) {
            return DEFAULT_MAX_HOPS;
        }
        return Math.min(requested, MAX_HOPS_CEILING);
    }

    private List<AgentRow> selectAutoSpeakers(String userInput, List<AgentRow> members,
                                              List<GroupMessageRow> recentMessages,
                                              ModelTarget routerTarget, OpenAiChatClient client) {
        if (client != null && routerTarget != null && routerTarget.configured()) {
            List<AgentRow> routed = routeWithLlm(userInput, members, recentMessages, routerTarget, client);
            if (!routed.isEmpty()) {
                return routed;
            }
        }
        return deterministicFallback(userInput, members, recentMessages);
    }

    private List<AgentRow> routeWithLlm(String userInput, List<AgentRow> members,
                                        List<GroupMessageRow> recentMessages,
                                        ModelTarget routerTarget, OpenAiChatClient client) {
        try {
            StringBuilder prompt = new StringBuilder();
            prompt.append("【群成员名册】\n");
            for (AgentRow m : members) {
                prompt.append("- id: ").append(m.id())
                        .append(" | 名字: ").append(m.name());
                if (m.role() != null && !m.role().isBlank()) {
                    prompt.append(" | 角色: ").append(m.role());
                }
                if (m.note() != null && !m.note().isBlank()) {
                    String note = m.note().length() > 120 ? m.note().substring(0, 120) + "…" : m.note();
                    prompt.append(" | 简介: ").append(note);
                }
                prompt.append('\n');
            }
            if (recentMessages != null && !recentMessages.isEmpty()) {
                prompt.append("\n【最近几条消息】\n");
                int from = Math.max(0, recentMessages.size() - 4);
                for (int i = from; i < recentMessages.size(); i++) {
                    GroupMessageRow msg = recentMessages.get(i);
                    String who = "user".equals(msg.role()) ? "用户"
                            : (msg.peerName() != null ? msg.peerName() : "成员");
                    String body = msg.content() == null ? "" : msg.content();
                    if (body.length() > 160) {
                        body = body.substring(0, 160) + "…";
                    }
                    prompt.append('[').append(who).append("] ").append(body).append('\n');
                }
            }
            prompt.append("\n【用户最新消息】\n").append(userInput);

            String raw = client.chat(routerTarget, List.of(
                    new OpenAiChatClient.ChatMessage("system", ROUTER_SYSTEM),
                    new OpenAiChatClient.ChatMessage("user", prompt.toString())),
                    "group_router").content();
            if (raw == null || raw.isBlank()) {
                return List.of();
            }
            String json = extractJsonObject(raw);
            JsonNode tree = om.readTree(json);
            JsonNode speakersNode = tree.path("speakers");
            if (!speakersNode.isArray() || speakersNode.isEmpty()) {
                return List.of();
            }
            List<AgentRow> picked = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (JsonNode item : speakersNode) {
                if (picked.size() >= AUTO_MAX_SPEAKERS) {
                    break;
                }
                String token = item.asText("").strip();
                if (token.isEmpty()) {
                    continue;
                }
                members.stream()
                        .filter(m -> m.id().equals(token) || m.name().equalsIgnoreCase(token))
                        .findFirst()
                        .ifPresent(m -> {
                            if (seen.add(m.id())) {
                                picked.add(m);
                            }
                        });
            }
            return picked;
        } catch (Exception e) {
            log.debug("群聊 LLM 发言路由回退到确定性策略：{}", e.getMessage());
            return List.of();
        }
    }

    /** 确定性回退：优先匹配输入中提及的成员名/角色关键词，否则轮询下一位。 */
    private List<AgentRow> deterministicFallback(String userInput, List<AgentRow> members,
                                                 List<GroupMessageRow> recentMessages) {
        String lower = userInput == null ? "" : userInput.toLowerCase(Locale.ROOT);
        List<AgentRow> matched = new ArrayList<>();
        for (AgentRow m : members) {
            boolean hitName = m.name() != null && !m.name().isBlank()
                    && lower.contains(m.name().toLowerCase(Locale.ROOT));
            boolean hitRole = m.role() != null && m.role().length() >= 2
                    && lower.contains(m.role().toLowerCase(Locale.ROOT));
            if (hitName || hitRole) {
                matched.add(m);
                if (matched.size() >= AUTO_MAX_SPEAKERS) {
                    break;
                }
            }
        }
        if (!matched.isEmpty()) {
            return matched;
        }
        return List.of(nextRoundRobin(members, recentMessages));
    }

    private static AgentRow nextRoundRobin(List<AgentRow> members, List<GroupMessageRow> recentMessages) {
        if (recentMessages != null) {
            for (int i = recentMessages.size() - 1; i >= 0; i--) {
                String pid = recentMessages.get(i).peerId();
                if (pid != null && !pid.isBlank()) {
                    for (int j = 0; j < members.size(); j++) {
                        if (members.get(j).id().equals(pid)) {
                            return members.get((j + 1) % members.size());
                        }
                    }
                    break;
                }
            }
        }
        return members.getFirst();
    }

    private static String extractJsonObject(String raw) {
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return raw.substring(start, end + 1);
        }
        return raw.strip();
    }

    private static boolean isAsciiWord(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }
}
