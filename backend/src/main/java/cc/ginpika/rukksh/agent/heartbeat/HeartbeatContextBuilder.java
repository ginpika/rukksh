package cc.ginpika.rukksh.agent.heartbeat;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.heartbeat.store.PlanStore;
import org.springframework.stereotype.Component;

/**
 * 把「提示词正文 + 本轮交代」当场组装成一条完整的 LLM 上下文。
 *
 * <p>两类调用方共用这一条组装路径：某 Agent 的心跳主会话（{@link #build(String, String)}，只有正文）
 * 与它的常驻职责（{@link #build(PlanStore.PlanRow, String)}，另有角色与「这次做什么」的 input）。
 *
 * <p>「注入器」退役后，这里只剩正文：素材不再声明式注入，需要什么由模型在执行时自己调工具现取
 * （everything in tools &amp; bash）。组装仍交给上下文平面（{@link ContextBuilder}）的
 * {@link ContextRequest.Surface#HEARTBEAT} 面——该面只挂记忆注入（memory-v6 §8.5：读该 Agent
 * 自己的私有记忆 + 绑定项目），于是正文之后即 system。
 *
 * <p>子代理不走这里：它没有正文与交代之外的东西（见 {@code SubagentService}），system 是固定的内置人格。
 */
@Component
public class HeartbeatContextBuilder {

    /** 组装结果：messages 数组 + 其序列化文本（落库用） */
    public record Built(ArrayNode messages, String json) {
    }

    private final ContextBuilder context;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.agent.member.AgentPromptService agentPrompts;

    public HeartbeatContextBuilder(ContextBuilder context) {
        this.context = context;
    }

    /**
     * 组装某 Agent 心跳主会话的上下文：它只有一份正文——正文即它的全部人格与职责，恒为 system，
     * 没有「本次交代」这一层（每拍要做什么由它自己看着名册决定）。
     *
     * <p>{@code agentId} 写进 {@link ContextRequest}：记忆注入按 memory-v6 §8.5 的心跳链路读
     * **该 Agent 自己的私有记忆（L2）**，而不是前台会话的临时记忆。
     */
    public Built build(String content, String agentId) {
        return built("system", (content == null ? "" : content)
                + "\n巡检无事可做时请单独调用 finish_turn(action=no_action) 结束，优先于旧版文字约定。", null, agentId);
    }

    /**
     * 组装一份职责执行的全部 messages。
     *
     * <p>职责自己的 role 决定正文落在哪条消息（system / user）；它的 input 作为「本次的具体交代」
     * 追加在后——正文管「你是谁、怎么做事」，input 管「这一轮做什么」。
     */
    public Built build(PlanStore.PlanRow plan, String agentId) {
        return built(plan.role(), plan.content(), plan.input(), agentId);
    }

    /** role=user 时正文作一条 user 消息；否则作 system 基底。input 非空时另追加一条 user 消息 */
    private Built built(String role, String content, String input, String agentId) {
        String body0 = content == null ? "" : content;
        boolean userRole = "user".equalsIgnoreCase(role);
        String systemBase = "";
        if (!userRole) {
            String persona = personaPrefix(agentId);
            systemBase = persona.isBlank() ? body0
                    : (body0.isBlank() ? persona : persona + "\n\n---\n\n" + body0);
        }
        /* 相关性查询 = 本轮交代（有的话），否则用正文开头：记忆注入据此召回（memory-v6 §8.5）。
           没有查询时快照只注入「恒定注入集」（全局规则 / 画像 / pinned） */
        String query = input != null && !input.isBlank() ? input
                : body0.substring(0, Math.min(body0.length(), 400));
        ObjectNode body = context.build(new ContextRequest(null, systemBase, null,
                agentId, null, null, false, query, 0, null,
                ContextRequest.Surface.HEARTBEAT, cc.ginpika.rukksh.ai.core.MemoryIdentity.REAL));
        ArrayNode messages = (ArrayNode) body.get("messages");
        if (userRole && !body0.isBlank()) {
            messages.addObject().put("role", "user").put("content", body0);
        }
        if (input != null && !input.isBlank()) {
            messages.addObject().put("role", "user").put("content", input);
        }
        /* Anthropic Messages 协议要求至少有一条非 system 对话消息；记忆 <context-reminder> 是背景资料，
           不能替代心跳主会话的显式触发指令，否则开启默认记忆注入时触发词会被误吞。 */
        boolean hasTaskMessage = (userRole && !body0.isBlank()) || (input != null && !input.isBlank());
        if (!hasTaskMessage) {
            messages.addObject().put("role", "user")
                    .put("content", "开始本轮心跳巡检：请根据当前职责与状态判断是否需要采取行动。");
        }
        return new Built(messages, messages.toString());
    }

    /** 注入该 Agent 自身的核心人格基底，让后台心跳以「自己」而非匿名冷调度器的身份思考与复盘。 */
    private String personaPrefix(String agentId) {
        if (agentPrompts == null || agentId == null || agentId.isBlank()) {
            return "";
        }
        try {
            String sys = cc.ginpika.rukksh.agent.member.AgentDirectory.isBuiltin(agentId)
                    ? agentPrompts.builtinSystem(null)
                    : agentPrompts.system(agentId);
            return sys == null ? "" : sys.strip();
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}
