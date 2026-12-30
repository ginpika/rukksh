package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.context.ContextBuilder;
import cc.ginpika.rukksh.agent.context.ContextFragment;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.ai.core.AgentScope;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import cc.ginpika.rukksh.agent.chat.turn.ChatHistoryProvider;
import cc.ginpika.rukksh.agent.chat.turn.Turn;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.config.ContextProps;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.stats.TokenUsageService;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore.MessageRow;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore.HubRow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 组装单聊上下文及 Turn 预览；实际出站请求另有逐尝试记录。 */
@Service
public class ChatContextService {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ChatContextService.class);
    private cc.ginpika.rukksh.agent.member.AgentStore agents;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAgents(cc.ginpika.rukksh.agent.member.AgentStore agents){this.agents=agents;}
    public String modelIdFor(String agentId,String requested){
        if(requested!=null && !requested.isBlank()){return requested;}
        return agents==null?requested:agents.peer(ChatSessionService.ownerOf(agentId))
                .map(cc.ginpika.rukksh.agent.member.AgentStore.AgentRow::modelId).orElse(null);
    }
    private final HubSessionStore sessions;
    private final ChatMessageStore messages;
    private final ObjectMapper om;
    private cc.ginpika.rukksh.project.ConversationHistory conversations;

    @org.springframework.beans.factory.annotation.Autowired
    public void setConversations(cc.ginpika.rukksh.project.ConversationHistory store) { conversations = store; }

    boolean historyAvailable(String id) {
        return conversations != null && conversations.available(id);
    }
    private final SettingsService settings;
    private final AgentPromptService peerPrompts;
    private final ToolRegistry tools;
    private final ProjectStore projects;
    private final ContextBuilder context;
    private final ContextProps contextProps;
    private final ChatHistoryProvider history;
    private final ChatContextSources sources;
    private final TurnStore turnStore;
    private final ChatScenes scenes;
    @Autowired(required = false)
    private ChatCompactionService compaction;
    @Autowired(required = false)
    private cc.ginpika.rukksh.ai.memory.MemoryIngest memoryIngest;
    /** 会话级已加载延迟工具 LRU 缓存（配合 hub_session.loaded_tools_json 持久化，淘汰单条而非清空全部 512 会话）。 */
    private final java.util.Map<String, java.util.LinkedHashSet<String>> stickyDeferredTools =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, java.util.LinkedHashSet<String>> eldest) {
                    return size() > MAX_STICKY_SESSIONS;
                }
            });
    private static final int MAX_STICKY_SESSIONS = 512;
    private static final long SAFETY_TOKENS = 1024;
    /** 历史正文预算随窗口放大的分母——百万级窗口按 1/32（约 31K）放宽，小窗口仍由下限兜底。 */
    static final int WINDOW_HISTORY_DIVISOR = 32;

    public void setCompaction(ChatCompactionService compaction) {
        this.compaction = compaction;
    }

    /** 记住本会话通过 load_tools 已激活的延迟工具名（有序只追加 + 落库），下一轮自动以相同顺序带入 tools 前缀。 */
    public void rememberDeferredTools(String sessionId, java.util.Collection<String> toolNames) {
        if (sessionId == null || sessionId.isBlank() || toolNames == null || toolNames.isEmpty()) {
            return;
        }
        List<String> snapshot;
        synchronized (stickyDeferredTools) {
            var set = stickyDeferredTools.computeIfAbsent(sessionId, k -> new java.util.LinkedHashSet<>(sessions.loadedTools(k)));
            boolean added = false;
            for (String name : toolNames) {
                if (name != null && !name.isBlank() && set.add(name.strip())) {
                    added = true;
                }
            }
            if (!added) {
                return;
            }
            snapshot = List.copyOf(set);
        }
        sessions.saveLoadedTools(sessionId, snapshot);
    }

    private List<String> stickyDeferredNames(String sessionId) {
        synchronized (stickyDeferredTools) {
            var existing = stickyDeferredTools.get(sessionId);
            if (existing != null) {
                return List.copyOf(existing);
            }
        }
        List<String> persisted = sessions.loadedTools(sessionId);
        if (!persisted.isEmpty()) {
            synchronized (stickyDeferredTools) {
                stickyDeferredTools.computeIfAbsent(sessionId, k -> new java.util.LinkedHashSet<>(persisted));
            }
        }
        return persisted;
    }

    public boolean isRoleplay(String hubId) {
        return scenes != null && scenes.isRoleplay(hubId);
    }

    public boolean isSceneForkEnabled(HubRow row) {
        if (scenes == null || row == null || !"ai".equals(row.mode())) {
            return false;
        }
        boolean narrativeProject = row.projectId() != null && !row.projectId().isBlank()
                && projects.isNarrative(row.projectId());
        return scenes.isSceneForkEnabled(row.id(), narrativeProject);
    }

    public boolean isSceneForkEnabled(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return false;
        }
        return sessions.findById(hubId).map(this::isSceneForkEnabled).orElse(false);
    }

    /** 执行模型侧 manage_scene 工具调用（受开关控制，仅在开启副本窗口的会话中允许）。 */
    public String runSceneTool(HubRow row, com.fasterxml.jackson.databind.JsonNode call,
                               cc.ginpika.rukksh.ai.core.MemoryExec memScope) {
        if (scenes == null || !isSceneForkEnabled(row)) {
            return "{\"error\":\"当前会话未开启可抛弃副本窗口（Scene Fork），无法切换支线副本。\"}";
        }
        try {
            var args = om.readTree(call.path("function").path("arguments").asText("{}"));
            return scenes.runTool(row.id(), args, memScope, memoryIngest, sessions.memoryOff(row.id()));
        } catch (Exception e) {
            return "{\"error\":\"manage_scene 参数无效：" + e.getMessage() + "\"}";
        }
    }

    public ChatContextService(HubSessionStore sessions,
            ChatMessageStore messages,
            ObjectMapper om,
            SettingsService settings,
            AgentPromptService peerPrompts,
            ToolRegistry tools,
            ProjectStore projects,
            ContextBuilder context,
            ContextProps contextProps,
            ChatHistoryProvider history,
            ChatContextSources sources,
            TurnStore turnStore,
            ChatScenes scenes) {
        this.sessions = sessions;
        this.messages = messages;
        this.om = om;
        this.settings = settings;
        this.peerPrompts = peerPrompts;
        this.tools = tools;
        this.projects = projects;
        this.context = context;
        this.contextProps = contextProps;
        this.history = history;
        this.sources = sources;
        this.turnStore = turnStore;
        this.scenes = scenes;
    }

    private ContextPlan.Fitted preview(HubRow row, SettingsService.ResolvedModel model) {
        var plan = plannedRequestBody(row, model.target(), row.promptId(), model.contextWindow(), 0, 0, true);
        return plan.fit(plan.body());
    }

    public ChatDtos.ContextUsage contextUsage(String hubId, String modelId) {
        HubRow row = sessions.findById(hubId).filter(session -> "ai".equals(session.mode()))
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "单聊会话不存在"));
        var model = SettingsService.ResolvedModel.resolve(settings, modelIdFor(row.agentId(), modelId));
        boolean compacting = compaction != null && compaction.running(hubId);
        var fitted = preview(row, model);
        var selection = fitted.selection();
        // Several fragments can share one rendered message. Count each wire message only once.
        int retainedTurns = 0;
        Long lastReply = null;
        var history = new BitSet();
        for (var entry : selection.selected()) {
            if (entry.source().startsWith("history/")) history.set(entry.from(), entry.to());
            if ("history/USER_INPUT".equals(entry.source()) && replyId(entry) != null) {
                retainedTurns++;
                lastReply = replyId(entry);
            }
        }
        long system = 0, dialogue = 0, reminders = 0;
        int index = 0;
        for (var message : fitted.body().path("messages")) {
            long cost = 1 + ContextPlan.estimateRequest(message);
            if (history.get(index)) dialogue += cost;
            else if ("system".equals(message.path("role").asText())) system += cost;
            else reminders += cost;
            index++;
        }
        long tools = fitted.body().has("tools") ? ContextPlan.estimateRequest(fitted.body().get("tools")) : 0;
        long overhead = selection.estimatedInputTokens() - system - dialogue - reminders - tools;
        var cp = compaction == null || selection.epoch() == null ? null : compaction.load(hubId, selection.sceneId());
        return new ChatDtos.ContextUsage(selection.contextWindow(), system, dialogue, reminders, tools,
                overhead, selection.reservedOutputTokens(), selection.safetyTokens(),
                cp == null ? 0 : cp.compactedCount(), retainedTurns, compacting,
                lastReply == null ? null : lastInputTokens(messages.lastResponse(hubId, lastReply)));
    }

    private Long lastInputTokens(String response) {
        if (response == null || response.isBlank()) return null;
        try {
            var root = om.readTree(response);
            var usage = root.path("usage");
            long tokens = usage.path("prompt_tokens").asLong(root.path("usageMetadata").path("promptTokenCount").asLong());
            if (tokens <= 0) tokens = usage.path("input_tokens").asLong()
                    + usage.path("cache_read_input_tokens").asLong() + usage.path("cache_creation_input_tokens").asLong();
            return tokens > 0 ? tokens : null;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return null; // 旧版或截断的回放没有可靠的用量。
        }
    }

    public ChatDtos.RawContext rawContext(String hubId) {
        HubRow row = sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        String modelId = modelIdFor(row.agentId(), row.modelId());
        var resolved = SettingsService.ResolvedModel.resolve(settings, modelId);
        ModelTarget target = resolved.target();
        int window = resolved.contextWindow();
        if ("ai".equals(row.mode())) {
            ContextPlan.Fitted preview = preview(row, resolved);
            List<ChatDtos.TurnSpan> spans = preview.selection().selected().stream()
                    .filter(entry -> entry.source().startsWith("history/"))
                    .map(entry -> new ChatDtos.TurnSpan(entry.from(), entry.to(),
                            entry.source().substring("history/".length()), replyId(entry)))
                    .toList();
            List<ChatDtos.ContextSegment> segments = contextSegments(preview.body(), preview.selection().selected());
            return new ChatDtos.RawContext(preview.body(), spans, segments);
        }
        ContextRequest req = contextRequest(row, target, row.promptId(), window, null, true);
        ObjectNode body = context.build(req);
        return legacyRawContext(body, req);
    }

    public ChatDtos.TurnCalls turnCalls(String hubId, long replyMessageId) {
        String json = messages.contextOf(hubId, replyMessageId);
        List<ChatDtos.LlmCall> calls = ChatTraceCodec.readCalls(om, json);
        return new ChatDtos.TurnCalls(replyMessageId, calls == null ? List.of() : calls);
    }

    private static List<ChatDtos.ContextSegment> contextSegments(ObjectNode body, List<ContextPlan.Entry> selected) {
        ArrayNode messages = body.path("messages") instanceof ArrayNode array ? array : null;
        int total = messages == null ? 0 : messages.size();
        record SpanKey(int from, int to) {}
        final class Acc {
            String kind;
            final java.util.LinkedHashSet<String> sources = new java.util.LinkedHashSet<>();
            Long replyMessageId;
        }
        var grouped = new java.util.LinkedHashMap<SpanKey, Acc>();
        for (ContextPlan.Entry entry : selected) {
            if (entry.from() == null || entry.to() == null) continue;
            int from = entry.from();
            int to = entry.to();
            if (from < 0 || to <= from || to > total) continue;
            Acc acc = grouped.computeIfAbsent(new SpanKey(from, to), ignored -> new Acc());
            String source = entry.source() == null ? "" : entry.source();
            if (source.startsWith("history/")) {
                acc.kind = "turn";
                acc.sources.add(source.substring("history/".length()));
                if (acc.replyMessageId == null) {
                    acc.replyMessageId = replyId(entry);
                }
            } else if (ContextPlan.CONTINUATION_SOURCE.equals(source) || "group_compaction".equals(source)) {
                if (!"turn".equals(acc.kind)) acc.kind = "continuation";
                acc.sources.add(source);
            } else if (isSystemSpan(messages, from, to)) {
                if (acc.kind == null) acc.kind = "system";
                if (!source.isBlank()) acc.sources.add(source);
            } else {
                if (acc.kind == null) acc.kind = "reminder";
                if (!source.isBlank()) acc.sources.add(source);
            }
        }
        List<ChatDtos.ContextSegment> out = new ArrayList<>(grouped.size());
        grouped.forEach((span, acc) -> out.add(new ChatDtos.ContextSegment(
                span.from(), span.to(), acc.kind == null ? "reminder" : acc.kind,
                List.copyOf(acc.sources), acc.replyMessageId)));
        return List.copyOf(out);
    }

    private static boolean isSystemSpan(ArrayNode messages, int from, int to) {
        if (messages == null || from < 0 || to <= from || to > messages.size()) return false;
        for (int i = from; i < to; i++) {
            if (!"system".equals(messages.get(i).path("role").asText())) return false;
        }
        return true;
    }

    private ChatDtos.RawContext legacyRawContext(ObjectNode body, ContextRequest req) {
        ArrayNode msgs = body.get("messages") instanceof ArrayNode array ? array : null;
        int totalMsgs = msgs == null ? 0 : msgs.size();
        List<ChatHistoryProvider.TurnMessages> groups = history.turnMessages(req);
        int historyTotal = 0;
        for (ChatHistoryProvider.TurnMessages g : groups) {
            historyTotal += g.messages().size();
        }
        List<ChatDtos.TurnSpan> spans = new ArrayList<>();
        List<ChatDtos.ContextSegment> segments = new ArrayList<>();
        int cursor = 0;
        if (msgs != null && cursor < totalMsgs && "system".equals(msgs.get(cursor).path("role").asText())) {
            segments.add(new ChatDtos.ContextSegment(0, 1, "system", List.of("system_base"), null));
            cursor = 1;
        }
        int reminderIndex = -1;
        if (msgs != null && totalMsgs > cursor + historyTotal) {
            int candidate = cursor + historyTotal;
            if (historyTotal > 0 && candidate - 1 < totalMsgs && isReminderMessage(msgs.get(candidate - 1))) {
                reminderIndex = candidate - 1;
            } else if (candidate < totalMsgs && isReminderMessage(msgs.get(candidate))) {
                reminderIndex = candidate;
            }
        }
        int msgIndex = cursor;
        for (ChatHistoryProvider.TurnMessages g : groups) {
            if (msgIndex == reminderIndex) {
                segments.add(new ChatDtos.ContextSegment(msgIndex, msgIndex + 1, "reminder",
                        List.of("dynamic_context"), null));
                msgIndex++;
            }
            int size = g.messages().size();
            int from = msgIndex;
            int to = reminderIndex > from && reminderIndex < from + size
                    ? Math.min(totalMsgs, from + size + 1)
                    : Math.min(totalMsgs, from + size);
            Turn.Reply reply = g.turn().reply();
            Long replyId = reply == null ? null : reply.messageId();
            String source = g.turn().trigger().source().name();
            spans.add(new ChatDtos.TurnSpan(from, to, source, replyId));
            segments.add(new ChatDtos.ContextSegment(from, to, "turn", List.of(source), replyId));
            msgIndex = to;
        }
        if (msgIndex == reminderIndex && msgIndex < totalMsgs) {
            segments.add(new ChatDtos.ContextSegment(msgIndex, msgIndex + 1, "reminder",
                    List.of("dynamic_context"), null));
        }
        return new ChatDtos.RawContext(body, spans, segments);
    }

    private static boolean isReminderMessage(com.fasterxml.jackson.databind.JsonNode message) {
        return message != null
                && "user".equals(message.path("role").asText())
                && message.path("content").asText("").startsWith("<context-reminder");
    }

    public ObjectNode requestBody(HubRow row, ModelTarget target, String promptId,
                                 int contextWindow) {
        String agentId = ChatSessionService.ownerOf(row.agentId());
        return AgentScope.run(agentId, () -> context.build(contextRequest(row, target, promptId, contextWindow, null)));
    }

    /** 单聊当前活动任务段（R1）：Turn 开始前捕获。 */
    Long activeSceneId(String hubId) {
        return scenes == null ? null : scenes.activeSceneId(hubId);
    }

    ChatScenes.SceneRow scene(String hubId, Long sceneId) {
        return scenes == null || sceneId == null ? null : scenes.find(hubId, sceneId);
    }

    ContextPlan plannedRequestBody(HubRow row, ModelTarget target, String promptId,
                                   int contextWindow, long currentUserId, long turnId) {
        return plannedRequestBody(row, target, promptId, contextWindow, currentUserId, turnId, false);
    }

    ContextPlan plannedRequestBody(HubRow row, ModelTarget target, String promptId,
                                   int contextWindow, long currentUserId, long turnId, boolean preview) {
        String agentId = ChatSessionService.ownerOf(row.agentId());
        /* R1：本轮的任务段——Turn 已记录时读它；预览（turnId=0）用当前活动段。
           任务段活动时只装配该段内容；普通段只装配边界之后的非任务段内容。 */
        Long sceneId = turnId > 0 ? turnStore.sceneOf(row.id(), turnId) : activeSceneId(row.id());
        ChatScenes.SceneRow scene = sceneId == null ? null : scenes.find(row.id(), sceneId);
        long boundary = scenes.segmentBoundary(row.id());
        var visible = sources.segmentMessageIds(row.id(), agentId, row.projectId(), sceneId, boundary);
        String userQuery = sources.visibleUserText(row.id(), agentId, row.projectId(), currentUserId);
        if (currentUserId > 0 && (!visible.contains(currentUserId) || userQuery == null)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "本轮用户消息已无法在当前会话读取");
        }
        ContextPlan.Stage stage = compaction == null ? null
                : compaction.toPlanStage(row.id(), sceneId, turnId);
        ContextRequest request = contextRequest(row, target, promptId, contextWindow,
                userQuery == null ? "" : userQuery, preview);
        List<ContextFragment> extras = sceneExtras(scene);
        ContextPlan.Window bounds = workingWindow(contextWindow, sceneId, row).forTarget(target);
        if (log.isInfoEnabled()) {
            log.info("[ctx] assemble session={} turn={} scene={}({}) rev={} visible={} windowTurns={} "
                            + "windowCap={} compacted={}",
                    row.id(), turnId, sceneId == null ? 0 : sceneId,
                    scene == null || scene.name() == null ? "-" : scene.name(),
                    bounds.scopeRevision(), visible.size(), bounds.maxTurns(), bounds.tokenCap(),
                    stage != null);
        }
        int outputReserve = contextProps.outputReserve(target);
        // 始终在目标 AgentScope 下装配，确保 TodoProvider 等按正确 Agent 作用域召回。
        return AgentScope.run(agentId, () -> context.plan(request, contextWindow,
                outputReserve, currentUserId, visible, stage, extras, bounds));
    }

    /** R1：任务段 / 可抛弃副本窗口的静态背景桥接、临时角色与约束——同副本内保持字节稳定以吃满前缀缓存。 */
    private List<ContextFragment> sceneExtras(ChatScenes.SceneRow scene) {
        List<ContextFragment> extras = new ArrayList<>();
        if (scene == null) {
            return extras;
        }
        StringBuilder text = new StringBuilder();
        if (scene.parentContext() != null && !scene.parentContext().isBlank()) {
            text.append("【主线背景桥接（只读）】本窗口是从主线分叉出的隔离副本（名称：")
                    .append(scene.name() == null ? "支线副本" : scene.name())
                    .append("），过程不污染主线；结束后可调用 manage_scene(action=\"settle\") 提炼结算写回主线或直接丢弃：\n")
                    .append(scene.parentContext()).append('\n');
        }
        if (scene.rolePrompt() != null && !scene.rolePrompt().isBlank()) {
            text.append("【当前任务角色】以下临时角色仅在本任务段内生效，结束或切换后退出默认回放，")
                    .append("不改动用户为 Agent 设置的全局提示词：\n").append(scene.rolePrompt()).append('\n');
        }
        if (scene.constraints() != null && !scene.constraints().isBlank()) {
            text.append("【当前任务约束】用户确认的任务约束，仅在本任务段内生效：\n").append(scene.constraints());
        }
        if (!text.isEmpty()) {
            extras.add(ContextFragment.system(ContextFragment.Layer.TASK, "scene_role",
                    ContextFragment.Trust.INSTRUCTION, text.toString().stripTrailing()));
        }
        return extras;
    }

    /**
     * 统一工作窗口：默认关闭逐轮头删滑窗（{@code slidingWorkingWindow=false}），让历史在同 Epoch 内
     * 严格只追加以吃满 Prefix Cache，到达高水位时再由异步压缩一次性推进 Epoch；
     * 显式开启滑窗（如 RP 紧缩场景）时按轮数与正文上限先收敛。
     */
    private ContextPlan.Window workingWindow(int contextWindow, Long sceneId, HubRow row) {
        long revision = sessions.contextScopeRevision(row.id());
        long scene = sceneId == null ? 0 : sceneId;
        if (!row.autoCompact() || !contextProps.isCompressHistory() || !contextProps.isSlidingWorkingWindow()) {
            return new ContextPlan.Window(0, 0, scene, revision);
        }
        long cap = historyTokenCap(contextWindow, contextProps.getReserveOutputTokens(),
                contextProps.getWorkingWindowSharePercent(), contextProps.getWorkingWindowTokenCap());
        return new ContextPlan.Window(Math.max(0, contextProps.getWorkingWindowTurns()), cap, scene, revision);
    }

    /**
     * R5：历史正文预算 = min(可用输入预算 × 占比, max(下限, 窗口 / {@value #WINDOW_HISTORY_DIVISOR}))。
     *
     * <p>小窗口（≤256K）按下限兜底，与试点初始值一致；大窗口（1M）按窗口的 1/32 自动放宽，
     * 但仍不超过占比上限——避免 8K 固定值在百万级窗口上只占 0.8%。
     */
    static long historyTokenCap(int contextWindow, long reserveOutputTokens, int sharePercent, long floor) {
        long safety = Math.max(1024L, (contextWindow + 19L) / 20L);
        long allowance = Math.max(0L, contextWindow - Math.max(0L, reserveOutputTokens) - safety);
        long scaled = Math.max(Math.max(0L, floor), Math.max(0L, contextWindow / WINDOW_HISTORY_DIVISOR));
        return Math.min(allowance * Math.max(0, sharePercent) / 100, scaled);
    }

    private static Long replyId(ContextPlan.Entry entry) {
        return entry.refs().stream().filter(ref -> "reply".equals(ref.kind()))
                .map(ContextFragment.Ref::value)
                .map(ref -> Long.valueOf(ref.substring("message:".length())))
                .findFirst().orElse(null);
    }

    private ContextRequest contextRequest(HubRow row, ModelTarget target, String promptId,
                                          int contextWindow, String plannedQuery) {
        return contextRequest(row, target, promptId, contextWindow, plannedQuery, false);
    }

    private ContextRequest contextRequest(HubRow row, ModelTarget target, String promptId,
                                          int contextWindow, String plannedQuery, boolean preview) {
        // 最近一条用户输入作为知识与记忆召回查询；工具面保持前缀稳定。
        String userQuery = plannedQuery == null ? latestUserText(row) : plannedQuery;
        String systemBase = systemFor(peerPrompts, row, promptId);
        if (tools.find(SpeakTool.NAME).isPresent()) systemBase += "\n\n" + SpeakTool.GUIDANCE;
        String user = UserScope.get();
        boolean hasUser = user != null && !user.isBlank();
        boolean temporary = sessions.memoryOff(row.id());
        boolean allowHistory = !temporary && historyAvailable(row.id());
        boolean allowSceneTool = isSceneForkEnabled(row);
        java.util.function.Predicate<cc.ginpika.rukksh.ai.core.tool.AiTool> allow = tool ->
                (allowHistory || !ConversationTools.handles(tool.name())) && (!temporary || !ChatToolPolicy.requiresMemory(tool)) && (hasUser || tool.domain() != ToolDomain.WORK)
                        && (allowSceneTool || !cc.ginpika.rukksh.ai.core.tool.chat.ManageSceneTool.NAME.equals(tool.name()));
        ArrayNode toolSchemas;
        if (contextProps.isDeferredTools()) {
            toolSchemas = tools.coreToolsOf(ToolSurface.CHAT, allow);
            // KV-Cache 关键不变量：read_context_source 固定在核心前缀末尾、所有延迟工具之前！
            // 这样轮中 load_tools 向尾部追加新工具，下轮重建时顺序完全一致 [core..., read_context_source, sticky...]，绝不翻转击穿前缀缓存！
            if (plannedQuery != null) {
                toolSchemas.add(ChatContextSources.schema(om));
            }
            List<String> stickyNames = stickyDeferredNames(row.id());
            if (!stickyNames.isEmpty()) {
                tools.loadTools(toolSchemas, ToolSurface.CHAT, allow, stickyNames, null);
            }
            String catalog = tools.deferredCatalog(ToolSurface.CHAT, allow);
            if (!catalog.isBlank()) {
                systemBase = systemBase + "\n\n---\n\n" + catalog;
            }
        } else {
            toolSchemas = tools.toolsOf(ToolSurface.CHAT);
            if (toolSchemas != null && (temporary || !hasUser || !allowSceneTool || !allowHistory)) {
                toolSchemas = toolSchemas.deepCopy();
                for (int i = toolSchemas.size() - 1; i >= 0; i--) {
                    String name = toolSchemas.get(i).path("function").path("name").asText();
                    if (!allowSceneTool && cc.ginpika.rukksh.ai.core.tool.chat.ManageSceneTool.NAME.equals(name)) {
                        toolSchemas.remove(i);
                        continue;
                    }
                    if (tools.find(name).filter(allow.negate()).isPresent()) {
                        toolSchemas.remove(i);
                    }
                }
            }
            if (plannedQuery != null) {
                toolSchemas = toolSchemas == null ? om.createArrayNode() : toolSchemas.deepCopy();
                toolSchemas.add(ChatContextSources.schema(om));
            }
        }
        cc.ginpika.rukksh.ai.core.tool.ToolPurpose.attach(toolSchemas);
        if (toolSchemas != null && !toolSchemas.isEmpty()) {
            systemBase += "\n\n" + cc.ginpika.rukksh.ai.core.tool.ToolPurpose.GUIDANCE;
        }
        /* 身份上下文：创作类项目或带临时角色的 Scene 均按 FICTION 处理，避免剧情设定污染真实用户画像 */
        boolean narrative = (row.projectId() != null && !row.projectId().isBlank()
                && projects.isNarrative(row.projectId())) || isRoleplay(row.id());
        return new ContextRequest(target.model(), systemBase, row.id(),
                row.agentId(), row.projectId(), null,
                row.contextTrace(), userQuery,
                historyBudget(contextWindow, target, systemBase, toolSchemas), toolSchemas,
                ContextRequest.Surface.CHAT, MemoryIdentity.ofNarrative(narrative), temporary, preview);
    }

    /** 普通回复和子代理汇总共用会话归属，只有主控体接受会话级全局人格覆盖。 */
    static String systemFor(AgentPromptService peerPrompts, HubRow row, String promptId) {
        String agentId = ChatSessionService.ownerOf(row.agentId());
        return AgentDirectory.isBuiltin(agentId)
                ? peerPrompts.builtinSystem(promptId)
                : peerPrompts.system(agentId);
    }

    private int historyBudget(int contextWindow, ModelTarget target, String systemBase, ArrayNode toolSchemas) {
        long used = contextProps.outputReserve(target) + SAFETY_TOKENS
                + TokenUsageService.estimateTokens(systemBase)
                + TokenUsageService.estimateTokens(toolSchemas == null ? "" : toolSchemas.toString());
        return (int) Math.max(0, contextWindow - used);
    }

    private String latestUserText(HubRow row) {
        List<MessageRow> rows = messages.listBySession(row.id());
        for (int i = rows.size() - 1; i >= 0; i--) {
            if ("user".equals(rows.get(i).role())) {
                return rows.get(i).content();
            }
        }
        return "";
    }
}
