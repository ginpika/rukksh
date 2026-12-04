package cc.ginpika.rukksh.ai.core.tool.chat;

import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.ToolRisk;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 剧情/任务可抛弃副本窗口工具（Scene Fork & Settle）：
 * 仅在创作/角色扮演项目或用户显式开启副本开关的会话中暴露给模型。
 * 允许模型在进入高字数低密度的战斗、日常或支线场景时主动 fork 一个独立窗口，
 * 并在结束时选择「结算合并回主线（仅保留精炼结果与状态变更）」或「直接丢弃」，保持主线上下文纯净且吃满 Prefix Cache。
 */
@Component
public class ManageSceneTool implements AiTool {

    public static final String NAME = "manage_scene";
    private static final List<String> ACTIONS = List.of("status", "fork", "settle");

    @Override public String name() { return NAME; }
    @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    @Override public ToolDomain domain() { return ToolDomain.GENERAL; }
    @Override public ToolRisk risk() { return ToolRisk.WRITE; }
    @Override public boolean agentsMayCall() { return false; }

    @Override
    public String description() {
        return "管理主线与可抛弃支线/副本窗口（适用于角色扮演的战斗、日常、独立支线等高字数场景）。"
                + "action=fork：从主线分叉出隔离副本窗口（自动带入主线当前摘要与最近若干轮只读背景），后续对话将在隔离窗口内展开、不污染主线；"
                + "action=settle：结束当前副本窗口并无损回到主线（mode=merge_summary 时将 outcome 精炼结算写回主线与图谱记忆；mode=discard 时彻底丢弃过程直接回到主线）；"
                + "action=status：查看当前是在主线还是在某个副本窗口中。";
    }

    @Override
    public String validate(JsonNode args) {
        if (args == null || !args.isObject() || !ACTIONS.contains(args.path("action").asText(""))) {
            return "action 必须为 status、fork 或 settle";
        }
        String action = args.path("action").asText("");
        if ("fork".equals(action) && args.path("name").asText("").isBlank()) {
            return "fork 必须提供支线/副本名称 name（如「城门遭遇战」「酒馆日常」）";
        }
        if ("settle".equals(action)) {
            String mode = args.path("mode").asText("merge_summary");
            if (!"merge_summary".equals(mode) && !"discard".equals(mode)) {
                return "settle 的 mode 必须为 merge_summary 或 discard";
            }
        }
        return null;
    }

    @Override
    public ObjectNode parameters(ObjectMapper om) {
        ObjectNode schema = om.createObjectNode().put("type", "object").put("additionalProperties", false);
        ObjectNode props = schema.putObject("properties");
        var actions = props.putObject("action").put("type", "string").putArray("enum");
        ACTIONS.forEach(actions::add);
        props.putObject("name").put("type", "string").put("description", "fork 必填：副本窗口名称（如「城门遭遇战」「日常闲聊」）");
        props.putObject("role_prompt").put("type", "string").put("description", "fork 可选：副本内的临时角色/叙事风格提示");
        props.putObject("constraints").put("type", "string").put("description", "fork 可选：副本内的临时约束（如战斗规则/场景设定）");
        props.putObject("inherit_turns").put("type", "integer").put("minimum", 0).put("maximum", 12)
                .put("description", "fork 可选：从主线只读带入的最近轮数（默认 4）");
        props.putObject("mode").put("type", "string").put("description", "settle 选项：merge_summary（提炼结算回主线，默认）或 discard（直接丢弃）")
                .putArray("enum").add("merge_summary").add("discard");
        props.putObject("outcome").put("type", "string")
                .put("description", "settle(mode=merge_summary) 时建议填写的 2-6 句精炼剧情结算（结果、伤势、物品、关系变化等）；留空则由系统自动浓缩");
        schema.putArray("required").add("action");
        return schema;
    }
}
