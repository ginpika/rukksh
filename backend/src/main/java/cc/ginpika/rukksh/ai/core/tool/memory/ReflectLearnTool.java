package cc.ginpika.rukksh.ai.core.tool.memory;

import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.ToolRisk;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 元认知自我演化工具（{@code reflect_and_learn}）：让 Agent 从真实成败、工具报错和用户纠偏中凝练、
 * 验真或淘汰程序性经验与工作原则，形成持续越用越聪明的闭环进化。
 */
@Component
public class ReflectLearnTool implements AiTool {

    public static final String NAME = "reflect_and_learn";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "元认知反思与自我进化：记录或复盘你在真实任务中总结出的可复验经验（打法手册 playbook、避坑反模式 anti_pattern、"
                + "协作直觉 communication、自我工作原则 self_insight），对既有经验给出 helped/harmed 应用反馈供用户审阅，单个任务只记一次，不能自行晋升，"
                + "或查看尚未恢复的工具失败。新经验默认作为待验证假设（hypothesis）沉淀，严禁将虚构剧情写入现实经验。";
    }

    @Override
    public Set<ToolSurface> surfaces() {
        return Set.of(ToolSurface.CHAT, ToolSurface.HEARTBEAT);
    }

    @Override
    public ToolDomain domain() {
        return ToolDomain.MEMORY;
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.WRITE;
    }

    @Override
    public boolean writes() {
        return true;
    }

    @Override
    public ObjectNode parameters(ObjectMapper om) {
        ObjectNode params = om.createObjectNode().put("type", "object");
        ObjectNode props = params.putObject("properties");
        props.putObject("action").put("type", "string")
                .put("description", "动作：record_lesson=记录一条新经验；feedback=对已有经验回填实证成败；list_lessons=查看我的活跃经验；list_signals=查看近期未消化的摩擦信号")
                .putArray("enum").add("record_lesson").add("feedback").add("list_lessons").add("list_signals");
        props.putObject("kind").put("type", "string")
                .put("description", "仅 record_lesson：playbook(有效打法) | anti_pattern(避坑反模式) | communication(与用户协作直觉) | self_insight(自我工作原则)")
                .putArray("enum").add("playbook").add("anti_pattern").add("communication").add("self_insight");
        props.putObject("trigger_hint").put("type", "string")
                .put("description", "仅 record_lesson：触发该经验的场景关键词/工具名/问题信号（用逗号分隔）");
        props.putObject("principle").put("type", "string")
                .put("description", "仅 record_lesson：一句清晰、可执行、可证伪的经验原则");
        props.putObject("verification_hint").put("type", "string")
                .put("description", "可选（record_lesson）：下次如何检验这条经验是否真的有效");
        props.putObject("lesson_id").put("type", "integer")
                .put("description", "仅 feedback：被检验的经验 ID");
        props.putObject("outcome").put("type", "string")
                .put("description", "仅 feedback：helped=这次应用有效；harmed=这次应用误导或失效")
                .putArray("enum").add("helped").add("harmed");
        props.putObject("limit").put("type", "integer")
                .put("description", "list_lessons / list_signals 返回条数，默认 10");
        params.putArray("required").add("action");
        return params;
    }
}
