package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;
import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.agent.chat.ChatStream.ChatCancelledException;
import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.context.ContextPlan;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.runtime.AgentRuntime;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionRecorder;
import cc.ginpika.rukksh.ai.core.AgentScope;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.tool.ToolRegistry;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.chat.RequestUserInputTool;
import cc.ginpika.rukksh.ai.core.tool.doc.FetchWebTool;
import cc.ginpika.rukksh.ai.core.tool.doc.ReadDocumentTool;
import cc.ginpika.rukksh.ai.core.tool.doc.WebBrowserTool;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.tool.subagent.DelegateSubagentTool;
import cc.ginpika.rukksh.ai.core.tool.subagent.ReadSubagentRunTool;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.chat.turn.TurnTrigger;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.ModelReasoning;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.project.ProjectStore;
import cc.ginpika.rukksh.stats.TokenUsageService;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore.MessageRow;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore.HubRow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 单次会话执行：协调任务、流式过程、停止与结果落库；模型循环由 AgentRuntime 执行。 */
@Service
public class ChatTurnRunner implements ChatExecution {

    private static final Logger log = LoggerFactory.getLogger(ChatTurnRunner.class);

    private static final int TITLE_MAX = 20;

    private static final Set<String> SUBAGENT_TOOLS = Set.of(
            DelegateSubagentTool.NAME, ReadSubagentRunTool.NAME);

    private final AgentRuntime runtime;
    private final ToolExecutionRecorder toolExecs;
    private final SettingsService settings;
    private final HubSessionStore sessions;
    private final ChatMessageStore messages;
    private final ObjectMapper om;
    private final ToolRegistry tools;
    private final SubagentToolPort subagent;
    private final MemoryWriter memory;
    private final ProjectStore projects;
    private final ChatTaskRunner chatTasks;
    private final TurnStore turnStore;
    private final SessionTodoService todo;
    private final ChatContextService chatContext;
    private final ChatToolDispatcher toolDispatcher;
    private final ChatTurnCompletion completion;
    private ChatContextSources contextSources;
    private ChatContextManifests contextManifests;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ChatCompactionService compaction;
    private final ChatLiveStore live;
    private final ConcurrentHashMap<String, ChatSteering> activeSteering = new ConcurrentHashMap<>();

    /* 下面这些 public 方法与几个常量同为一组「可替换点」（见 {@link ChatExecution}）：首页对话用
       本类自己的实现；多智能体那条流实现同一个接口、换成自己的落点与组装方式，但整条生成过程
       （工具往返、trace、停止标志）一字不改地复用。 */

    private record StopHandle(AtomicBoolean flag, OpenAiChatClient.CallControl control) {
        void stop() {
            flag.set(true);
            control.cancel();
        }
    }

    private final ConcurrentHashMap<String, Set<StopHandle>> activeStops = new ConcurrentHashMap<>();
    private final ThreadLocal<StopHandle> currentStop = new ThreadLocal<>();

    public void setCompaction(ChatCompactionService compaction) {
        this.compaction = compaction;
    }

    public ChatTurnRunner(AgentRuntime runtime,
            ToolExecutionRecorder toolExecs,
            SettingsService settings,
            HubSessionStore sessions,
            ChatMessageStore messages,
            ObjectMapper om,
            ToolRegistry tools,
            SubagentToolPort subagent,
            MemoryWriter memory,
            ProjectStore projects,
            ChatTaskRunner chatTasks,
            TurnStore turnStore,
            SessionTodoService todo,
            ChatContextService chatContext,
            ChatToolDispatcher toolDispatcher,
            ChatTurnCompletion completion, ChatLiveStore live) {
        this.live = live;
        this.runtime = runtime;
        this.toolExecs = toolExecs;
        this.settings = settings;
        this.sessions = sessions;
        this.messages = messages;
        this.om = om;
        this.tools = tools;
        this.subagent = subagent;
        this.memory = memory;
        this.projects = projects;
        this.chatTasks = chatTasks;
        this.turnStore = turnStore;
        this.todo = todo;
        this.chatContext = chatContext;
        this.toolDispatcher = toolDispatcher;
        this.completion = completion;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setContextPilot(ChatContextSources sources, ChatContextManifests manifests) {
        this.contextSources = sources;
        this.contextManifests = manifests;
    }

    /** 回复与任务终态同事务发布。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactionManager(org.springframework.transaction.PlatformTransactionManager manager) {
        this.transactions = manager == null ? null
                : new org.springframework.transaction.support.TransactionTemplate(manager);
    }

    private org.springframework.transaction.support.TransactionTemplate transactions;

    public ChatDtos.ChatReply chat(String hubId, String input, String modelId, String promptId) {
        return chat(hubId, input, modelId, promptId, null);
    }

    public ChatDtos.ChatReply chat(String hubId, String input, String modelId, String promptId,
                                    String reasoningEffort) {
        return chat(hubId, input, modelId, promptId, reasoningEffort, null);
    }

    public ChatDtos.ChatReply chat(String hubId, String input, String modelId, String promptId,
                                    String reasoningEffort, String actorId) {
        return runChat(this, hubId, input, modelId, promptId, reasoningEffort, null, actorId);
    }

    public ChatDtos.ChatReply chatStream(String hubId, String input, String modelId, String promptId,
                                         ChatStream sink) {
        return chatStream(hubId, input, modelId, promptId, null, sink);
    }

    public ChatDtos.ChatReply chatStream(String hubId, String input, String modelId, String promptId,
                                         String reasoningEffort, ChatStream sink) {
        return chatStream(hubId, input, modelId, promptId, reasoningEffort, sink, List.of());
    }

    public ChatDtos.ChatReply chatStream(String hubId, String input, String modelId, String promptId,
                                         String reasoningEffort, ChatStream sink,
                                         List<ChatAttachments.Content> attachments) {
        return runChat(this, hubId, input, modelId, promptId, reasoningEffort, sink,
                sink == null ? null : sink.actorId(), attachments, ClientEnvironmentTool.Snapshot.EMPTY);
    }

    public ChatDtos.ChatReply chatStream(ChatExecution exec, String hubId, String input,
                                         String modelId, String promptId, ChatStream sink) {
        return runChat(exec, hubId, input, modelId, promptId, null, sink, null);
    }

    public boolean requestStop(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return false;
        }
        Set<StopHandle> handles = activeStops.get(hubId);
        if (handles == null || handles.isEmpty()) {
            return false;
        }
        /* 置位并立即取消底层 HTTP CallControl（含首包前等待与重试退避睡眠） */
        for (StopHandle handle : handles) {
            handle.stop();
        }
        subagent.cancelSession(hubId);
        ChatSteering steering = activeSteering.get(hubId);
        if (steering != null && steering.stopped()) {
            steering.close();
        }
        return true;
    }

    public long steer(String hubId, long messageId, String input, String actorId) {
        ChatSteering steering = activeSteering.get(hubId);
        if (steering == null) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "本轮回复已结束，请重新发送");
        }
        return steering.submit(messageId, actorId, input);
    }

    public boolean requestStop(String hubId, long messageId, String actorId) {
        ChatSteering steering = hubId == null ? null : activeSteering.get(hubId);
        return steering != null && steering.stop(messageId, actorId);
    }

    private StopHandle registerStop(String hubId) {
        StopHandle handle = new StopHandle(new AtomicBoolean(false), new OpenAiChatClient.CallControl());
        activeStops.computeIfAbsent(hubId, k -> ConcurrentHashMap.newKeySet()).add(handle);
        return handle;
    }

    /** Pause the other executions while allowing the caller to persist its question normally. */
    public void requestStopOthers(String hubId) {
        Set<StopHandle> handles = activeStops.get(hubId);
        if (handles != null) for (StopHandle handle : handles) {
            if (handle != currentStop.get()) handle.stop();
        }
        ChatSteering steering = activeSteering.get(hubId);
        if (steering != null && steering.stopped()) {
            steering.close();
        }
    }

    private static void ensureRunning(AtomicBoolean stopFlag) {
        if (stopFlag != null && stopFlag.get()) {
            throw new ChatCancelledException();
        }
    }

    private ChatDtos.ChatReply runChat(ChatExecution exec, String hubId, String input,
                                       String modelId, String promptId, String reasoningEffort, ChatStream sink,
                                       String actorId) {
        return runChat(exec, hubId, input, modelId, promptId, reasoningEffort, sink, actorId, List.of(), ClientEnvironmentTool.Snapshot.EMPTY);
    }

    public ChatDtos.ChatReply chatFromClient(ChatDtos.ChatRequest req, String input, String actorId,
                                             ChatStream sink, List<ChatAttachments.Content> attachments,
                                             ClientEnvironmentTool.Snapshot environment) {
        String sessionId = req.sessionId() == null || req.sessionId().isBlank() ? null : req.sessionId();
        return runChat(this, sessionId, input, req.modelId(), req.promptId(), req.reasoningEffort(),
                sink, actorId, attachments, environment);
    }

    private ChatDtos.ChatReply runChat(ChatExecution exec, String hubId, String input,
                                       String modelId, String promptId, String reasoningEffort, ChatStream sink,
                                       String actorId, List<ChatAttachments.Content> attachments,
                                       ClientEnvironmentTool.Snapshot environment) {
        HubRow row = exec.resolveOrCreate(hubId);
        if (exec == this && ("group".equals(row.mode()) || "multi-agent".equals(row.mode()))) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "请使用群聊专用的发送入口");
        }
        String requestedModel=modelId;
        if(exec==this && (modelId==null || modelId.isBlank())){modelId=chatContext.modelIdFor(row.agentId(),modelId);}
        var resolvedModel = SettingsService.ResolvedModel.resolve(settings, modelId);
        ModelTarget target = resolvedModel.target();
        if (target == null || !target.configured()) {
            throw new IllegalStateException(
                    "LLM 未配置：请在设置页添加模型，或在 .env 填写 "
                            + "LLM_BASE_URL / LLM_API_KEY / LLM_CHAT_MODEL");
        }
        if (!ChatAttachments.supportsImages(target.model()) && attachments.stream().anyMatch(ChatAttachments.Content::image)) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "当前模型不支持图片，请切换到支持图片的模型");
        }
        String effort = reasoningEffort == null || reasoningEffort.isBlank() ? null : reasoningEffort.strip();
        if (effort != null && !ModelReasoning.efforts(target.model(), target.apiFormat()).contains(effort)) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "该模型不支持所选的思考强度");
        }
        /* 在途锁（STEP 4）：同一会话同一时刻只允许一次生成。重复触发（双击发送 / 两个标签页同时发）
           在这里被后端挡住，不再单靠前端 sendingRef；被拒的这次不落库、不动历史。
           圆桌那条流自管节拍（singleFlight=false），不受此锁约束——保持旧行为零变化 */
        boolean locked = exec.singleFlight() && live.reserve(row.id());
        if (exec.singleFlight() && !locked) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,
                    "该会话正在生成中，请等它答完或先点停止。");
        }
        boolean steerable = exec == this && locked && sink != null && sink.steerable();
        StopHandle stopHandle = sink == null ? null : registerStop(row.id());
        long taskId = 0L;
        try {
            String taskAgentId = AgentScope.get() != null ? AgentScope.get() : agentOf(row);
            if (exec.taskTracked()) {
                taskId = chatTasks.begin(row.id(), taskAgentId, abbreviate(input), input);
            }
            return runChatInner(exec, row, target, resolvedModel.contextWindow(), input, modelId, requestedModel, promptId, effort,
                    sink, stopHandle, steerable, actorId, attachments, taskAgentId, taskId, environment);
        } catch (RuntimeException error) {
            // 覆盖输入、装配、模型、工具和回复结算。条件更新不会覆盖已提交的取消或成功。
            if (taskId > 0) {
                try { chatTasks.failed(taskId); }
                catch (RuntimeException cleanup) { error.addSuppressed(cleanup); }
            }
            throw error;
        } finally {
            if (steerable) {
                ChatSteering steering = activeSteering.remove(row.id());
                if (steering != null) {
                    steering.close();
                }
            }
            if (stopHandle != null) {
                activeStops.computeIfPresent(row.id(), (key, handles) -> {
                    handles.remove(stopHandle);
                    return handles.isEmpty() ? null : handles;
                });
            }
            /* 生成收尾（成功 / 取消 / 异常都走这里）：把该会话遗留的「进行中」收敛为「未开始」，
               于是清单不会因中断 / 超限长期卡在 in_progress（见 SessionTodoService#settle）。
               归属口径与写入侧一致：圆桌在外层设了成员作用域就用它，否则按会话绑定的 Agent */
            try {
                if (exec.settleTodosOnFinish()) {
                    todo.settle(row.id(), AgentScope.get() != null ? AgentScope.get() : agentOf(row));
                }
            } finally {
                if (locked) live.release(row.id());
            }
        }
    }

    private ChatDtos.ChatReply runChatInner(ChatExecution exec, HubRow row, ModelTarget target, int contextWindow,
                                            String input, String modelId, String requestedModel, String promptId,
                                            String reasoningEffort, ChatStream sink, StopHandle stopHandle,
                                            boolean steerable, String actorId, List<ChatAttachments.Content> attachments,
                                            String taskAgentId, long taskId, ClientEnvironmentTool.Snapshot environment) {
        AtomicBoolean stopFlag = stopHandle == null ? null : stopHandle.flag();
        OpenAiChatClient.CallControl callControl = stopHandle == null ? null : stopHandle.control();
        /* 记住本次使用的模型/提示词（会话级「…」菜单配置），下次进入该会话自动回显 */
        exec.rememberConfig(row, requestedModel, promptId);

        boolean plannedChat = exec == this && "ai".equals(row.mode()) && taskAgentId.equals(agentOf(row))
                && contextSources != null && contextManifests != null;
        /* R1：Turn 开始前捕获当前任务段——每个 Turn 归入开始时的任务段；任务段活动期间，
           临时角色与确认约束随装配进入，普通段与已结束任务段不默认回放。 */
        Long turnScene = plannedChat ? chatContext.activeSceneId(row.id()) : null;
        // The key travels with the messages when branching, where their database IDs are reassigned.
        String turnKey = (steerable || plannedChat) ? ChatMessageStore.STEER_TURN_PREFIX + UUID.randomUUID() : null;
        long userMsgId;
        if (!attachments.isEmpty()) {
            userMsgId = messages.insert(row.id(), "user", input, null, null, null, null, turnKey,
                    om.valueToTree(attachments).toString());
            recordMemoryMessage(row, userMsgId, "user", input);
        } else {
            userMsgId = turnKey != null ? recordChatMessage(row, "user", input, null, null, null, turnKey)
                    : exec.recordUserInput(row, input);
        }
        /* 这一轮的 Turn 落一行：提问与它的回答显式配对，并挂上刚开的会话任务（执行信封）。
           只对「提问 → 回答」成对的流写——圆桌的一次发言没有一条提问消息当触发端
           （人的话由 RoundtableTopicService 落，成员的发言是一段一段的），故它不记
           （见 ChatExecution#turnTracked）。回答还没出来，先只有触发端；答完（或取消）再补上输出端 */
        long turnId = exec.turnTracked()
                ? turnStore.begin(row.id(), TurnTrigger.Source.USER_INPUT, userMsgId,
                        taskId > 0 ? taskId : null, turnScene)
                : 0L;

        ChatSteering steering = steerable ? new ChatSteering(userMsgId, input, sink, stopFlag,
                (role, text) -> recordInterjection(row, role, text, turnKey, !plannedChat || "user".equals(role)))
                : null;
        if (steering == null && sink != null) {
            sink.meta(row.id(), userMsgId);
        }

        /* memory-v6 §4.2：本轮的记忆执行作用域——谁 × 哪个项目 / 会话 / 任务 × 身份上下文。
           在组装上下文（requestBody）之前就圈定：记忆注入与工具面读的是同一份作用域，
           并带上 turnId 供快照回放（§4.3）。创作项目或带临时角色的 Scene 均按 FICTION 隔离，避免污染画像。 */
        boolean narrative = row.projectId() != null && !row.projectId().isBlank()
                && projects.isNarrative(row.projectId());
        if (!narrative && exec == this) {
            Long currentScene = chatContext.activeSceneId(row.id());
            var sc = chatContext.scene(row.id(), currentScene);
            if (sc != null && sc.rolePrompt() != null && !sc.rolePrompt().isBlank()) {
                narrative = true;
            }
        }
        MemoryExec memScope = MemoryExec.chat(taskAgentId, row.projectId(), row.id(),
                taskId > 0 ? taskId : null, turnId > 0 ? Long.toString(turnId) : null,
                MemoryIdentity.ofNarrative(narrative));

        // 统一单聊上下文引擎：保持主工作转录完整，每次模型请求按预算与 Prefix-Stable 布局拟合出站视图。
        ContextPlan plan = plannedChat ? MemoryScopeCtx.run(memScope, () ->
                chatContext.plannedRequestBody(row, target, promptId, contextWindow, userMsgId, turnId)) : null;
        ObjectNode body = plan == null ? MemoryScopeCtx.run(memScope, () ->
                exec.requestBody(row, target, promptId, contextWindow)) : plan.body();
        ChatContextRun contextRun = plan == null ? null : new ChatContextRun(row, actorId, taskId, turnId,
                plan, contextSources, contextManifests);
        // This body belongs to one turn and is retained through its tool rounds.
        // Do not mutate the model's global settings or approximate effort with a prompt.
        if (reasoningEffort != null) body.put("reasoning_effort", reasoningEffort);
        ArrayNode msgs = (ArrayNode) body.get("messages");
        /* 本轮起点：提问收尾时要把这一轮已经说过的正文一起落库（见 answerAfterTools） */
        int turnStart = msgs.size();

        /* 累计态交给内核就地写入（思考链跨轮拼接、分段、工具往返、原始返回）：本类持有，
           于是中途停止时仍读得到已经产出的那部分，半截回答照样落库 */
        AgentRuntime.RunState state = new AgentRuntime.RunState();
        /* 本次输入派出的子代理归属的批次：懒开、方法末尾统一收；用数组承载，供回调 lambda 捕获 */
        String[] subagentBatch = {null};
        /* 用户停止时按轮次给部分思考分段标轮次 */
        int[] currentRound = {0};
        /* 本轮已流出的部分正文/思考（逐轮重置，最终答复以末轮为准）：用户停止时以部分回答落库 */
        StringBuilder partialContent = new StringBuilder();
        StringBuilder partialReasoning = new StringBuilder();
        boolean[] anyReasoning = {false};
        if (steering != null) {
            synchronized (steering) {
                steering.prepare(body, round -> {
                    partialContent.setLength(0);
                    partialReasoning.setLength(0);
                    anyReasoning[0] = !state.reasoningChain().isEmpty();
                    sink.reset(round);
                }, plan,
                        (request, control) -> runtime.replyWhileWorking(target, request.body(),
                                TokenUsageService.SOURCE_CHAT, control, request.memorySnapshot(),
                                contextRun == null ? null : (round, workingBody) -> contextRun.prepareInterim(request)));
                // 待上下文装配与 steering.prepare 完成后再对外发布 steering 与 meta，避免 steer 写库与上下文读库竞态
                activeSteering.put(row.id(), steering);
                sink.meta(row.id(), userMsgId);
            }
        }
        OpenAiChatClient.DeltaListener base = sink == null ? null : (r, c) -> {
            ensureRunning(stopFlag); // 用户已停止：抛出解栈，不再等待/消费后续 LLM 输出
            if (steering != null && !steering.currentOutput()) {
                return;
            }
            if (r != null) {
                partialReasoning.append(r);
            }
            if (c != null) {
                partialContent.append(c);
            }
            sink.delta(r, c);
        };
        /* 过程回调：把内核的执行过程接到「流式推送 · 子代理开批 · 排障日志」上；非流式不设它 */
        // All calls are announced before dispatch. Parallel workers only read this batch's IDs.
        var activityIds = new java.util.IdentityHashMap<JsonNode, String>();
        AgentRuntime.Listener listener = sink == null ? null : new AgentRuntime.Listener() {
            @Override
            public void round(int round) {
                currentRound[0] = round;
                ensureRunning(stopFlag); // 上一轮工具执行期间用户可能已停止
                sink.round(round);
                /* 部分输出按轮累计：正文以停止所在轮为准（与最终答复取末轮一致） */
                partialContent.setLength(0);
                partialReasoning.setLength(0);
            }

            @Override
            public OpenAiChatClient.DeltaListener deltaListener(int round) {
                /* 本轮首个 reasoning 分片：跨轮时补分隔线（首次思考不补），与落库拼接保持一致 */
                boolean[] roundReasoning = {false};
                return (r, c) -> {
                    if (r == null) {
                        base.onDelta(null, c);
                        return;
                    }
                    String out = r;
                    if (!roundReasoning[0]) {
                        roundReasoning[0] = true;
                        if (anyReasoning[0]) {
                            out = ChatTrace.REASONING_SEPARATOR + r;
                        }
                        anyReasoning[0] = true;
                    }
                    base.onDelta(out, c);
                };
            }

            @Override
            public void tool(JsonNode call, String name, String args) {
                tool(call, name, args, null, null);
            }

            @Override
            public void tool(JsonNode call, String name, String args, String purpose, Long startedAtMs) {
                /* 本次输入派出去的子代理同属一批 run：页面「最近几批」不被逐个调用刷屏，
                   整批跑完也只补一条整体总结。首批出现子代理调用时开批，收批统一在方法末尾的
                   finally（不能一开一收在各轮里做，否则跨轮派活会被拆成多批、总结多次） */
                if (subagentBatch[0] == null && DelegateSubagentTool.NAME.equals(name)) {
                    String a = AgentScope.get() == null ? AgentDirectory.BUILTIN_ID : AgentScope.get();
                    subagentBatch[0] = subagent.openRun(a, "chat");
                }
                String id = UUID.randomUUID().toString();
                activityIds.put(call, id);
                sink.tool(id, name, args, purpose, startedAtMs);
            }

            @Override
            public void toolResult(JsonNode call, String text, String outcome) {
                toolResult(call, text, outcome, null);
            }

            @Override
            public void toolResult(JsonNode call, String text, String outcome, Long durationMs) {
                String id = activityIds.remove(call);
                if (id != null && exec == ChatTurnRunner.this) {
                    sink.toolResult(id, ChatTraceCodec.visibleResult(call, text), outcome, durationMs);
                }
            }

            @Override
            public void rejected(int round, ObjectNode rejectedBody, RuntimeException e) {
                /* 供应商拒收时把「这次到底发了什么」记一行结构摘要（不含正文）：
                   思考模式的 reasoning_content 缺失那类 400 只给一句模糊错误，
                   没有出站形态根本无从下手（踩过两次） */
                log.warn("补全被拒：session={} round={} 带工具={} error={}｜出站形态={}",
                        row.id(), round, rejectedBody.has("tools"), e.getMessage(),
                        digest(rejectedBody));
            }

            @Override
            public void fallbackToReasoning(int round, int chars, String raw) {
                log.warn("模型未返回 content，回退用 reasoning_content 作为回答：session={} round={} "
                                + "chars={} raw={}",
                        row.id(), round, chars, raw);
            }

            @Override
            public void retrying(int round, int retry, int max, long delayMs, RuntimeException error) {
                partialContent.setLength(0);
                partialReasoning.setLength(0);
                anyReasoning[0] = !state.reasoningChain().isEmpty();
                sink.reset(round);
                log.warn("模型请求可重试失败，清空本轮已推增量后重试：session={} round={} retry={}/{} delayMs={} error={}",
                        row.id(), round, retry, max, delayMs, error.getMessage());
            }
        };

        AgentRuntime.Result result;
        /* 圈定当前 Agent 作用域：首页对话是内置 Agent；圆桌那条流由 RoundtableChatService 在外层
           设好成员身份（exec != this），这里不再覆盖，否则成员的 RAG 召回会被记到内置 Agent 名下 */
        String scopeAgent = (exec == this) ? agentOf(row) : AgentScope.get();
        AgentRuntime.Spec spec = new AgentRuntime.Spec(target, TokenUsageService.SOURCE_CHAT, body,
                new AgentRuntime.ToolDispatch() {
                    @Override
                    public String run(JsonNode call) {
                        // Human input ends a turn and must be isolated from side effects.
                        JsonNode batch = msgs.get(msgs.size() - 1).path("tool_calls");
                        if (exec == ChatTurnRunner.this && batch.size() > 1) {
                            for (JsonNode item : batch) {
                                String itemName = item.path("function").path("name").asText();
                                if (RequestUserInputTool.NAME.equals(itemName)) {
                                    state.track(call, ToolResult.Status.DENIED);
                                    return itemName + " 必须单独调用；本批工具均未执行，请分开重试。";
                                }
                            }
                        }
                        JsonNode function = call.path("function");
                        String name = function.path("name").asText();
                        if (sink == null || exec != ChatTurnRunner.this || SpeakTool.handles(name)) {
                            return execute(call, name);
                        }
                        String callId = activityIds.get(call);
                        String activityTarget = toolActivityTarget(name, function.path("arguments").asText());
                        sink.toolActivity(callId, name, activityTarget, true);
                        try {
                            return execute(call, name);
                        } finally {
                            sink.toolActivity(callId, name, activityTarget, false);
                        }
                    }

                    private String recorded(JsonNode originalCall, JsonNode call, Supplier<ToolResult> action) {
                        String taskRef = taskId > 0 ? Long.toString(taskId) : null;
                        return toolExecs.recordResult(row.id(), taskRef, subagentBatch[0], call, action,
                                status -> state.track(originalCall, status));
                    }

                    private String execute(JsonNode originalCall, String name) {
                        JsonNode call = cc.ginpika.rukksh.ai.core.tool.ToolPurpose.strip(originalCall);
                        if (exec == ChatTurnRunner.this && !ToolRegistry.exposed(body, name)) {
                            return ToolResult.denied("工具未加载或不可用，请核对本轮工具目录");
                        }
                        String taskRef = taskId > 0 ? Long.toString(taskId) : null;
                        if (exec == ChatTurnRunner.this && SpeakTool.handles(name)) {
                            Supplier<ToolResult> send =
                                    () -> SpeakTool.send(om, call, (text, face) -> {
                                        if (text == null && sink == null) return false;
                                        Runnable publish = () -> {
                                            ensureRunning(stopFlag);
                                            if (text != null) {
                                                long id = messages.insert(row.id(), "assistant", text, null, null, null,
                                                        SpeakTool.KIND, turnKey);
                                                if (id <= 0) throw new IllegalStateException("进展消息保存失败");
                                                partialContent.setLength(0);
                                                if (sink != null) sink.progress(id, text);
                                            }
                                            if (face != null && sink != null) sink.expression(scopeAgent, face);
                                        };
                                        if (steering != null) return steering.publishProgress(publish);
                                        publish.run();
                                        return true;
                                    });
                            return ExpressTool.NAME.equals(name) ? send.get().content()
                                    : recorded(originalCall, call, send);
                        }
                        if (ClientEnvironmentTool.NAME.equals(name)) {
                            return toolExecs.record(row.id(), taskRef, subagentBatch[0], call, environment::json);
                        }
                        if (cc.ginpika.rukksh.ai.core.tool.LoadToolsTool.NAME.equals(name)) {
                            return toolExecs.record(row.id(), taskRef, subagentBatch[0], call,
                                    () -> loadDeferredTools(row, body, call));
                        }
                        if (exec == ChatTurnRunner.this && cc.ginpika.rukksh.ai.core.tool.chat.ManageSceneTool.NAME.equals(name)) {
                            return chatContext.runSceneTool(row, call, memScope);
                        }
                        if (sessions.memoryOff(row.id()) && (ChatToolPolicy.requiresMemory(name)
                                || tools.find(name).filter(ChatToolPolicy::requiresMemory).isPresent())) {
                            state.track(originalCall, ToolResult.Status.DENIED);
                            return "当前会话已开启「本次不记入记忆」，已阻止记忆或跨任务操作。";
                        }
                        if (contextRun != null && ConversationTools.handles(name)) {
                            return contextRun.runHistory(call, () -> recorded(originalCall, call, () -> toolDispatcher.dispatch(call,subagentBatch[0],row.id())));
                        }
                        if (contextRun != null && ChatContextSources.TOOL_NAME.equals(name)) {
                            return contextRun.readSource(call);
                        }
                        /* 工具副作用落生命周期记录（running → done/failed），供回查与审计。 */
                        if (contextRun != null && SUBAGENT_TOOLS.contains(name)) {
                            return toolExecs.record(row.id(), taskRef, subagentBatch[0], call,
                                    () -> contextRun.runSubagent(call,
                                            () -> toolDispatcher.runTool(call, subagentBatch[0], row.id(), true, actorId)));
                        }
                        if (exec == ChatTurnRunner.this && ChatToolDispatcher.handlesWorkTool(name)) {
                            return recorded(originalCall, call, () -> toolDispatcher.workResult(call, actorId, environment.zone(),
                                            basis -> (stopFlag == null || !stopFlag.get())
                                                    && (steering == null ? input.contains(basis)
                                                    : steering.matchesAppliedUserInput(basis))));
                        }
                        if (exec == ChatTurnRunner.this) {
                            return recorded(originalCall, call, () -> toolDispatcher.dispatch(call,subagentBatch[0],row.id()));
                        }
                        return toolExecs.record(row.id(), taskRef, subagentBatch[0], call,
                                () -> exec.runTool(call, subagentBatch[0], row.id()));
                    }

                    @Override
                    public boolean parallelizable(String name) {
                        return exec.parallelToolCalls() && tools.isParallelizable(name);
                    }

                    @Override
                    public String answerAfterTools(int round, List<JsonNode> calls, List<String> results) {
                        if (exec != ChatTurnRunner.this || calls.size() != 1) return null;
                        String name = calls.getFirst().path("function").path("name").asText();
                        if (!RequestUserInputTool.NAME.equals(name)) return null;
                        try {
                            JsonNode result = om.readTree(results.getFirst());
                            if (!"waiting_for_user".equals(result.path("status").asText())) return null;
                            String question = RequestUserInputTool.content(RequestUserInputTool.read(om, result.toString()));
                            /* 提问只结束本轮、不撤销已经说出的正文：正文在前，问题收尾 */
                            String narrative = turnText(msgs, turnStart);
                            return narrative.isBlank() ? question : narrative + "\n\n" + question;
                        } catch (Exception invalid) { return null; }
                    }
                },
                listener, state, steering,
                contextRun == null ? null : new cc.ginpika.rukksh.ai.runtime.ModelLoop.RequestPreparation() {
                    public cc.ginpika.rukksh.ai.runtime.ModelLoop.PreparedRequest prepare(int round, ObjectNode body) {
                        return contextRun.prepare(round, body, steering == null ? Map.of() : steering.references());
                    }
                    public String archiveOutput(com.fasterxml.jackson.databind.JsonNode message, String name, String text) {
                        return contextRun.archiveOutput(message, name, text);
                    }
                },
                callControl, 0);
        StopHandle previousStop = currentStop.get();
        currentStop.set(stopHandle);
        try {
            result = MemoryScopeCtx.run(memScope,
                    () -> AgentScope.run(scopeAgent, () -> runtime.run(spec)));
        } catch (ChatCancelledException | java.util.concurrent.CancellationException cancelled) {
            /* 用户停止：已有部分正文则以部分回答落库（思维链与工具轮留痕一并带上），
               刷新后对话完整保留；尚无任何正文则抛 ChatCancelledException，由 Controller 静默收尾 */
            String partial = exec.replyOnCancel(steering != null && !steering.currentOutput()
                    ? "" : partialContent.toString());
            /* 会话任务也跟着落定：停下的这轮是 cancelled（有部分正文就留成产物） */
            if (partial.isBlank() || !exec.keepPartialReplyOnCancel()) {
                chatTasks.cancelled(taskId, partial);
                throw cancelled instanceof ChatCancelledException c ? c : new ChatCancelledException();
            }
            String partialReason = partialReasoning.toString();
            if (!partialReason.isBlank()) {
                if (state.reasoningChain().length() > 0) {
                    state.reasoningChain().append(ChatTrace.REASONING_SEPARATOR);
                }
                state.reasoningChain().append(partialReason);
                state.trace().add(new ChatDtos.TraceSegment(ChatTrace.SEG_REASONING, partialReason,
                        null, null, currentRound[0]));
            }
            settleReply(exec, row, partial, state, turnKey, contextRun, memScope, turnId, taskId, true);
            return new ChatDtos.ChatReply(row.id(), userMsgId, partial, state.lastRawResponse(),
                    true, null, true);
        } finally {
            if (previousStop == null) currentStop.remove();
            else currentStop.set(previousStop);
            /* 收批：派出去的子代理还在后台跑，这里只挂个账，等它们各自回报完才真正收——
               收批同时触发一次整体总结（见 SubagentService#settle / SubagentDeliveryService#onSubagentBatchDone） */
            if (subagentBatch[0] != null) {
                subagent.closeRun(subagentBatch[0]);
            }
        }
        {
            String withImages = cc.ginpika.rukksh.ai.comfyui.integration.GeneratedImageReply.appendMissing(result.content(), state.toolRounds(), om);
            if (!withImages.equals(result.content()) && !withImages.isBlank()) {
                if (sink != null) sink.delta(null, withImages.substring(result.content() == null ? 0 : result.content().length()));
                result = new AgentRuntime.Result(withImages, result.rawResponse(), AgentRuntime.End.ANSWERED, result.round());
            }
        }
        if (result.end() == AgentRuntime.End.EMPTY_CONTENT) {
            log.error("模型返回空 content（本轮无 tool_calls）：session={} round={} messages={} "
                            + "requestChars={} raw={}",
                    row.id(), result.round(), msgs.size(),
                    body.toString().length(), state.lastRawResponse());
            throw new IllegalStateException("响应无 choices[0].message.content");
        }

        settleReply(exec, row, result.content(), state, turnKey, contextRun, memScope, turnId, taskId, false);
        if (plan != null && compaction != null && row.autoCompact()) {
            compaction.compactIfNeeded(row.id(), plan.replayBudget(result.content()));
        }
        if (contextRun != null && contextRun.usedScopedEvidence()) {
            completion.complete(exec, row, memScope, taskId, userMsgId, input, result.content(), false);
        } else {
            completion.complete(exec, row, memScope, taskId, userMsgId, input, result.content());
        }

        return new ChatDtos.ChatReply(row.id(), userMsgId, result.content(), result.rawResponse(),
                true, null, false);
    }

    /** Only display selected identifiers, never command lines or whole URLs. */
    private String toolActivityTarget(String name, String arguments) {
        String field = switch (name) {
            case FetchWebTool.NAME, WebBrowserTool.NAME -> "url";
            case ReadDocumentTool.NAME -> "doc_id";
            default -> null;
        };
        if (field == null) {
            return null;
        }
        try {
            JsonNode args = om.readTree(arguments);
            if (args == null || !args.hasNonNull(field)) {
                return null;
            }
            JsonNode value = args.get(field);
            if (ReadDocumentTool.NAME.equals(name)) {
                return value.isIntegralNumber() && value.canConvertToLong() && value.asLong() > 0
                        ? "#" + value.asLong() : null;
            }
            URI url = URI.create(value.asText());
            return url.getUserInfo() == null && ("https".equalsIgnoreCase(url.getScheme())
                    || "http".equalsIgnoreCase(url.getScheme())) ? url.getHost() : null;
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            return null;
        }
    }

    // ---------- 会话域门面：外围模块（潜意识 / 子代理）对 chat 数据的写入入口
    // 会话内容的写入收敛在 {@link ChatThreads}（潜意识投递）与本类的聊天流程（人机对话）；
    // 子代理结论投回经 SubagentReportEvent 事件。唯一例外是潜意识注入器的「最近对话」只读投影，
    // 它直接读 ChatMessageStore ----------

    // ---------- 私有 ----------

    private static String agentOf(HubRow row) {
        return ChatSessionService.ownerOf(row.agentId());
    }

    /** 本轮（自 turnStart 起）模型已说出的可见正文，按轮次拼接；工具轮的空 content 忽略。 */
    private static String turnText(ArrayNode msgs, int turnStart) {
        StringBuilder text = new StringBuilder();
        for (int i = turnStart; i < msgs.size(); i++) {
            JsonNode message = msgs.get(i);
            if (!"assistant".equals(message.path("role").asText())) { continue; }
            String content = message.path("content").asText("");
            if (content.isBlank()) { continue; }
            if (text.length() > 0) { text.append("\n\n"); }
            text.append(content.stripTrailing());
        }
        return text.toString();
    }

    /** 回复、轮次配对、任务产物和终态一起发布。轮中退出角色后仍沿用本轮的虚构身份。 */
    private void settleReply(ChatExecution exec, HubRow row, String content, AgentRuntime.RunState state,
                             String turnKey, ChatContextRun contextRun, MemoryExec scope,
                             long turnId, long taskId, boolean cancelled) {
        Runnable settle = () -> MemoryScopeCtx.runVoid(scope, () -> {
            long id = recordTurnReply(exec, row, content, state, turnKey, contextRun);
            persistCalls(exec, id, state);
            turnStore.complete(turnId, id);
            exec.touchSession(row, null);
            if (cancelled) chatTasks.cancelled(taskId, content);
            else chatTasks.done(taskId, content);
        });
        if (transactions != null && exec == this) transactions.executeWithoutResult(tx -> settle.run());
        else settle.run();
    }

    private long recordTurnReply(ChatExecution exec, HubRow row, String content,
                                 AgentRuntime.RunState state, String turnKey, ChatContextRun contextRun) {
        String trace = ChatTraceCodec.writeTrace(om, turnKey == null ? state.trace() : live.finalTrace(row.id(), state.trace()));
        String rounds = ChatTraceCodec.writeRounds(om,
                contextRun != null ? ChatContextRun.replayableRounds(state.toolRounds()) : state.toolRounds());
        if (contextRun != null && contextRun.usedScopedEvidence()) {
            return messages.insert(row.id(), "assistant", content, state.reasoning(), trace, rounds, null, turnKey);
        }
        return turnKey == null ? exec.recordReply(row, content, state.reasoning(), trace, rounds)
                : recordChatMessage(row, "assistant", content, state.reasoning(), trace, rounds, turnKey);
    }

    private long recordInterjection(HubRow row, String role, String content, String turnKey, boolean captureMemory) {
        String kind = "user".equals(role) ? ChatMessageStore.KIND_STEER : ChatMessageStore.KIND_STEER_REPLY;
        long id = messages.insert(row.id(), role, content, null, null, null, kind, turnKey);
        if (id <= 0) {
            throw new IllegalStateException("会话补充消息落库失败");
        }
        try {
            if (captureMemory) recordMemoryMessage(row, id, role, content);
        } catch (RuntimeException error) {
            log.warn("会话补充消息已落库，记忆投影写入失败: messageId={}", id, error);
        }
        return id;
    }

    private void persistCalls(ChatExecution exec, long replyId, AgentRuntime.RunState state) {
        if (exec != this) {
            return;
        }
        String json = ChatTraceCodec.writeCalls(om, state.llmCalls());
        if (json != null) {
            messages.updateContext(replyId, json);
        }
    }

    private static String digest(ObjectNode body) {
        StringBuilder sb = new StringBuilder();
        sb.append("tools=").append(body.path("tools").size())
                .append(" msgs=").append(body.path("messages").size()).append(" → ");
        for (JsonNode m : body.path("messages")) {
            JsonNode calls = m.path("tool_calls");
            boolean hasCalls = calls.isArray() && !calls.isEmpty();
            sb.append('[').append(m.path("role").asText("?"));
            if (hasCalls) {
                sb.append(" calls=").append(calls.size());
            }
            JsonNode reason = m.get("reasoning_content");
            if (reason != null) {
                sb.append(" reason=").append(reason.asText().isEmpty()
                        ? "空" : reason.asText().length() + "字");
            } else if (hasCalls) {
                sb.append(" reason=缺");
            }
            if (m.hasNonNull("tool_call_id")) {
                sb.append(" 工具结果");
            }
            sb.append("] ");
        }
        return sb.toString();
    }

    @Override
    public String toolSource() {
        return "chat";
    }

    @Override
    public boolean taskTracked() {
        return true;
    }

    @Override
    public boolean singleFlight() {
        return true;
    }

    @Override
    public HubRow resolveOrCreate(String hubId) {
        if (hubId == null || hubId.isBlank()) {
            return sessions.latest().orElseGet(this::insertNew);
        }
        return sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
    }

    @Override
    public HubRow insertNew() {
        String hubId = UUID.randomUUID().toString();
        sessions.insert(hubId, null);
        return sessions.findById(hubId)
                .orElseThrow(() -> new IllegalStateException("hub_session 落库失败: " + hubId));
    }

    // ---------- 可替换点：落点与投影（多智能体那条流换掉这几处，流循环本身不动） ----------

    @Override
    public List<MessageRow> history(HubRow row) {
        return messages.listBySession(row.id());
    }

    @Override
    public long recordUserInput(HubRow row, String input) {
        return recordChatMessage(row, "user", input, null, null, null, null);
    }

    @Override
    public long recordReply(HubRow row, String content, String reasoning, String trace,
                            String rounds) {
        return recordChatMessage(row, "assistant", content, reasoning, trace, rounds, null);
    }

    private long recordChatMessage(HubRow row, String role, String content, String reasoning, String trace,
                                   String rounds, String turnKey) {
        long id = messages.insert(row.id(), role, content, reasoning, trace, rounds, null, turnKey);
        recordMemoryMessage(row, id, role, content);
        return id;
    }

    private void recordMemoryMessage(HubRow row, long id, String role, String content) {
        if (!sessions.memoryOff(row.id())) {
            memory.onChatMessage(eventScope(row), id, role, row.title(), content);
        }
    }

    private String loadDeferredTools(HubRow row, ObjectNode body, JsonNode call) {
        try {
            String sessionId = row == null ? null : row.id();
            JsonNode args = om.readTree(call.path("function").path("arguments").asText("{}"));
            List<String> names = new java.util.ArrayList<>();
            JsonNode namesNode = args == null ? null : args.path("names");
            if (namesNode != null && namesNode.isArray()) {
                for (JsonNode n : namesNode) {
                    String s = n.asText("").strip();
                    if (!s.isEmpty()) names.add(s);
                }
            }
            String query = args == null ? null : args.path("query").asText(null);
            ArrayNode activeSchemas = body.path("tools").isArray() ? (ArrayNode) body.get("tools") : body.putArray("tools");
            int beforeCount = activeSchemas.size();
            String user = UserScope.get();
            boolean hasUser = user != null && !user.isBlank();
            boolean allowHistory = row != null && chatContext.historyAvailable(row.id());
            boolean allowSceneTool = row != null && chatContext.isSceneForkEnabled(row);
            boolean temporary = sessionId != null && sessions.memoryOff(sessionId);
            String res = tools.loadTools(activeSchemas, cc.ginpika.rukksh.ai.core.tool.ToolSurface.CHAT,
                    tool -> (allowHistory || !ConversationTools.handles(tool.name()))
                            && (!temporary || !ChatToolPolicy.requiresMemory(tool)) && (hasUser || tool.domain() != cc.ginpika.rukksh.ai.core.tool.ToolDomain.WORK)
                            && (allowSceneTool || !cc.ginpika.rukksh.ai.core.tool.chat.ManageSceneTool.NAME.equals(tool.name())),
                    names, query);
            cc.ginpika.rukksh.ai.core.tool.ToolPurpose.attach(activeSchemas);
            // 将本次新展开的延迟工具名记为会话粘性，下一轮直接进入初始 tools 前缀，避免每轮重复 load_tools 炸缓存
            if (sessionId != null && activeSchemas.size() > beforeCount) {
                List<String> added = new java.util.ArrayList<>();
                for (int i = beforeCount; i < activeSchemas.size(); i++) {
                    String n = activeSchemas.get(i).path("function").path("name").asText("");
                    if (!n.isBlank()) added.add(n);
                }
                chatContext.rememberDeferredTools(sessionId, added);
            }
            return res;
        } catch (Exception e) {
            return "load_tools 参数无效：" + e.getMessage();
        }
    }

    private MemoryExec eventScope(HubRow row) {
        HubRow fresh = sessions.findById(row.id()).orElse(row);
        MemoryExec active = MemoryScopeCtx.get();
        boolean turnWasFiction = active != null && active.identityOrInferred() == MemoryIdentity.FICTION;
        boolean narrative = turnWasFiction
                || (fresh.projectId() != null && projects.isNarrative(fresh.projectId()))
                || chatContext.isRoleplay(fresh.id());
        return MemoryExec.chat(agentOf(fresh), fresh.projectId(), fresh.id(), null, narrative);
    }

    @Override
    public void touchSession(HubRow row, String title) {
        sessions.touch(row.id(), title);
    }

    @Override
    public void rememberConfig(HubRow row, String modelId, String promptId) {
        sessions.updateConfig(row.id(), modelId, promptId, null, null, null, null, null);
    }

    private static String abbreviate(String input) {
        String s = input.strip();
        return s.length() <= TITLE_MAX ? s : s.substring(0, TITLE_MAX);
    }

    @Override
    public ObjectNode requestBody(HubRow row, ModelTarget target, String promptId, int contextWindow) {
        return chatContext.requestBody(row, target, promptId, contextWindow);
    }

    @Override
    public String runTool(JsonNode call, String batchRunId, String hubId) {
        return toolDispatcher.runTool(call, batchRunId, hubId);
    }

    /** The single-member conversation supplies the original user text after checking its tool allowlist. */
    public String runDirectWorkTool(JsonNode call, String userInput) {
        return toolDispatcher.runWorkTool(call, userInput::contains);
    }
}
