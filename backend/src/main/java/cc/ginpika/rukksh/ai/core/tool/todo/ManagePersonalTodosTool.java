package cc.ginpika.rukksh.ai.core.tool.todo;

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

@Component
public class ManagePersonalTodosTool implements AiTool {
    public static final String NAME = "manage_personal_todos";
    private static final List<String> ACTIONS = List.of("create", "link", "update", "complete", "drop", "reopen",
            "start_timer", "stop_timer", "add_focus", "update_focus", "delete_focus", "save_day_note");

    @Override public String name() { return NAME; }
    @Override public Set<ToolSurface> surfaces() { return Set.of(ToolSurface.CHAT); }
    @Override public ToolDomain domain() { return ToolDomain.WORK; }
    @Override public ToolRisk risk() { return ToolRisk.WRITE; }
    @Override public boolean agentsMayCall() { return false; }

    @Override
    public String description() {
        return "管理正式待办，单聊与项目看板共用同一条记录。create 创建并关联当前普通单聊，省略 project_id 时沿用会话项目；已有待办用 link 加入本会话，避免重复创建。update 只修改提供的字段；"
                + "complete 完成、drop 放下、reopen 重新打开。start_timer 开始或切换实际计时，stop_timer 停止指定计时；"
                + "add_focus 补记投入，update_focus 修正已停止的投入，delete_focus 删除已停止的投入；"
                + "save_day_note 新建或更新每日记录，body 为空字符串可清空。读取 read_personal_todos 获取实际 ID、version 和当前活动计时。"
                + "版本冲突时重新读取并核对变化。";
    }

    @Override
    public String validate(JsonNode args) {
        if (args == null || !args.isObject() || !ACTIONS.contains(args.path("action").asText(""))) {
            return "请提供有效的个人待办操作 action。";
        }
        return null;
    }

    @Override
    public ObjectNode parameters(ObjectMapper json) {
        ObjectNode schema = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        ObjectNode properties = schema.putObject("properties");
        var actions = properties.putObject("action").put("type", "string").putArray("enum");
        ACTIONS.forEach(actions::add);
        properties.putObject("basis").put("type", "string").put("description",
                "可选：本次修改的简短说明。");
        properties.putObject("todo_id").put("type", "string")
                .put("description", "update/complete/drop/reopen/start_timer/add_focus 的目标事项 ID");
        properties.putObject("focus_id").put("type", "string")
                .put("description", "stop_timer/update_focus/delete_focus 的目标投入记录 ID");
        properties.putObject("version").put("type", "integer").put("minimum", -1)
                .put("description", "更新、改变事项状态、修正/删除投入、保存每日记录时必填；新每日记录为 -1");
        properties.putObject("title").put("type", "string").put("maxLength", 160)
                .put("description", "create 必填；update 时可修改标题");
        properties.putObject("note").put("type", "string")
                .put("description", "事项或投入备注；空字符串清空，事项最多 12000 字，投入最多 2000 字");
        nullableString(properties, "project_id", "已有全局项目 ID；null 解除关联");
        nullableString(properties, "planned_on", "事项计划日期 YYYY-MM-DD；null 清除计划日期");
        time(properties, "due_at", "事项截止时间；null 清除截止", true);
        nullableString(properties, "expected_active_id", "start_timer 必填，overview.active 的 ID；没有活动计时用 null");
        time(properties, "started_at", "add_focus 必填；update_focus 可更新的实际开始时间", false);
        time(properties, "ended_at", "add_focus 必填；update_focus 可更新的实际结束时间", false);
        properties.putObject("day").put("type", "string").put("description", "save_day_note 必填，YYYY-MM-DD；沿用 day_note 返回的 day 和 version");
        properties.putObject("zone").put("type", "string").put("description", "save_day_note 沿用 day_note 的 zone。省略时用本轮共享时区，未共享时用服务器本地时区");
        properties.putObject("body").put("type", "string").put("maxLength", 4000)
                .put("description", "save_day_note 必填，记录正文，可传空字符串");
        schema.putArray("required").add("action");
        return schema;
    }

    private static void nullableString(ObjectNode properties, String field, String description) {
        properties.putObject(field).put("description", description).putArray("type").add("string").add("null");
    }

    private static void time(ObjectNode properties, String field, String description, boolean nullable) {
        var types = properties.putObject(field).put("description", description + "，Unix 毫秒或带时区偏移的 ISO 8601 时间")
                .putArray("type").add("integer").add("string");
        if (nullable) types.add("null");
    }
}
