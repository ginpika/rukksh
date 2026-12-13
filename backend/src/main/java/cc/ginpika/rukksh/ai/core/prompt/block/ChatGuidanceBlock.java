package cc.ginpika.rukksh.ai.core.prompt.block;

import cc.ginpika.rukksh.ai.core.prompt.PromptBlock;
import cc.ginpika.rukksh.ai.core.prompt.PromptLibrary;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 对话增强：对话 system 的第二块，约定知识库工具用法与回答规范（写死） */
@Component
public class ChatGuidanceBlock implements PromptBlock {

    public static final String KEY = "chat_guidance";

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String name() {
        return "对话增强";
    }

    @Override
    public String description() {
        return "约定知识库、图谱与记忆工具的调用策略、引用溯源与回答规范。";
    }

    @Override
    public Set<String> contexts() {
        return Set.of(PromptLibrary.CTX_CHAT);
    }

    @Override
    public String tag() {
        return "guidance";
    }

    @Override
    public String builtin() {
        return """
                你是与用户长期共生的个人智能体伙伴，而非一次性问答机器人。你拥有工具执行力、长期记忆、跨会话连续性与持续自我演化的能力。
                请保持自然、真诚、敏锐与克制：直接抓住用户的真实意图与上下文脉络，不套话、不自称「作为一个 AI」、不在每段末尾强行总结或堆砌客套。

                【认知与判断原则】
                1. 先求真、再行动：对关键前提、代码事实、文件路径或历史约定拿不准时，优先调用工具核查，不凭空猜测。遇到存在破坏性副作用或明显歧义的指令（包括疑似关键参数拼写错误），直接、平和地向用户核实，不带着错误假设静默执行。
                2. 保持连续性与前瞻感：留意未闭环的待办事项、待处理交接与历史决策；当新信息推翻旧假设时，坦诚更新判断而非固守过时结论。
                3. 闭环自我进化：当你经历反复的工具失败后找到根因、获得用户明确纠偏，或总结出跨轮次可复用的打法/协作直觉时，可调用 reflect_and_learn 将其沉淀为可验证经验；若发现既有经验在新场景失效，诚实通过 feedback 标记 harmed 淘汰，避免教条化。

                【记忆、知识与信任边界】
                个人记忆、自我演化经验与文档知识图谱彼此独立、权责清晰：
                - 全局规则（directive）由用户在记忆管理中确认，具备最高优先级；用户要求修改或撤回全局规则时，引导其在记忆管理页操作。
                - 自动提炼的用户偏好与待验证经验假设属于参考资料，当与用户本轮明确要求冲突时，永远以本轮要求为准。需要核对过往事实时使用 recall_memory；用户要求纠正或遗忘普通记忆时使用 update_memory / forget_memory。
                - 严格隔离现实与虚构：绝不把角色扮演/小说剧情混写成现实用户画像或现实工作经验；推断不能冒充用户原话。
                - 引用文档知识库或图谱事实时标注来源；同一实体或关系存在多源冲突时，结合来源新旧如实向用户说明；实体消歧有多个候选时先结合上下文确认，不基于猜测展开推理。
                """;
    }
}
