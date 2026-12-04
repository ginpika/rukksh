package cc.ginpika.rukksh.agent.context;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 上下文平面的组装器：把多路 {@link ContextProvider} 汇成一次 /chat/completions 的请求体。
 *
 * <p>骨架：{@code model} + 一条 {@code system} + 各源追加的消息 + {@code tools}。system 的正文由
 * 基底（身份提示词 + 对话增强）与各源的尾段（如「在跑的子代理」）以固定分隔线拼成；消息则由各源
 * 按 {@code @Order} 顺序依次插入。单聊试点可以额外生成包含来源与优先级的装配计划，
 * 供每次出站前选择和计费。
 *
 * <p>这是 STEP 2 的等效抽取落点：{@code ChatContextService#requestBody} 的实现原样搬来这里，行为零变化；
 * 知识检索 / 记忆 / 代码库三路上下文作为后续 provider 逐步接入，组装骨架不再改动。
 */
@Component
public class ContextBuilder {

    /** system 基底与各源尾段之间的分隔线（沿用原 requestBody 的固定形状，逐字不变） */
    static final String SYSTEM_SEPARATOR = "\n\n---\n\n";

    private final ObjectMapper om;
    private final List<ContextProvider> providers;

    public ContextBuilder(ObjectMapper om, List<ContextProvider> providers) {
        this.om = om;
        /* 顺序即拼装顺序：Spring 已按 @Order 排好，这里保留注入顺序——
           与 ToolRegistry 不同，上下文源的顺序有语义，不能按名字重排 */
        this.providers = providers;
    }

    /** 组装一次请求体：model + system（基底 + 各源尾段）+ 各源消息 + tools */
    public ObjectNode build(ContextRequest req) {
        return build(req, List.of());
    }

    /**
     * 组装一次请求体，并额外挂上一组「这次才有的」provider。
     *
     * <p>用途：某些面的素材来自本次请求自身携带的数据（如潜意识的「本计划绑定了哪些注入器」），
     * 装不进无状态的全局 provider，就由调用方现造一个 provider 一起参与拼装。全局 provider 在前、
     * 追加的在后——但各面的全局 provider 已按 {@link ContextRequest#surface()} 早退，
     * 所以追加的 provider 等价于该面唯一的源，拼装顺序稳定。
     */
    public ObjectNode build(ContextRequest req, List<ContextProvider> extra) {
        return withScope(req, () -> buildScoped(req, extra));
    }

    public ContextPlan plan(ContextRequest req, int window, int outputReserve, long currentUserId,
                            Set<Long> visibleHistory) {
        return plan(req, window, outputReserve, currentUserId, visibleHistory, null);
    }

    public ContextPlan plan(ContextRequest req, int window, int outputReserve, long currentUserId,
                            Set<Long> visibleHistory, ContextPlan.Stage stage) {
        return plan(req, window, outputReserve, currentUserId, visibleHistory, stage, List.of(), null);
    }

    /**
     * 场景化装配（R1/R5）：{@code extras} 携带当前任务段的角色与约束片段（必带，随任务段失效），
     * {@code bounds} 携带工作窗口与场景对照（进 Manifest）。
     */
    public ContextPlan plan(ContextRequest req, int window, int outputReserve, long currentUserId,
                            Set<Long> visibleHistory, ContextPlan.Stage stage, List<ContextFragment> extras,
                            ContextPlan.Window bounds) {
        return withScope(req, () -> planScoped(req, window, outputReserve, currentUserId, visibleHistory,
                stage, extras, bounds));
    }

    private static <T> T withScope(ContextRequest req, Supplier<T> assembly) {
        var current = MemoryScopeCtx.get();
        if (current == null || !Objects.equals(current.sessionId(), req.sessionId()) || current.human()) {
            var scope = new MemoryExec(null, req.agentId(), req.projectId(), req.sessionId(), req.taskId(),
                    MemorySurface.valueOf(req.surface().name()), false, null, req.identity());
            return MemoryScopeCtx.run(scope, assembly);
        }
        return assembly.get();
    }

    private ContextPlan planScoped(ContextRequest req, int window, int outputReserve, long currentUserId,
                                   Set<Long> visibleHistory, ContextPlan.Stage stage, List<ContextFragment> extras,
                                   ContextPlan.Window bounds) {
        List<ContextFragment> staticFragments = new ArrayList<>();
        List<ContextFragment> historyFragments = new ArrayList<>();
        List<ContextFragment> tailFragments = new ArrayList<>();
        staticFragments.add(ContextFragment.system(ContextFragment.Layer.INSTRUCTION, "system_base",
                ContextFragment.Trust.INSTRUCTION, Objects.toString(req.systemBase(), "")));
        if (extras != null) {
            // 静态任务段角色与约束紧跟 system_base；非 system 片段进入尾部提醒
            for (ContextFragment extra : extras) {
                if (isSystemFragment(extra)) {
                    staticFragments.add(extra);
                } else {
                    tailFragments.add(extra);
                }
            }
        }
        ContextFragment current = null;
        var userRef = new ContextFragment.Ref("user", "message:" + currentUserId);
        MemoryLiveContext.takeCaptured();
        long minHistoryId = stage != null ? Math.max(0L, stage.cutoff()) : 0L;
        try {
            for (ContextProvider provider : providers) {
                var contributed = minHistoryId > 0
                        ? provider.fragmentsAfter(req, minHistoryId)
                        : provider.fragments(req);
                var snapshot = MemoryLiveContext.takeCaptured();
                if (snapshot != null) {
                    contributed.stream().flatMap(fragment -> fragment.messages().stream())
                            .findFirst().ifPresent(message -> ((ObjectNode) message)
                                    .set("_rukksh_memory", om.valueToTree(snapshot)));
                }
                for (ContextFragment fragment : contributed) {
                    if (fragment.source().startsWith("history/")) {
                        if (fragment.refs().isEmpty()
                                || !fragment.refs().stream().map(ContextFragment.Ref::messageId)
                                        .allMatch(id -> id != null && visibleHistory.contains(id))) {
                            continue;
                        }
                        if (currentUserId > 0 && fragment.refs().contains(userRef)) {
                            current = new ContextFragment(ContextFragment.Layer.TASK, fragment.source(),
                                    fragment.trust(), fragment.refs(), fragment.messages());
                        } else {
                            historyFragments.add(fragment);
                        }
                    } else if (isSystemFragment(fragment) && !provider.dynamicTail()) {
                        staticFragments.add(fragment);
                    } else {
                        tailFragments.add(fragment);
                    }
                }
            }
        } finally {
            MemoryLiveContext.takeCaptured();
        }
        if (currentUserId > 0 && current == null) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "本轮用户消息已不在会话中");
        }
        List<ContextFragment> fragments = new ArrayList<>(
                staticFragments.size() + historyFragments.size() + tailFragments.size() + 2);
        // Prefix-Stable 顺序：[1] 静态 system → [2] 结构化压缩交接（同 Epoch 内恒定）→ [3] 历史对话（只追加，吃满前缀缓存）→ [4] 本轮动态提醒 → [5] 当前输入
        fragments.addAll(staticFragments);
        if (stage != null) {
            fragments.add(stage.continuation());
        }
        fragments.addAll(historyFragments);
        fragments.addAll(tailFragments);
        if (current != null) {
            fragments.add(current);
        }
        ObjectNode body = om.createObjectNode().put("model", req.model());
        if (req.toolSchemas() != null) {
            body.set("tools", req.toolSchemas());
        }
        var scope = new ContextPlan.Scope(req.sessionId(), MemoryScopeCtx.get().agentOrBuiltin(), req.projectId());
        return new ContextPlan(body, fragments, scope, bounds, window, outputReserve, stage);
    }

    private static boolean isSystemFragment(ContextFragment fragment) {
        return !fragment.messages().isEmpty()
                && "system".equals(fragment.messages().getFirst().path("role").asText());
    }

    private ObjectNode buildScoped(ContextRequest req, List<ContextProvider> extra) {
        cc.ginpika.rukksh.ai.memory.MemoryLiveContext.takeCaptured();
        ObjectNode body = om.createObjectNode();
        body.put("model", req.model());
        ArrayNode msgs = body.putArray("messages");

        List<ContextProvider> all = new ArrayList<>(providers);
        all.addAll(extra);

        StringBuilder staticSystem = new StringBuilder(req.systemBase() == null ? "" : req.systemBase());
        StringBuilder dynamicReminders = new StringBuilder();
        for (ContextProvider p : all) {
            String suffix = p.systemSuffix(req);
            if (suffix == null || suffix.isBlank()) {
                continue;
            }
            if (p.dynamicTail()) {
                if (!dynamicReminders.isEmpty()) {
                    dynamicReminders.append(SYSTEM_SEPARATOR);
                }
                dynamicReminders.append(suffix);
            } else {
                if (!staticSystem.isEmpty()) {
                    staticSystem.append(SYSTEM_SEPARATOR);
                }
                staticSystem.append(suffix);
            }
        }
        var snapshot = cc.ginpika.rukksh.ai.memory.MemoryLiveContext.takeCaptured();

        /* system 全空时不落这一条：静态前缀绝不混入每轮变化的动态状态 */
        if (!staticSystem.toString().isBlank()) {
            msgs.addObject().put("role", "system").put("content", staticSystem.toString());
        }

        List<JsonNode> historyMsgs = new ArrayList<>();
        for (ContextProvider p : all) {
            historyMsgs.addAll(p.messages(req));
        }

        int insertReminderAt = historyMsgs.size();
        if (insertReminderAt > 0 && "user".equals(historyMsgs.get(insertReminderAt - 1).path("role").asText())) {
            insertReminderAt--;
        }
        for (int i = 0; i < insertReminderAt; i++) {
            msgs.add(historyMsgs.get(i));
        }
        if (!dynamicReminders.toString().isBlank()) {
            ObjectNode reminder = msgs.addObject().put("role", "user").put("content",
                    "<context-reminder trust=\"data\">\n" + dynamicReminders + "\n</context-reminder>");
            if (snapshot != null) {
                reminder.set("_rukksh_memory", om.valueToTree(snapshot));
            }
        }
        for (int i = insertReminderAt; i < historyMsgs.size(); i++) {
            msgs.add(historyMsgs.get(i));
        }
        if (req.toolSchemas() != null) {
            body.set("tools", req.toolSchemas());
        }
        return body;
    }
}
