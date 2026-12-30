package cc.ginpika.rukksh.agent.group;

import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.agent.chat.ChatToolDispatcher;
import cc.ginpika.rukksh.agent.chat.ChatTraceCodec;
import cc.ginpika.rukksh.agent.chat.SessionEventBus;
import cc.ginpika.rukksh.agent.group.GroupContextAssembler.AssembledTurn;
import cc.ginpika.rukksh.agent.group.GroupSessionStore.CompactionStage;
import cc.ginpika.rukksh.agent.group.GroupSessionStore.GroupMessageRow;
import cc.ginpika.rukksh.agent.group.GroupSessionStore.GroupRow;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentStore.AgentRow;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.agent.runtime.TurnControl;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.ai.computer.terminal.TerminalService;
import cc.ginpika.rukksh.ai.core.AgentScope;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.tool.LoadToolsTool;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolSurface;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.runtime.AgentActivitySource;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectWorkspaceService;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.stats.TokenUsageService;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 统一多智能体群聊编排引擎（Grok 风格）：
 * <ul>
 *   <li>直接复用 {@link AgentRuntime}（唯一 {@code ModelLoop} + 并行只读 {@code ToolBatch} + 32K 工具输出截断）；</li>
 *   <li>直接复用 {@link ChatToolDispatcher} 与统一记忆管道（{@link MemoryIngest}），群聊结论自然沉淀进共享项目 Graph Memory；</li>
 *   <li>支持 {@code @成员名} 显式点名 + {@code auto} 动态选人 + 成员间接力（受 {@code maxHops} 护栏保护）+ finish_turn 静默让过；</li>
 *   <li>支持人类随时打断（{@link #stop(String)}）与自动异步 Epoch 上下文压缩。</li>
 * </ul>
 */
@Service
public class GroupChatService implements AgentActivitySource {

    private static final Logger log = LoggerFactory.getLogger(GroupChatService.class);

    /** 流式过程回调契约（纯应用层接口，零 Web/Servlet 耦合） */
    public interface StreamListener {
        default void onSession(String sessionId) {}
        default void onUserMessage(GroupDtos.GroupMessageView message) {}
        default void onSpeakerStart(String peerId, String peerName, String avatar, String role) {}
        default void onReasoning(String peerId, String delta) {}
        default void onContent(String peerId, String delta) {}
        default void onTool(String peerId, String name, String args) {}
        default void onExpression(String peerId, String expression) {}
        default void onRound(String peerId) {}
        default void onProgress(GroupDtos.GroupMessageView message) {}
        default void onSpeakerEnd(GroupDtos.GroupMessageView message) {}
        default void onPass(String peerId, String peerName) {}
        default void onDone(GroupDtos.TurnResult result) {}
        default void onError(String message) {}
    }


    private static final class ActiveRun {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
        volatile String currentSpeaker;
        volatile OpenAiChatClient.CallControl currentControl;

        synchronized void cancel() {
            cancelled.set(true);
            OpenAiChatClient.CallControl ctl = currentControl;
            if (ctl != null) {
                ctl.cancel();
            }
        }
    }

    private final TaskStore tasks;
    private final GroupSessionStore store;
    private final AgentDirectory agents;
    private final GroupFloorScheduler scheduler;
    private final GroupContextAssembler assembler;
    private final AgentRuntime runtime;
    private final ChatToolDispatcher toolDispatcher;
    private final ToolRegistry toolRegistry;
    private final TerminalService terminal;
    private final SettingsService settings;
    private final OpenAiChatClient chatClient;
    private final ObjectMapper om;

    private MemoryIngest memoryIngest;
    private cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore memoryRetractions;
    private cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder toolExecs;
    private ProjectWorkspaceService workspaceService;
    private SessionEventBus sessionEvents;

    private final ConcurrentHashMap<String, ActiveRun> activeRuns = new ConcurrentHashMap<>();
    /** 群聊与单聊共用名册，只计正在生成的发言者。 */
    @Override
    public List<Activity> activities(String owner, String sessionId) {
        return activeRuns.entrySet().stream()
                .filter(entry -> sessionId == null || sessionId.equals(entry.getKey()))
                .map(entry -> entry.getValue().currentSpeaker)
                .filter(java.util.Objects::nonNull)
                .map(id -> new Activity(id, 0, 1, 0)).toList();
    }

    private final Set<String> compacting = ConcurrentHashMap.newKeySet();
    private final ExecutorService asyncPool = Executors.newVirtualThreadPerTaskExecutor();

    public GroupChatService(GroupSessionStore store, AgentDirectory agents, GroupFloorScheduler scheduler,
                            GroupContextAssembler assembler, AgentRuntime runtime,
                            ChatToolDispatcher toolDispatcher, ToolRegistry toolRegistry,
                            TerminalService terminal, SettingsService settings,
                            OpenAiChatClient chatClient, ObjectMapper om, TaskStore tasks) {
        this.tasks = tasks;
        this.store = store;
        this.agents = agents;
        this.scheduler = scheduler;
        this.assembler = assembler;
        this.runtime = runtime;
        this.toolDispatcher = toolDispatcher;
        this.toolRegistry = toolRegistry;
        this.terminal = terminal;
        this.settings = settings;
        this.chatClient = chatClient;
        this.om = om;
    }

    @Autowired(required = false)
    public void setMemoryIngest(MemoryIngest memoryIngest) {
        this.memoryIngest = memoryIngest;
    }

    @Autowired
    public void setMemoryRetractions(cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore memoryRetractions) {
        this.memoryRetractions = memoryRetractions;
    }

    @Autowired(required = false)
    public void setToolExecs(cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder toolExecs) {
        this.toolExecs = toolExecs;
    }

    @Autowired(required = false)
    public void setWorkspaceService(ProjectWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @Autowired(required = false)
    public void setSessionEvents(SessionEventBus sessionEvents) {
        this.sessionEvents = sessionEvents;
    }

    // ---------- 会话管理 ----------

    public List<GroupDtos.GroupView> listGroups() {
        return store.listAll().stream().map(this::toView).toList();
    }

    public GroupDtos.GroupView getGroup(String id) {
        return toView(requireGroup(id));
    }

    public GroupDtos.GroupView createGroup(GroupDtos.CreateGroupRequest req) {
        List<String> memberIds = resolveRequestedMemberIds(req == null ? null : req.memberIds());
        GroupRow row = store.create(
                req == null ? null : req.title(),
                memberIds,
                req == null ? null : req.projectId(),
                req == null ? null : req.modelId(),
                req == null ? null : req.routingMode(), req != null && req.memoryOff());
        return toView(row);
    }

    public GroupDtos.GroupView updateGroup(String id, GroupDtos.UpdateGroupRequest req) {
        requireGroup(id);
        if (req == null) {
            return getGroup(id);
        }
        List<String> members = req.memberIds() == null ? null : resolveRequestedMemberIds(req.memberIds());
        return exclusively(id, () -> toView(store.update(id, req.title(), members, req.projectId(), req.modelId(), req.routingMode())));
    }

    public void deleteGroup(String id) {
        exclusively(id, () -> {
            if (!store.delete(id)) throw new DomainException(DomainException.ErrorKind.NOT_FOUND, "群聊不存在: " + id);
            return null;
        });
    }

    public List<GroupDtos.GroupMessageView> page(String id, Long before, int limit) {
        requireGroup(id);
        return store.page(id,before,limit).stream().map(this::toMessageView).toList();
    }

    public List<GroupDtos.GroupMessageView> listMessages(String id) {
        requireGroup(id);
        return store.listMessages(id).stream().map(this::toMessageView).toList();
    }

    public GroupDtos.MessageContextView messageContext(String sessionId, long messageId) {
        requireGroup(sessionId);
        return new GroupDtos.MessageContextView(messageId,
                store.messageContext(sessionId, messageId).orElse(null));
    }

    public int rewind(String sessionId, long fromMessageId) {
        return rewind(sessionId, fromMessageId, null);
    }

    public int rewind(String sessionId, long fromMessageId, Long expectedLast) {
        requireGroup(sessionId);
        return exclusively(sessionId, () -> store.rewind(sessionId, fromMessageId, expectedLast, discarded -> {
                if (memoryRetractions != null) {
                    var delegated = tasks.idsWithDelegates(sessionId, List.of(), discarded.turns());
                    var turns = new ArrayList<>(discarded.turns());
                    for (long id : delegated) turns.add("task:" + id);
                    memoryRetractions.retractChat(sessionId, discarded.messages(), delegated, turns, discarded.fromTime());
                    for (long id : delegated) tasks.setCheckpoint(id, null);
                }
            }));
    }

    private <T> T exclusively(String sessionId, Supplier<T> operation) {
        var reservation = new ActiveRun();
        claim(sessionId, reservation);
        try {
            return operation.get();
        } finally {
            activeRuns.remove(sessionId, reservation);
            reservation.done.complete(null);
        }
    }

    public boolean isRunning(String sessionId) {
        return activeRuns.containsKey(sessionId);
    }

    private void claim(String id, ActiveRun next) {
        if (activeRuns.putIfAbsent(id, next) != null) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "群聊正在更新，请稍后重试");
        }
    }

    public GroupDtos.CompactResult compact(String sessionId, String modelOverride) {
        return compact(sessionId, modelOverride, false);
    }

    private GroupDtos.CompactResult compact(String sessionId, String modelOverride, boolean automatic) {
        GroupRow group = requireGroup(sessionId);
        CompactionStage prev = store.readStage(group.contextStage());
        List<GroupMessageRow> history = store.timeline(sessionId, prev == null ? 0 : prev.cutoffMessageId());
        var resolved = resolveModel(modelOverride != null && !modelOverride.isBlank() ? modelOverride : group.modelId());
        CompactionStage next = assembler.compactMessages(history, prev, resolved.target(), resolved.contextWindow(),
                automatic, () -> store.findById(sessionId).filter(now -> now.revision() == group.revision()
                        && java.util.Objects.equals(now.contextStage(), group.contextStage())).isPresent());
        if (next == null) {
            return new GroupDtos.CompactResult(sessionId, false, 0,
                    prev == null ? 0L : prev.cutoffMessageId());
        }
        if (!store.saveCompactionStage(group, next)) {
            return new GroupDtos.CompactResult(sessionId, false, 0, 0L);
        }
        return new GroupDtos.CompactResult(sessionId, true, next.compactedCount(), next.cutoffMessageId());
    }

    public boolean stop(String sessionId) {
        ActiveRun run = activeRuns.get(sessionId);
        if (run == null) {
            return false;
        }
        run.cancel();
        return true;
    }

    /** 取消正在进行的群聊轮次并短暂等待其收尾，防止相邻两轮消息并发交错落库 */
    private void stopAndAwait(String sessionId) {
        ActiveRun prev = activeRuns.get(sessionId);
        if (prev == null) {
            return;
        }
        prev.cancel();
        try {
            prev.done.get(3, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "上一轮仍在收尾");
        }
    }

    // ---------- 群聊核心发言与调度 ----------

    /**
     * 向群聊发送一条用户消息并执行多 Agent 协同应答（同步阻塞执行，调用方可放虚拟线程以支持 SSE 推流）。
     */
    public GroupDtos.TurnResult sendMessage(String sessionId, GroupDtos.SendRequest req, StreamListener listener) {
        return sendMessage(sessionId, req, listener, ClientEnvironmentTool.Snapshot.EMPTY);
    }

    public GroupDtos.TurnResult sendMessage(String sessionId, GroupDtos.SendRequest req, StreamListener listener,
                                             ClientEnvironmentTool.Snapshot environment) {
        StreamListener sink = listener == null ? new StreamListener() {} : listener;
        String input = req == null || req.input() == null ? "" : req.input().strip();
        if (input.isEmpty()) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "消息内容不能为空");
        }
        // 若该群仍有上一轮在跑，先优雅打断并等待收尾，再接力最新人类发言
        stopAndAwait(sessionId);
        ActiveRun active = new ActiveRun();
        claim(sessionId, active);
        try {
            GroupRow group = requireGroup(sessionId);
            List<AgentRow> roster = resolveMembers(group);
            if (roster.isEmpty()) {
                throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "群聊中暂无可用成员，请先添加成员");
            }

            String fallbackModelId = (req != null && req.modelId() != null && !req.modelId().isBlank())
                    ? req.modelId().strip() : group.modelId();
            String routingMode = (req != null && req.routingMode() != null && !req.routingMode().isBlank())
                    ? GroupSessionStore.normalizeRouting(req.routingMode()) : group.routingMode();
            int maxHops = GroupFloorScheduler.clampMaxHops(req == null ? null : req.maxHops());

            sink.onSession(sessionId);
            // 1. 持久化用户消息 & 自动补齐首条标题
            long userMsgId = store.insertMessage(sessionId, "user", null, null, input,
                    null, null, null, null, null);
            store.setTitleIfAbsent(sessionId, abbreviateTitle(input));
            GroupMessageRow userRow = new GroupMessageRow(userMsgId, sessionId, "user", null, null,
                    input, null, null, null, null, null, System.currentTimeMillis());
            sink.onUserMessage(toMessageView(userRow));

            var initialStage = store.readStage(requireGroup(sessionId).contextStage());
            List<GroupMessageRow> history = new ArrayList<>(store.timeline(sessionId, initialStage == null ? 0 : initialStage.cutoffMessageId()));
            var routerModel = resolveModel(fallbackModelId);

            // 2. Grok 风格初始选人（@提及优先 → auto/all/round_robin/mention）
            List<AgentRow> initial = scheduler.selectInitialSpeakers(
                    routingMode, input, roster, history.stream().filter(row -> !SpeakTool.KIND.equals(row.kind())).toList(),
                    routerModel.target(), chatClient);
            Deque<AgentRow> queue = new ArrayDeque<>(initial);
            int initialRemaining = initial.size();
            boolean allowAllInitial = "all".equals(routingMode);
            Map<String, Integer> speakCounts = new HashMap<>();
            List<String> spokenOrder = new ArrayList<>();
            int speeches = 0;
            int hops = 0;
            ContextPlan.ReplayBudget replay = null;

            // 3. 逐位上麦，共用唯一 AgentRuntime 内核
            while (!queue.isEmpty() && !active.cancelled.get()) {
                AgentRow speaker = queue.poll();
                if (speaker == null) {
                    continue;
                }
                boolean fromInitial = initialRemaining > 0;
                if (fromInitial) {
                    initialRemaining--;
                }
                if (!(fromInitial && allowAllInitial) && hops >= maxHops && speeches > 0) {
                    break;
                }

                GroupRow latestGroup = store.findById(sessionId).orElse(group);
                CompactionStage stage = store.readStage(latestGroup.contextStage());
                String effectiveModelId = (speaker.modelId() != null && !speaker.modelId().isBlank())
                        ? speaker.modelId() : fallbackModelId;
                var resolved = resolveModel(effectiveModelId);

                String turnId = "group:" + sessionId + ":" + userMsgId + ":" + speaker.id() + ":" + UUID.randomUUID();
                store.linkTurn(sessionId, userMsgId, turnId);
                AssembledTurn assembled = assembler.assemble(
                        latestGroup, speaker, roster, history, stage, resolved.target(), input, turnId,
                        resolved.contextWindow());

                sink.onSpeakerStart(speaker.id(), speaker.name(), speaker.avatar(), speaker.role());

                AgentRuntime.RunState runState = new AgentRuntime.RunState();
                OpenAiChatClient.CallControl control = new OpenAiChatClient.CallControl();
                active.currentControl = control;
                if (active.cancelled.get()) {
                    control.cancel();
                    break;
                }

                StringBuilder partialContent = new StringBuilder();
                TurnControl decision = new TurnControl(TurnControl.Mode.GROUP, roster.stream().map(AgentRow::id)
                        .filter(id -> !id.equals(speaker.id())).collect(java.util.stream.Collectors.toSet()));
                runState.enableControl(decision);
                AgentRuntime.ToolDispatch dispatch = buildToolDispatch(speaker, latestGroup, assembled, input, environment,
                        (text, face) -> {
                            if (text == null) {
                                if (active.cancelled.get()) return false;
                                sink.onExpression(speaker.id(), face);
                                return true;
                            }
                            GroupMessageRow progress;
                            synchronized (active) {
                                if (active.cancelled.get()) return false;
                                long id = store.insertMessage(sessionId, "peer", speaker.id(), speaker.name(),
                                        text, null, null, null, SpeakTool.KIND, null);
                                if (id <= 0) throw new IllegalStateException("群聊进展消息保存失败");
                                progress = new GroupMessageRow(id, sessionId, "peer", speaker.id(), speaker.name(),
                                        text, null, null, null, SpeakTool.KIND, null, System.currentTimeMillis());
                                history.add(progress);
                                partialContent.setLength(0);
                            }
                            sink.onProgress(toMessageView(progress));
                            if (face != null && !active.cancelled.get()) sink.onExpression(speaker.id(), face);
                            return true;
                        });
                AgentRuntime.Listener rtListener = new AgentRuntime.Listener() {
                    @Override
                    public void round(int round) {
                        if (active.cancelled.get()) {
                            throw new CancellationException("用户已停止群聊发言");
                        }
                        partialContent.setLength(0);
                        if (round > 0) sink.onRound(speaker.id());
                    }

                    @Override
                    public void retrying(int round, int retry, int max, long delayMs, RuntimeException error) {
                        partialContent.setLength(0);
                        log.warn("群聊成员 {} 第 {} 轮重试（{}/{}）：{}", speaker.name(), round, retry, max, error.getMessage());
                    }

                    @Override
                    public OpenAiChatClient.DeltaListener deltaListener(int round) {
                        return (reasoning, content) -> {
                            if (active.cancelled.get()) {
                                return;
                            }
                            if (reasoning != null && !reasoning.isEmpty()) {
                                sink.onReasoning(speaker.id(), reasoning);
                            }
                            if (content != null && !content.isEmpty()) {
                                partialContent.append(content);
                                sink.onContent(speaker.id(), content);
                            }
                        };
                    }

                    @Override
                    public void tool(String name, String args) {
                        if (!SpeakTool.handles(name)) sink.onTool(speaker.id(), name, args);
                    }
                };

                String replyText = null;
                boolean cancelledMidTurn = false;
                active.currentSpeaker = speaker.id();
                try {
                    AgentRuntime.Result result = AgentScope.run(speaker.id(), () ->
                            MemoryScopeCtx.run(assembled.exec(), () -> runtime.run(new AgentRuntime.Spec(
                                    resolved.target(), TokenUsageService.SOURCE_CHAT, assembled.body(),
                                    dispatch, rtListener, runState, null, assembled, control, 0))));
                    replyText = result.content();
                } catch (CancellationException stopped) {
                    cancelledMidTurn = true;
                    replyText = partialContent.toString();
                } finally {
                    active.currentSpeaker = null;
                }

                if (!cancelledMidTurn && decision.silent()) {
                    sink.onPass(speaker.id(), speaker.name());
                    continue;
                }
                if (!cancelledMidTurn && decision.recipient()!=null) sink.onContent(speaker.id(), replyText);
                if (replyText == null || replyText.isBlank()) {
                    if (cancelledMidTurn) {
                        break;
                    }
                    continue;
                }

                String cleanReply = replyText.strip();
                String traceJson = ChatTraceCodec.writeTrace(om, runState.trace());
                String roundsJson = ChatTraceCodec.writeRounds(om, runState.toolRounds());
                String callsJson = ChatTraceCodec.writeCalls(om, runState.llmCalls());

                long msgId = store.insertMessage(sessionId, "peer", speaker.id(), speaker.name(),
                        cleanReply, runState.reasoning(), traceJson, roundsJson, null, callsJson);
                GroupMessageRow savedRow = new GroupMessageRow(msgId, sessionId, "peer", speaker.id(),
                        speaker.name(), cleanReply, runState.reasoning(), traceJson, roundsJson,
                        null, callsJson, System.currentTimeMillis());
                history.add(savedRow);
                replay = assembled.plan().replayBudget(cleanReply);
                speakCounts.merge(speaker.id(), 1, Integer::sum);
                spokenOrder.add(speaker.id());
                speeches++;
                hops++;

                sink.onSpeakerEnd(toMessageView(savedRow));

                // 接入统一记忆提炼：使用标准 JSON MemoryEvidence.ref，确保撤回/溯源可解析
                if (!latestGroup.memoryOff() && memoryIngest != null && !cancelledMidTurn) {
                    try {
                        String evidenceRef = cc.ginpika.rukksh.ai.memory.MemoryEvidence.merge(
                                cc.ginpika.rukksh.ai.memory.MemoryEvidence.userInput(userMsgId, input, userRow.createdAt()),
                                cc.ginpika.rukksh.ai.memory.MemoryEvidence.ref(
                                        "chat_message", msgId, null, savedRow.createdAt()));
                        memoryIngest.tap(sessionId, assembled.exec(), input, cleanReply, evidenceRef);
                    } catch (RuntimeException e) {
                        log.debug("群聊记忆提炼旁路忽略：{}", e.getMessage());
                    }
                }

                if (cancelledMidTurn || active.cancelled.get()) {
                    break;
                }

                // 若当前成员明确请求接力且队列为空，则在 maxHops 内接力
                if (queue.isEmpty()) {
                    scheduler.selectNextHandoff(speaker.id(), decision.recipient(), roster, speakCounts, hops, maxHops)
                            .ifPresent(queue::add);
                }
            }

            // 4. 异步非阻塞 Epoch 压缩检查（避免阻塞本次群聊收尾）
            if (replay != null && !active.cancelled.get()) {
                scheduleAutoCompactionIfNeeded(sessionId, history, replay, fallbackModelId);
            }

            if (sessionEvents != null) {
                sessionEvents.publish(new SessionEventBus.Event(sessionId,
                        SessionEventBus.KIND_DELIVERED, false, store.findById(sessionId).map(GroupRow::title).orElse(null)));
            }

            GroupDtos.TurnResult turnResult = new GroupDtos.TurnResult(
                    sessionId, userMsgId, spokenOrder, speeches, active.cancelled.get());
            sink.onDone(turnResult);
            return turnResult;
        } catch (RuntimeException e) {
            sink.onError(e.getMessage() == null ? "群聊执行失败" : e.getMessage());
            throw e;
        } finally {
            activeRuns.remove(sessionId, active);
            active.done.complete(null);
        }
    }

    private AgentRuntime.ToolDispatch buildToolDispatch(AgentRow speaker, GroupRow group,
                                                        AssembledTurn assembled, String userInput,
                                                        ClientEnvironmentTool.Snapshot environment,
                                                        java.util.function.BiPredicate<String, String> progress) {
        Set<String> allowedTerminals = new LinkedHashSet<>(agents.declaredTerminals(speaker));
        String actorId = UserScope.get();
        return new AgentRuntime.ToolDispatch() {
            @Override
            public String run(JsonNode originalCall) {
                JsonNode call = cc.ginpika.rukksh.ai.core.tool.ToolPurpose.strip(originalCall);
                String name = call.path("function").path("name").asText("");
                if (!ToolRegistry.exposed(assembled.body(),name)) return ToolResult.denied("工具未加载或当前群聊不可用");
                if (SpeakTool.handles(name)) {
                    Supplier<ToolResult> send = () -> SpeakTool.send(om, call, progress);
                    if (ExpressTool.NAME.equals(name)) return send.get().content();
                    return toolExecs == null ? send.get().content()
                            : toolExecs.recordResult(group.id(), null, null, call, send);
                }
                if (ChatToolDispatcher.handlesWorkTool(name) && !group.memoryOff()) {
                    Supplier<ToolResult> work = () -> toolDispatcher.workResult(call, actorId, environment.zone(),
                            basis -> userInput != null && userInput.contains(basis));
                    return toolExecs == null ? work.get().content()
                            : toolExecs.recordResult(group.id(), null, null, call, work);
                }
                if (toolExecs != null && !group.memoryOff()
                        && cc.ginpika.rukksh.coding.integration.CodingTaskTool.NAME.equals(name)) {
                    return toolExecs.recordResult(group.id(),null,null,call,
                            () -> toolDispatcher.dispatch(call,null,group.id()));
                }
                if (TerminalService.handles(name) && toolExecs != null) {
                    return toolExecs.recordResult(group.id(), null, null, call, () ->
                            workspaceService != null && group.projectId() != null && !group.projectId().isBlank()
                                    ? workspaceService.projectResult(call, group.projectId(), allowedTerminals, terminal)
                                    : terminal.run(call, TerminalService.SOURCE_CHAT, allowedTerminals));
                }
                Supplier<String> exec = ClientEnvironmentTool.NAME.equals(name)
                        ? environment::json : () -> executeGroupTool(
                        name, call, group, assembled, allowedTerminals);
                if (toolExecs != null) {
                    return toolExecs.record(group.id(), null, null, call, exec);
                }
                return exec.get();
            }

            @Override
            public boolean parallelizable(String name) {
                return toolRegistry.isParallelizable(name);
            }
        };
    }

    private String executeGroupTool(String name, JsonNode call, GroupRow group, AssembledTurn assembled,
                                    Set<String> allowedTerminals) {
        if (LoadToolsTool.NAME.equals(name)) {
            return handleLoadTools(call, assembled);
        }
        if (group.memoryOff() && (cc.ginpika.rukksh.agent.chat.ChatToolPolicy.requiresMemory(name)
                        || toolRegistry.find(name).filter(cc.ginpika.rukksh.agent.chat.ChatToolPolicy::requiresMemory).isPresent())) {
            return "当前群聊已开启「本次不记入记忆」，已阻止记忆或跨任务操作。";
        }
        if (TerminalService.handles(name)) {
            if (workspaceService != null && group.projectId() != null && !group.projectId().isBlank()) {
                return workspaceService.terminalForProject(call, group.projectId(), allowedTerminals, terminal);
            }
            return terminal.run(call, TerminalService.SOURCE_CHAT, allowedTerminals).content();
        }
        // batchRunId 传 null，让 SubagentService 自建自收批次，避免未登记 UUID 泄漏 pending/batchHub
        return toolDispatcher.runTool(call, null, group.id());
    }

    private String handleLoadTools(JsonNode call, AssembledTurn assembled) {
        try {
            JsonNode args = om.readTree(call.path("function").path("arguments").asText("{}"));
            List<String> names = new ArrayList<>();
            for (JsonNode n : args.path("names")) {
                if (n.isTextual() && !n.asText().isBlank()) {
                    names.add(n.asText().strip());
                }
            }
            String query = args.path("query").asText("");
            ArrayNode bodyTools = assembled.body().withArray("tools");
            String loaded = toolRegistry.loadTools(bodyTools, ToolSurface.CHAT,
                    assembled.toolFilter(), names, query.isBlank() ? null : query.strip());
            cc.ginpika.rukksh.ai.core.tool.ToolPurpose.attach(bodyTools);
            return loaded;
        } catch (Exception e) {
            return "load_tools 失败：" + e.getMessage();
        }
    }

    private void scheduleAutoCompactionIfNeeded(String sessionId, List<GroupMessageRow> history,
                                                ContextPlan.ReplayBudget replay, String modelId) {
        CompactionStage stage = store.findById(sessionId)
                .map(r -> store.readStage(r.contextStage())).orElse(null);
        long cutoff = stage == null ? 0L : stage.cutoffMessageId();
        int activeCount = (int) history.stream().filter(m -> m.id() > cutoff && !"event".equals(m.role())).count();
        if (!assembler.shouldAutoCompact(replay, activeCount)) {
            return;
        }
        if (!compacting.add(sessionId)) {
            return;
        }
        asyncPool.submit(() -> {
            try {
                compact(sessionId, modelId, true);
            } catch (Exception e) {
                log.warn("群聊 {} 自动上下文压缩失败：{}", sessionId, e.getMessage());
            } finally {
                compacting.remove(sessionId);
            }
        });
    }

    private GroupRow requireGroup(String id) {
        return store.findById(id)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "群聊不存在: " + id));
    }

    private List<String> resolveRequestedMemberIds(List<String> requested) {
        List<AgentRow> all = agents.peers();
        if (requested == null || requested.isEmpty()) {
            return all.stream().map(AgentRow::id).toList();
        }
        Set<String> validIds = all.stream().map(AgentRow::id)
                .collect(java.util.stream.Collectors.toSet());
        List<String> filtered = requested.stream()
                .filter(id -> id != null && validIds.contains(id.strip()))
                .map(String::strip)
                .distinct()
                .toList();
        if (filtered.isEmpty()) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "请至少选择一位有效的群成员");
        }
        return filtered;
    }

    private List<AgentRow> resolveMembers(GroupRow group) {
        List<AgentRow> all = agents.peers();
        if (group.memberIds() == null || group.memberIds().isEmpty()) {
            return all;
        }
        Map<String, AgentRow> byId = new HashMap<>();
        for (AgentRow a : all) {
            byId.put(a.id(), a);
        }
        List<AgentRow> ordered = new ArrayList<>();
        for (String id : group.memberIds()) {
            AgentRow row = byId.get(id);
            if (row != null) {
                ordered.add(row);
            }
        }
        return ordered.isEmpty() ? all : ordered;
    }

    private SettingsService.ResolvedModel resolveModel(String modelId) {
        return SettingsService.ResolvedModel.resolve(settings, modelId);
    }

    private GroupDtos.GroupView toView(GroupRow row) {
        List<AgentRow> members = resolveMembers(row);
        List<GroupDtos.MemberBrief> briefs = members.stream()
                .map(m -> new GroupDtos.MemberBrief(m.id(), m.name(), m.avatar(), m.role(),
                        m.roleColor(), m.modelId()))
                .toList();
        List<String> ids = members.stream().map(AgentRow::id).toList();
        boolean hasStage = store.readStage(row.contextStage()) != null;
        var messages = store.messageStats(row);
        return new GroupDtos.GroupView(row.id(), row.title(), row.projectId(), row.modelId(),
                row.routingMode(), ids, briefs, messages.count(), hasStage,
                activeRuns.containsKey(row.id()), row.createdAt(), row.updatedAt(), row.memoryOff(),
                messages.lastInteractionAt());
    }

    private GroupDtos.GroupMessageView toMessageView(GroupMessageRow row) {
        return new GroupDtos.GroupMessageView(row.id(), row.sessionId(), row.role(), row.peerId(),
                row.peerName(), row.content(), row.reasoning(),
                ChatTraceCodec.readTrace(om, row.trace()), row.kind(), row.createdAt());
    }

    private static String abbreviateTitle(String input) {
        String singleLine = input.replaceAll("\\s+", " ").strip();
        return singleLine.length() <= 32 ? singleLine : singleLine.substring(0, 32) + "…";
    }
}
