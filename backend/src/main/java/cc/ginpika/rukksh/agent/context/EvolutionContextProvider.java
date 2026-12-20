package cc.ginpika.rukksh.agent.context;

import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryHandoffStore;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 认知演化与前瞻感知上下文提供者（Round 7 · {@code dynamicTail() = true}，零前缀缓存击穿）：
 * <ul>
 *   <li>按当前问题与工具触发线索动态召回 Agent 自身沉淀的程序性经验（核心原则 / 已验证打法 / 避坑反模式 / 协作直觉）；</li>
 *   <li>注入前瞻待办感知（收件箱内待接收的 {@code memory_handoff} 交接），让 Agent 具备跨会话/跨成员主动连续性；</li>
 *   <li>在心跳面附带近期未消化的摩擦信号摘要，驱动 Agent 自主反思与进化；</li>
 *   <li>严格遵守 {@code memoryOff}、{@code memoryProps.enabled} 与 {@code FICTION} 虚实防火墙。</li>
 * </ul>
 */
@Component
@Order(55)
public class EvolutionContextProvider implements ContextProvider {

    private static final int MAX_CHAT_LESSONS = 5;
    private static final int MAX_HEARTBEAT_LESSONS = 6;
    private static final int MAX_PENDING_HANDOFFS = 4;

    private final CognitiveEvolutionStore evolution;
    private final MemoryHandoffStore handoffs;
    private final ContextProps contextProps;
    private final MemoryProps memoryProps;

    @Autowired
    public EvolutionContextProvider(CognitiveEvolutionStore evolution,
                                    MemoryHandoffStore handoffs,
                                    ContextProps contextProps,
                                    MemoryProps memoryProps) {
        this.evolution = evolution;
        this.handoffs = handoffs;
        this.contextProps = contextProps;
        this.memoryProps = memoryProps;
    }

    @Override
    public boolean dynamicTail() {
        return true;
    }

    @Override
    public List<ContextFragment> fragments(ContextRequest req) {
        var refs = new java.util.ArrayList<ContextFragment.Ref>();
        String text = render(req,refs);
        if (text.isBlank()) {
            return List.of();
        }
        var reminder = ContextFragment.reminder(
                ContextFragment.Layer.EVIDENCE, "cognitive_evolution", ContextFragment.Trust.DATA, text);
        return List.of(new ContextFragment(reminder.layer(),reminder.source(),reminder.trust(),refs,reminder.messages()));
    }

    @Override
    public String systemSuffix(ContextRequest req) {
        return render(req,new java.util.ArrayList<>());
    }

    private String render(ContextRequest req, List<ContextFragment.Ref> refs) {
        if (req == null || req.memoryOff()
                || (contextProps != null && !contextProps.isInjectMemory())
                || (memoryProps != null && !memoryProps.isEnabled())) {
            return "";
        }
        if (req.surface() != ContextRequest.Surface.CHAT && req.surface() != ContextRequest.Surface.HEARTBEAT) {
            return "";
        }
        // 虚构/角色扮演场景严禁混入现实工作经验与真实摩擦信号
        if (req.identity() == MemoryIdentity.FICTION) {
            return "";
        }
        String agentId = (req.agentId() == null || req.agentId().isBlank())
                ? AgentDirectory.BUILTIN_ID : req.agentId();
        StringBuilder sb = new StringBuilder();

        if (evolution != null) {
            int limit = req.surface() == ContextRequest.Surface.HEARTBEAT ? MAX_HEARTBEAT_LESSONS : MAX_CHAT_LESSONS;
            List<CognitiveEvolutionStore.LessonRow> lessons = evolution.matchLessons(
                    agentId, req.projectId(), req.userQuery(), limit);
            if (!lessons.isEmpty()) {
                sb.append("【自我演化经验与直觉】以下为你在历史任务中沉淀的可验证经验（有效可复用，发现失效请用 reflect_and_learn(action=\"feedback\") 诚实修正）：");
                for (var l : lessons) {
                    refs.add(new ContextFragment.Ref("lesson","lesson:" + l.id()));
                    String statusTag = l.isCore() ? "核心原则" : l.isValidated() ? "已验证" : "待验证假设";
                    sb.append("\n- [lesson=").append(l.id())
                            .append(" · ").append(statusTag)
                            .append(" · ").append(kindLabel(l.kind()))
                            .append("] ").append(l.principle());
                    if (l.verificationHint() != null && !l.verificationHint().isBlank()) {
                        sb.append("（验证：").append(l.verificationHint()).append("）");
                    }
                }
            }
            if (req.surface() == ContextRequest.Surface.HEARTBEAT) {
                var signals = evolution.claimedSignals(agentId);
                if (!signals.isEmpty()) {
                    if (!sb.isEmpty()) sb.append("\n\n");
                    sb.append("【近期未消化的认知摩擦信号】以下为本次唤醒领取的未恢复工具失败记录（可在复盘后调用 reflect_and_learn 凝练避坑经验）：");
                    for (var s : signals) {
                        sb.append("\n- [").append(s.signalType());
                        if (s.subject() != null && !s.subject().isBlank()) {
                            sb.append(" · ").append(s.subject());
                        }
                        sb.append("] ").append(s.sessionId()==null ? s.detail() : "会话内工具执行失败，详情限原会话");
                    }
                }
            }
        }

        if (handoffs != null) {
            var pending = req.surface() == ContextRequest.Surface.HEARTBEAT
                    ? handoffs.forHeartbeat(agentId,true) : handoffs.pendingFor(agentId, req.projectId(), MAX_PENDING_HANDOFFS);
            if (!pending.isEmpty()) {
                if (!sb.isEmpty()) sb.append("\n\n");
                sb.append("【待处理交接提醒】收件箱中有 ").append(pending.size())
                        .append(" 条待接收交接（可用 manage_handoff 处理）：");
                for (var h : pending) {
                    sb.append("\n- handoff=").append(h.id()).append(" item=").append(h.itemId());
                    if (h.note() != null && !h.note().isBlank()) {
                        sb.append("：").append(h.note());
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String kindLabel(String kind) {
        return switch (kind == null ? "" : kind) {
            case CognitiveEvolutionStore.KIND_PLAYBOOK -> "打法手册";
            case CognitiveEvolutionStore.KIND_ANTI_PATTERN -> "避坑反模式";
            case CognitiveEvolutionStore.KIND_COMMUNICATION -> "协作直觉";
            case CognitiveEvolutionStore.KIND_SELF_INSIGHT -> "工作原则";
            default -> kind == null ? "经验" : kind;
        };
    }
}
