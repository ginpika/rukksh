package cc.ginpika.rukksh.agent.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Set;

/** Per-run control channel. Natural-language output never changes the disposition. */
public final class TurnControl {
    public enum Mode { GROUP, HEARTBEAT }
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String NAME = "finish_turn";
    private final Mode mode;
    private final Set<String> peers;
    private String recipient;
    private String answer;
    private boolean silent;

    public TurnControl(Mode mode, Set<String> peers) {
        this.mode = mode;
        this.peers = Set.copyOf(peers);
    }

    public static void addSchema(ArrayNode tools, Mode mode) {
        var fn = tools.addObject().put("type","function").putObject("function").put("name",NAME);
        fn.put("description", mode == Mode.GROUP
                ? "仅单独调用。无增量时 pass，指定其他成员接力时 handoff，须附 member_id 和本次发言 message。普通发言直接回复。"
                : "巡检确认无需行动时单独调用 no_action 结束。已有行动或需报告发现时直接回复。");
        var args = fn.putObject("parameters").put("type","object").put("additionalProperties",false);
        var fields = args.putObject("properties");
        var actions = fields.putObject("action").put("type","string").putArray("enum");
        if (mode == Mode.GROUP) {
            actions.add("pass").add("handoff");
            fields.putObject("member_id").put("type","string");
            fields.putObject("message").put("type","string");
        } else actions.add("no_action");
        args.putArray("required").add("action");
    }

    public boolean silent() { return silent; }
    public String recipient() { return recipient; }
    String answer() { return answer; }

    static boolean handles(JsonNode call) {
        return NAME.equals(call.path("function").path("name").asText());
    }

    List<String> accept(List<JsonNode> calls) {
        if (calls.size()!=1) return java.util.Collections.nCopies(calls.size(), "finish_turn 必须单独调用，本批未执行");
        try {
            JsonNode args = JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(calls.getFirst().path("function").path("arguments").asText());
            if (args==null || !args.isObject()) return List.of("finish_turn 参数必须是对象");
            String action = args.path("action").asText();
            if (args.size()==1 && action.equals(mode==Mode.GROUP ? "pass" : "no_action")) {
                silent = true;
                answer = mode==Mode.GROUP ? "" : "本轮无需动作";
            } else if (mode==Mode.GROUP && action.equals("handoff") && args.size()==3
                    && args.path("member_id").isTextual() && peers.contains(args.path("member_id").asText())
                    && args.path("message").isTextual() && !args.path("message").asText().isBlank()) {
                recipient = args.path("member_id").asText();
                answer = args.path("message").asText();
            }
        } catch (java.io.IOException invalid) {
            return List.of("finish_turn 参数不是有效 JSON");
        }
        return List.of(answer==null ? "操作无效，请检查成员和参数" : "{\"status\":\"done\"}");
    }
}
