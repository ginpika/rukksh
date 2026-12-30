package cc.ginpika.rukksh.agent.group;

import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;

import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextFragment.Layer;
import cc.ginpika.rukksh.agent.context.ContextFragment.Trust;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.group.GroupSessionStore.CompactionStage;
import cc.ginpika.rukksh.agent.group.GroupSessionStore.GroupMessageRow;
import cc.ginpika.rukksh.agent.group.GroupSessionStore.GroupRow;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.member.AgentStore.AgentRow;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.AiTool;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import cc.ginpika.rukksh.ai.core.tool.chat.ManageSceneTool;
import cc.ginpika.rukksh.ai.core.tool.chat.RequestUserInputTool;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemorySnapshot;
import cc.ginpika.rukksh.ai.memory.MemorySnapshotBuilder;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.ai.runtime.ContextCompactor;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.MemoryProps;
import cc.ginpika.rukksh.config.ModelApiFormat;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.project.ProjectWorkspaceService;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Prefix-Cache-First 群聊上下文组装与 Epoch 压缩器：
 * <ul>
 *   <li><b>静态前缀</b>：{@code tools} + {@code system}（成员单聊同一份人格提示词 + 静态群成员名册与协作约定），
 *       跨轮字节稳定；</li>
 *   <li><b>严格只追加时间线</b>：将共享 {@code chat_message} 按发言者视角映射（自己 = {@code assistant}，
 *       用户与其他成员 = {@code user} 并合并连续 {@code user} 段），兼容 Anthropic / OpenAI / DeepSeek 全协议；</li>
 *   <li><b>尾部动态记忆提醒</b>：单条 {@code <context-reminder>} 挂载 {@link MemorySnapshotBuilder} 召回快照，
 *       绑项目时全群自动共享统一 Graph Memory（{@code project:<id>}）同时保留各自 L2 私有记忆；</li>
 *   <li><b>统一 Epoch 压缩</b>：复用 {@link ContextCompactor} 在超过高水位或手动触发时折叠旧段，避免逐轮头删击穿 KV Cache。</li>
 * </ul>
 */
@Component
public class GroupContextAssembler {

    private static final Logger log = LoggerFactory.getLogger(GroupContextAssembler.class);
    private static final Set<String> EXCLUDED_TOOLS = Set.of(RequestUserInputTool.NAME, ManageSceneTool.NAME, cc.ginpika.rukksh.ai.core.tool.memory.ManageProjectTool.NAME);
    private static final int KEEP_RECENT_ON_COMPACT = 6;

    public record AssembledTurn(ContextPlan plan, MemoryExec exec, Predicate<AiTool> toolFilter) implements ModelLoop.RequestPreparation {
        public ObjectNode body() { return plan.body(); }

        @Override public ModelLoop.PreparedRequest prepare(int round, ObjectNode body) {
            return new ModelLoop.PreparedRequest(plan.fit(body).body(), null);
        }

        @Override public int maxToolOutputChars() { return 32_000; }
    }

    private final ObjectMapper om;
    private final AgentPromptService peerPrompts;
    private final ToolRegistry tools;
    @Autowired(required = false)
    private cc.ginpika.rukksh.agent.context.EvolutionContextProvider evolution;
    private final ProjectStore projects;
    private final MemorySnapshotBuilder memorySnapshots;
    private final ContextCompactor compactor;
    private final ContextProps contextProps;
    private final MemoryProps memoryProps;
    private ProjectWorkspaceService workspaceService;

    public GroupContextAssembler(ObjectMapper om, AgentPromptService peerPrompts, ToolRegistry tools,
                                 ProjectStore projects, MemorySnapshotBuilder memorySnapshots,
                                 ContextCompactor compactor, ContextProps contextProps, MemoryProps memoryProps) {
        this.om = om;
        this.peerPrompts = peerPrompts;
        this.tools = tools;
        this.projects = projects;
        this.memorySnapshots = memorySnapshots;
        this.compactor = compactor;
        this.contextProps = contextProps;
        this.memoryProps = memoryProps;
    }

    @Autowired(required = false)
    public void setWorkspaceService(ProjectWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    /**
     * 为当前即将发言的成员组装完整 Prefix-Stable 请求体。
     */
    public AssembledTurn assemble(GroupRow group, AgentRow speaker, List<AgentRow> members,
                                  List<GroupMessageRow> history, CompactionStage stage,
                                  ModelTarget target, String latestUserQuery, String turnId) {
        return assemble(group, speaker, members, history, stage, target, latestUserQuery, turnId, 0);
    }

    public AssembledTurn assemble(GroupRow group, AgentRow speaker, List<AgentRow> members,
                                  List<GroupMessageRow> history, CompactionStage stage,
                                  ModelTarget target, String latestUserQuery, String turnId,
                                  int contextWindow) {
        boolean narrative = group.projectId() != null && !group.projectId().isBlank()
                && projects.isNarrative(group.projectId());
        String userId = UserScope.get();
        MemoryExec exec = new MemoryExec(userId, speaker.id(), group.projectId(), group.id(),
                null, MemorySurface.CHAT, false, turnId, MemoryIdentity.ofNarrative(narrative));

        boolean hasUser = userId != null && !userId.isBlank();
        Predicate<AiTool> allow = tool -> !EXCLUDED_TOOLS.contains(tool.name()) && !ConversationTools.handles(tool.name())
                && (!group.memoryOff() || !cc.ginpika.rukksh.agent.chat.ChatToolPolicy.requiresMemory(tool))
                && (hasUser || tool.domain() != ToolDomain.WORK);

        String systemPrompt = buildStaticSystem(speaker, members, allow);
        ArrayNode toolSchemas = buildTools(allow).deepCopy();
        cc.ginpika.rukksh.agent.runtime.TurnControl.addSchema(toolSchemas,
                cc.ginpika.rukksh.agent.runtime.TurnControl.Mode.GROUP);

        ObjectNode body = om.createObjectNode();
        body.put("model", target.model());
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", systemPrompt);

        // 先按原始行划分必选输入和可裁历史，再由 ContextPlan 在出站副本中合并同角色消息。
        // 首次发言的成员可能一直没说过话，此时不能把整段 user 历史都当成当前提问。
        long cutoff = stage == null ? 0L : stage.cutoffMessageId();
        long trigger = history.reversed().stream().filter(row -> "user".equals(row.role()))
                .mapToLong(GroupMessageRow::id).findFirst().orElse(0L);
        List<ContextFragment> fragments = new ArrayList<>();
        fragments.add(ContextFragment.system(Layer.INSTRUCTION, "group_system", Trust.INSTRUCTION, systemPrompt));
        if (stage != null && stage.summary() != null && !stage.summary().isBlank()) {
            var handoff = messages.addObject().put("role", "user")
                    .put("content", ContextCompactor.formatHandoff(stage.summary(), stage.compactedCount()));
            fragments.add(new ContextFragment(Layer.WORK, "group_compaction", Trust.DATA, List.of(), List.of(handoff)));
        }
        for (GroupMessageRow row : history) {
            boolean current = row.id() == trigger && "user".equals(row.role());
            if ((!current && row.id() <= cutoff) || "event".equals(row.role())
                    || row.content() == null || row.content().isBlank()) continue;
            boolean self = ("peer".equals(row.role()) || "assistant".equals(row.role()))
                    && speaker.id().equals(row.peerId());
            String who = "user".equals(row.role()) ? "用户"
                    : row.peerName() == null || row.peerName().isBlank() ? "成员" : row.peerName();
            String content = SpeakTool.KIND.equals(row.kind()) ? "【阶段进展】" + row.content() : row.content();
            var message = messages.addObject().put("role", self ? "assistant" : "user")
                    .put("content", self ? content : "[" + who + "] " + content);
            fragments.add(new ContextFragment(current ? Layer.TASK : Layer.WORK,
                    current ? "group_input" : "group_history", Trust.TRANSCRIPT, List.of(), List.of(message)));
        }
        if (messages.size() == 1 || !"user".equals(messages.get(messages.size() - 1).path("role").asText())) {
            var request = messages.addObject().put("role", "user").put("content", "请继续回应上面的群聊讨论。");
            fragments.add(new ContextFragment(Layer.TASK, "group_input", Trust.TRANSCRIPT, List.of(), List.of(request)));
        }
        if (toolSchemas != null && !toolSchemas.isEmpty()) body.set("tools", toolSchemas);
        int reserve = contextProps.outputReserve(target);
        boolean explicitWireLimit = target.apiFormat() == ModelApiFormat.ANTHROPIC_MESSAGES
                || (target.apiFormat() == ModelApiFormat.GOOGLE_AI && target.maxOutputTokens() != null);
        if (contextWindow > 0 && !explicitWireLimit) {
            reserve = Math.min(reserve, Math.max(256, contextWindow / 2));
        }
        addReminders(fragments, group, exec, latestUserQuery);
        var scope = new ContextPlan.Scope(group.id(), speaker.id(), group.projectId());
        var plan = ContextPlan.group(body, fragments, scope, contextWindow > 0 ? contextWindow : Integer.MAX_VALUE,
                reserve, target);
        return new AssembledTurn(plan, exec, allow);
    }

    /**
     * 判断群聊是否需要触发 Epoch 压缩（达到 ContextProps 高水位）。
     */
    public boolean shouldAutoCompact(ContextPlan.ReplayBudget budget, int activeMessageCount) {
        if (!contextProps.isCompressHistory() || activeMessageCount <= KEEP_RECENT_ON_COMPACT + 2) {
            return false;
        }
        long threshold = contextProps.compactThreshold(budget.availableTokens());
        return threshold > 0 && budget.historyTokens() >= threshold;
    }

    /**
     * 对群聊旧消息执行结构化 Epoch 压缩，生成新的 {@link CompactionStage}。
     */
    public CompactionStage compactMessages(List<GroupMessageRow> history, CompactionStage previous,
                                           ModelTarget target, int contextWindow, boolean automatic,
                                           java.util.function.BooleanSupplier current) {
        long prevCutoff = previous == null ? 0L : previous.cutoffMessageId();
        List<GroupMessageRow> active = history.stream()
                .filter(m -> m.id() > prevCutoff && !"event".equals(m.role()) && !SpeakTool.KIND.equals(m.kind())
                        && m.content() != null && !m.content().isBlank())
                .toList();
        if (active.size() <= KEEP_RECENT_ON_COMPACT) {
            return null;
        }
        int cut = active.size() - KEEP_RECENT_ON_COMPACT;
        List<GroupMessageRow> toFold = active.subList(0, cut);
        List<String> entries = new ArrayList<>(toFold.size());
        long replaced = previous == null ? 0 : TokenUsageService.estimateTokens(
                ContextCompactor.formatHandoff(previous.summary(), previous.compactedCount()));
        for (GroupMessageRow row : toFold) {
            String who = "user".equals(row.role()) ? "用户"
                    : (row.peerName() != null && !row.peerName().isBlank() ? row.peerName() : "成员");
            entries.add("[message:" + row.id() + " " + who + "] " + row.content() + "\n");
            replaced += TokenUsageService.estimateTokens(row.content()) + 4;
        }
        if (automatic && replaced < 1024) return null;
        int summaryBudget = ContextCompactor.historySummaryBudget(replaced, contextWindow);
        int inputBudget = ContextCompactor.historyInputBudget(contextWindow, contextProps.outputReserve(target), summaryBudget);
        String summary = compactor.compactHistory(target, entries, previous == null ? null : previous.summary(),
                inputBudget, summaryBudget, current);
        if (summary == null || summary.isBlank()) {
            return null;
        }
        long newCutoff = toFold.getLast().id();
        int totalCompacted = (previous == null ? 0 : previous.compactedCount()) + toFold.size();
        if (automatic && !ContextCompactor.worthSaving(replaced, TokenUsageService.estimateTokens(
                ContextCompactor.formatHandoff(summary, totalCompacted)))) return null;
        return new CompactionStage(newCutoff, totalCompacted, summary, System.currentTimeMillis());
    }

    private String buildStaticSystem(AgentRow speaker, List<AgentRow> members, Predicate<AiTool> allow) {
        String base = AgentDirectory.isBuiltin(speaker.id())
                ? peerPrompts.builtinSystem(null)
                : peerPrompts.system(speaker.id());
        StringBuilder sb = new StringBuilder(base == null ? "" : base.strip());
        if (tools.find(SpeakTool.NAME).isPresent()) {
            sb.append("\n\n").append(SpeakTool.GUIDANCE).append("群内所有人都能看到进展，发出后仍由你继续处理。");
        }
        sb.append("\n\n").append(cc.ginpika.rukksh.ai.core.tool.ToolPurpose.GUIDANCE);
        sb.append("\n\n---\n\n【多智能体群聊协作协议】\n");
        sb.append("你正在一个多智能体群聊中，你的身份是「").append(speaker.name()).append("」");
        if (speaker.role() != null && !speaker.role().isBlank()) {
            sb.append("（").append(speaker.role()).append("）");
        }
        sb.append("。\n群内成员：\n");
        for (AgentRow m : members) {
            sb.append("- ").append(m.name()).append(" id=").append(m.id());
            if (m.role() != null && !m.role().isBlank()) {
                sb.append("（").append(m.role()).append("）");
            }
            if (m.id().equals(speaker.id())) {
                sb.append(" ← 你");
            }
            sb.append('\n');
        }
        sb.append("""
                发言规则：
                1. 直接以你的第一人称视角发言，不要在开头重复加上「[你的名字]」前缀。
                2. 你可以自然回应用户或其他成员的观点；若希望某位特定成员接力补充或审核，请单独调用 finish_turn(action=handoff)，提供 member_id 与发言 message。正文中的 @ 不会调度成员。
                3. 保持简洁有增量：如果前一位成员已经把问题回答完整且你没有新视角/补充，请单独调用 finish_turn(action=pass)，系统会静默跳过你的发言。
                """);
        if (contextProps.isDeferredTools()) {
            String catalog = tools.deferredCatalog(ToolSurface.CHAT, allow);
            if (catalog != null && !catalog.isBlank()) {
                sb.append("\n---\n\n").append(catalog);
            }
        }
        return sb.toString();
    }

    private ArrayNode buildTools(Predicate<AiTool> allow) {
        if (contextProps.isDeferredTools()) {
            return cc.ginpika.rukksh.ai.core.tool.ToolPurpose.attach(tools.coreToolsOf(ToolSurface.CHAT, allow));
        }
        ArrayNode all = tools.toolsOf(ToolSurface.CHAT);
        if (all == null) {
            return om.createArrayNode();
        }
        ArrayNode filtered = om.createArrayNode();
        for (JsonNode schema : all) {
            String name = schema.path("function").path("name").asText("");
            if (tools.find(name).filter(allow).isPresent()) {
                filtered.add(schema.deepCopy());
            }
        }
        return cc.ginpika.rukksh.ai.core.tool.ToolPurpose.attach(filtered);
    }

    private void addReminders(List<ContextFragment> fragments, GroupRow group, MemoryExec exec, String query) {
        if (!group.memoryOff() && evolution != null) {
            fragments.addAll(evolution.fragments(new cc.ginpika.rukksh.agent.context.ContextRequest(
                    null,"",group.id(),exec.agentId(),group.projectId(),null,false,query,0,null,
                    cc.ginpika.rukksh.agent.context.ContextRequest.Surface.CHAT,exec.identityOrInferred(),false)));
        }
        if (!group.memoryOff() && contextProps.isInjectMemory() && memoryProps.isEnabled() && memorySnapshots != null) {
            try {
                MemorySnapshot snap = memorySnapshots.build(exec, query == null ? "" : query, exec.turnId());
                if (snap != null && (!snap.items().isEmpty() || !snap.work().isEmpty())) {
                    // 群聊仅延续已有的条目和工作集范围，不向其他成员引入私人会话续接摘录。
                    var selected = new MemorySnapshot(snap.turnId(), exec, snap.watermark(), snap.items(),
                            snap.work(), snap.builtAt(), snap.ttlMs());
                    var slot = MemoryLiveContext.chatReminder(MemoryLiveContext.GROUP, selected,
                            Math.max(120, memoryProps.getBodyMaxChars()));
                    MemoryLiveContext.attach(slot, selected);
                    fragments.add(new ContextFragment(Layer.EVIDENCE, MemoryLiveContext.GROUP, Trust.DATA,
                            List.of(), List.of(slot)));
                }
            } catch (RuntimeException e) {
                log.warn("群聊记忆快照构建失败（降级跳过）：{}", e.getMessage());
            }
        }
        if (workspaceService != null && group.projectId() != null && !group.projectId().isBlank()) {
            String workspace = workspaceService.contextForProject(group.projectId());
            if (workspace != null && !workspace.isBlank()) {
                fragments.add(ContextFragment.reminder(Layer.EVIDENCE, "group_workspace", Trust.DATA, workspace.strip()));
            }
        }
    }

}
