package cc.ginpika.rukksh.agent.context;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.knowledge.recall.RagRecallRecorder;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemorySnapshot;
import cc.ginpika.rukksh.ai.memory.MemorySnapshotBuilder;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 上下文源 · 记忆（记忆 v6）：每轮进模型前，按本次输入在**当前作用域内**构建一份只读
 * {@link MemorySnapshot} 注入 system，让模型默认就知道「用户是谁、在哪个项目、答应过什么、我的经验」。
 *
 * <p><b>v6 变化</b>（memory-v6 §4.3 / §8.5）：
 * <ul>
 *   <li>不再自己算预算，改为 {@link MemorySnapshotBuilder} 构建快照（受保护条目豁免预算、
 *       落 {@code memory_snapshot} 可回放）；</li>
 *   <li>服务面从「只有前台」扩到 <b>CHAT / SUBAGENT / HEARTBEAT</b>：子代理读派发方作用域 + 本会话，
 *       心跳读该 Agent 自己的 L2 + 绑定项目（修 D6）；</li>
 *   <li>作用域优先取执行入口圈定的 {@link MemoryScopeCtx}（带 turnId 与身份），
 *       缺省再退回 {@link ContextRequest} 的字段；</li>
 *   <li>创作身份（FICTION）下注入真实画像时**显式标注**，避免剧情设定与用户现实混淆（§11）。</li>
 * </ul>
 *
 * <p>默认<b>开</b>：关时直接返回空串；召回失败吞掉降级为「本轮不注入」，不因记忆服务抖动打断对话。
 */
@Component
@Order(-5)
public class MemoryProvider implements ContextProvider {
    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.core.MemoryAccess access;

    private static final Logger log = LoggerFactory.getLogger(MemoryProvider.class);

    private final MemorySnapshotBuilder snapshots;
    private final ContextProps props;
    private final MemoryProps memoryProps;
    /** RAG 召回留痕：把每轮自动注入的记忆召回也记一行（memory 通道），供「RAG 召回」页回看 */
    private final RagRecallRecorder ragRecalls;

    public MemoryProvider(MemorySnapshotBuilder snapshots, ContextProps props, MemoryProps memoryProps,
                          RagRecallRecorder ragRecalls) {
        this.snapshots = snapshots;
        this.props = props;
        this.memoryProps = memoryProps;
        this.ragRecalls = ragRecalls;
    }

    @Override
    public boolean dynamicTail() {
        return true;
    }

    /**
     * Memory v7 Prefix-Stable 双层注入：
     * 1) 用户确认的全局指令 → Layer.TASK + Trust.AUTHORITATIVE_STATE；
     * 2) 其余动态召回记忆/画像/工作集/项目摘录 → Layer.EVIDENCE + Trust.DATA（尾部提醒资料，不污染静态 system 前缀）。
     */
    @Override
    public List<ContextFragment> fragments(ContextRequest req) {
        MemorySurface surface = surfaceOf(req.surface());
        if (surface == null || req.memoryOff() || (access != null && !access.allowed(execOf(req, surface))) || !props.isInjectMemory() || !memoryProps.isEnabled()) {
            return List.of();
        }
        String query = req.userQuery();
        MemoryExec exec = execOf(req, surface);
        MemorySnapshot snapshot;
        try {
            snapshot = req.preview()
                    ? snapshots.build(exec, query, exec.turnId(), true)
                    : snapshots.build(exec, query, exec.turnId());
        } catch (RuntimeException e) {
            log.warn("记忆注入失败（本轮不注入）：{}", e.getMessage());
            return List.of();
        }
        if (snapshot.items().isEmpty() && snapshot.work().isEmpty() && snapshot.progress().isEmpty()) {
            return List.of();
        }
        int maxChars = Math.max(120, memoryProps.getBodyMaxChars());
        var directives = snapshot.items().stream().filter(it -> it.isConfirmedDirective()).toList();
        List<ContextFragment> out = new java.util.ArrayList<>(2);
        if (!directives.isEmpty()) {
            out.add(new ContextFragment(ContextFragment.Layer.TASK, MemoryLiveContext.DIRECTIVES,
                    ContextFragment.Trust.AUTHORITATIVE_STATE,
                    List.of(), List.of(MemoryLiveContext.chatReminder(MemoryLiveContext.DIRECTIVES, snapshot, maxChars))));
        }
        String text = MemoryLiveContext.renderEvidence(snapshot, maxChars, false);
        if (!text.isBlank()) {
            String suffix = cc.ginpika.rukksh.ai.memory.MemoryLiveContext.START + "\n"
                    + header(surface, exec) + text + "\n" + cc.ginpika.rukksh.ai.memory.MemoryLiveContext.END;
            if (!req.preview()) {
                ragRecalls.recordMemoryInject(query == null ? "" : query,
                    snapshot.progress().stream().anyMatch(p -> p.reference())
                            ? cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools.REDACTED : suffix,
                        surface.name().toLowerCase(), exec.agentOrBuiltin());
            }
            out.add(new ContextFragment(ContextFragment.Layer.EVIDENCE, MemoryLiveContext.EVIDENCE,
                    ContextFragment.Trust.DATA, List.of(),
                    List.of(MemoryLiveContext.chatReminder(MemoryLiveContext.EVIDENCE, snapshot, maxChars))));
        } else if (!directives.isEmpty() && !req.preview()) {
            ragRecalls.recordMemoryInject(query == null ? "" : query,
                    directives.stream().map(it -> MemoryItemRecall.oneLine(it, maxChars)).collect(java.util.stream.Collectors.joining("\n")),
                    surface.name().toLowerCase(), exec.agentOrBuiltin());
        }
        if (!req.preview() && !out.isEmpty()) {
            MemoryLiveContext.attach((com.fasterxml.jackson.databind.node.ObjectNode) out.getFirst().messages().getFirst(),
                    snapshot);
        }
        return out;
    }

    @Override
    public String systemSuffix(ContextRequest req) {
        return renderSuffix(req).text();
    }

    @Override
    public Suffix renderSuffix(ContextRequest req) {
        MemorySurface surface = surfaceOf(req.surface());
        if (surface == null || req.memoryOff() || (access != null && !access.allowed(execOf(req, surface))) || !props.isInjectMemory() || !memoryProps.isEnabled()) {
            return new Suffix("", null);
        }
        String query = req.userQuery();
        MemoryExec exec = execOf(req, surface);
        MemorySnapshot snapshot;
        try {
            snapshot = req.preview()
                    ? snapshots.build(exec, query, exec.turnId(), true)
                    : snapshots.build(exec, query, exec.turnId());
        } catch (RuntimeException e) {
            log.warn("记忆注入失败（本轮不注入）：{}", e.getMessage());
            return new Suffix("", null);
        }
        if (snapshot.items().isEmpty() && snapshot.work().isEmpty() && snapshot.progress().isEmpty()) {
            return new Suffix("", null);
        }
        String text = MemoryLiveContext.renderEvidence(snapshot, Math.max(120, memoryProps.getBodyMaxChars()), true);
        if (text.isBlank()) {
            return new Suffix("", null);
        }
        String suffix = cc.ginpika.rukksh.ai.memory.MemoryLiveContext.START + "\n"
                + header(surface, exec) + text + "\n" + cc.ginpika.rukksh.ai.memory.MemoryLiveContext.END;
        /* 预览（rawContext）保持纯只读，不产生 rag_recall 假留痕 */
        if (!req.preview()) {
            ragRecalls.recordMemoryInject(query == null ? "" : query,
                    snapshot.progress().stream().anyMatch(p -> p.reference())
                            ? cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools.REDACTED : suffix,
                    surface.name().toLowerCase(), exec.agentOrBuiltin());
        }
        return new Suffix(suffix, req.preview() ? null : snapshot);
    }

    /** 注入头：按面说明这段记忆的来路，并标注创作身份下的可信度（memory-v6 §8.4 / §11） */
    private static String header(MemorySurface surface, MemoryExec exec) {
        String base = switch (surface) {
            case SUBAGENT -> "【相关记忆】你在执行子任务，以下是派发方作用域 + 本会话内可读的记忆：\n";
            case HEARTBEAT -> "【我的记忆】你的私有经验与绑定项目内可读的记忆：\n";
            default -> "【相关记忆】按这次提问在当前作用域内召回的记忆条目（用户画像 / 项目 / 我的经验 / 本会话 / 共享）：\n";
        };
        if (exec.identityOrInferred() == MemoryIdentity.FICTION) {
            return base + "（注意：本会话是创作/角色扮演上下文；以下「用户画像」是真实用户信息，勿混入剧情设定）\n";
        }
        return base;
    }

    /** 面映射：只有需要注入记忆的三种面参与；其余（圆桌自建 messages）不走这里 */
    private static MemorySurface surfaceOf(ContextRequest.Surface surface) {
        return switch (surface) {
            case CHAT -> MemorySurface.CHAT;
            case SUBAGENT -> MemorySurface.SUBAGENT;
            case HEARTBEAT -> MemorySurface.HEARTBEAT;
        };
    }

    /**
     * 本轮作用域：优先执行入口圈定的 {@link MemoryScopeCtx}（带 turnId / 身份 / 面），
     * 缺省退回 {@link ContextRequest} 的字段（子代理 / 心跳面由各自的 builder 填好作用域）。
     */
    private static MemoryExec execOf(ContextRequest req, MemorySurface surface) {
        MemoryExec ctx = MemoryScopeCtx.get();
        if (ctx != null && eq(ctx.sessionId(), req.sessionId())) {
            return ctx;
        }
        MemoryIdentity identity = req.identity() == null ? MemoryIdentity.INFERRED : req.identity();
        return new MemoryExec(cc.ginpika.rukksh.ai.core.UserScope.get(), req.agentId(), req.projectId(), req.sessionId(), req.taskId(),
                surface, false, null, identity);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
