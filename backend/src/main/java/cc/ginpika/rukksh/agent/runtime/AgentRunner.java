package cc.ginpika.rukksh.agent.runtime;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import cc.ginpika.rukksh.agent.chat.ChatTraceCodec;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.ToolValidator;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemoryWriter;
import cc.ginpika.rukksh.ai.memory.WorkingSetService;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.config.ModelTarget;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.stats.TokenUsageService;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 执行引擎：跑完「一次独立上下文的执行」——组装好的 messages 进去，结论出来，过程全部留痕。
 *
 * <p>三种执行共用它，靠 {@code kind} 区分（见 {@link ExecStore}）：心跳主会话登场、任务计划被派出、
 * 子代理被当场交代。它们的差别只在「上下文怎么组装」与「工具调用落到谁身上」——
 * 前者由调用方自己造 messages，后者由调用方给的 {@link AgentRunner.Dispatch} 决定。
 *
 * <p><b>循环不在这里</b>：模型往返与工具批已收进 {@link AgentRuntime}（与首页对话共用同一条内核）。
 * 本类只负责三件事：组装请求体、把「逐轮进度落进 {@code task}」接到内核的过程回调上、
 * 把结论与过程落库（含任务产物与记忆投影）。
 *
 * <p>没有状态：给模型的 messages 每次现造，引擎自己不缓存任何东西（这正是「LLM 无状态、
 * 状态在库里」的落点）。工具能力持续保留，执行到回答、取消或失败（见 {@link AgentRuntime}）。
 */
@Component
public class AgentRunner {
    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.core.MemoryAccess access;
    /**
     * 一次执行的输入。
     *
     * @param runId    归属批次（{@code heartbeat_run.id}）
     * @param kind     执行来源：心跳 / 计划 / 子代理（见 {@link ExecStore#KIND_HEARTBEAT} 等），
     *                 落进任务行的 {@code origin} 列——读侧按它分类
     * @param planId   {@code kind=plan} 时的编制 id（{@code heartbeat_plan.id}）；其余为 null
     * @param parentId 派它的那个任务（心跳 → 计划 → 子代理 这条链靠它连起来）；顶层执行传 null
     * @param sessionId 归属会话（子代理：结论要投回的那个会话）；无会话的执行传 null
     * @param agentId  归属 Agent（{@code agent.id}）：这次执行是哪个智能体产生的；可为 null
     * @param payload  重跑所需的原始输入（JSON）；无可重跑输入时为 null
     */
    public record Request(String runId, String kind, String planId, String title, String modelId,
                   ArrayNode messages, ArrayNode toolSchemas, Dispatch dispatch, Long parentId,
                   String sessionId, String agentId, String payload) {
    }

    /** 一次执行的结果：execId 可在留痕里回看这次执行的全过程 */
    public record Outcome(long execId, String status, String output, String error) {
    }

    /** 工具分发：把模型请求的一次调用落地成一条 tool 结果（不同调用方带不同的工具面） */
    public interface Dispatch {

        ToolResult run(JsonNode call, long execId);

        /** 多个调用同时到达时，本工具能否并行执行（默认不能：多数工具有顺序语义） */
        default boolean parallelizable(String name) {
            return false;
        }
    }

    private final SettingsService settings;
    /** Agent 内核：本次执行的循环由它跑 */
    private final AgentRuntime runtime;
    private final ExecStore execs;
    /** 任务：执行就是它那行（见 {@link TaskStore#beginExec}）；结论落成产物、写操作收进变更集 */
    private final TaskStore tasks;
    /** 变更集：写操作的「可 diff / 可回滚」结构（每次写工具调用收一条 item） */
    private final ChangeSetStore changes;
    private final ObjectMapper om;
    private final MemoryWriter memory;
    /** 记忆提炼入口（memory-v6 §7.3）：执行结论也进长期记忆——子代理 / 心跳的产出不再只躺在事件流里 */
    private final MemoryIngest memoryIngest;
    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.memory.WorkingSetService workingSet;
    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.memory.store.MemoryItemStore memoryItems;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TaskCheckpointService taskCheckpoints;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.ai.runtime.ContextCompactor compactor;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.config.ContextProps contextProps;
    /** 校验节点（STEP 4）：写入 / 执行类工具落地前过一道参数自检（只读放行） */
    private final ToolValidator validator;

    public AgentRunner(SettingsService settings, AgentRuntime runtime,
                       ExecStore execs, TaskStore tasks, ChangeSetStore changes, ObjectMapper om,
                       MemoryWriter memory, MemoryIngest memoryIngest, ToolValidator validator) {
        this.settings = settings;
        this.runtime = runtime;
        this.execs = execs;
        this.tasks = tasks;
        this.changes = changes;
        this.om = om;
        this.memory = memory;
        this.memoryIngest = memoryIngest;
        this.validator = validator;
    }

    /** 跑一次执行：落 exec 行 → 多轮工具往返 → 落结论与过程 */
    public Outcome run(Request req) {
        return run(req, openExec(req));
    }

    /**
     * 预登记一次执行：把「这次执行」那行任务建出来（带上下文与来源，状态 running），返回它的 id。
     *
     * <p>异步派活（对话侧的子代理）走这条路——调用方要<b>立刻</b>拿到 id 回一张受理回执，
     * 不能等这次执行整个跑完才拿到；后台跑起来与回执无关，两边只在那一行上相遇。
     */
    public long openExec(Request req) {
        // The project board owns private inputs and deliverables. Agent-wide diagnostics keep metadata only.
        ArrayNode context = ExecStore.KIND_WORK.equals(req.kind()) ? om.createArrayNode() : req.messages().deepCopy();
        context.forEach(message -> {
            if (message instanceof ObjectNode node) {
                node.remove(MemoryLiveContext.SNAPSHOT);
            }
        });
        return tasks.beginExec(req.kind(), req.runId(), req.planId(), req.parentId(),
                req.sessionId(), req.agentId(), req.title(), req.payload(), context.toString());
    }

    /** 跑一次已登记的执行（execId 由 {@link #openExec} 给出）：多轮工具往返 → 落结论与过程 */
    public Outcome run(Request req, long execId) {
        return runScopedToTask(req, execId, null, false, null, 0);
    }

    public Outcome run(Request req, long execId, cc.ginpika.rukksh.ai.llm.OpenAiChatClient.CallControl control, int maxRounds) {
        return runScopedToTask(req, execId, null, false, control, maxRounds);
    }

    /** A scoped delegation supplies its own request budget and retains its output as a task artifact. */
    public Outcome runDelegated(Request req, long execId, ModelLoop.RequestPreparation preparation) {
        return runScopedToTask(req, execId, java.util.Objects.requireNonNull(preparation), true, null, 0);
    }

    public Outcome runDelegated(Request req, long execId, ModelLoop.RequestPreparation preparation,
                                cc.ginpika.rukksh.ai.llm.OpenAiChatClient.CallControl control, int maxRounds) {
        return runScopedToTask(req, execId, java.util.Objects.requireNonNull(preparation), true, control, maxRounds);
    }

    private Outcome runScopedToTask(Request req, long execId, ModelLoop.RequestPreparation preparation,
                                    boolean delegated,
                                    cc.ginpika.rukksh.ai.llm.OpenAiChatClient.CallControl control, int maxRounds) {
        var parent = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.get();
        var scope = parent == null ? null : new cc.ginpika.rukksh.ai.core.MemoryExec(parent.userId(), parent.agentId(),
                parent.projectId(), parent.sessionId(), execId, parent.surface(), false,
                "task:" + execId, parent.identityOrInferred());
        try {
            return cc.ginpika.rukksh.ai.core.MemoryScopeCtx.run(scope,
                    () -> runScoped(req, execId, preparation, delegated, control, maxRounds));
        } catch (RuntimeException error) {
            // 模型解析、请求构造和产物落库也可能失败。仅更新仍在运行的任务，保留已写入的详情和取消状态。
            try { execs.failExec(execId, error.getMessage()); }
            catch (RuntimeException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    private Outcome runScoped(Request req, long execId, ModelLoop.RequestPreparation preparation,
                              boolean delegated,
                              cc.ginpika.rukksh.ai.llm.OpenAiChatClient.CallControl control, int maxRounds) {
        SettingsService.ResolvedModel resolved = SettingsService.ResolvedModel.resolve(settings, req.modelId());
        ModelTarget target = resolved.target();
        if (!target.configured()) {
            execs.finishExec(execId, "failed", null, null, null, "LLM 未配置");
            return new Outcome(execId, "failed", null, "LLM 未配置");
        }
        ModelLoop.RequestPreparation effectivePreparation = preparation != null
                ? preparation
                : backgroundWindowGuard(resolved, execId);

        /* 请求体：model + messages（内核就地往它追加工具往返）+ tools；工具持续可用直到完成或停止 */
        ObjectNode body = om.createObjectNode();
        body.put("model", target.model());
        body.set("messages", req.messages().deepCopy());
        if (req.toolSchemas() != null && !req.toolSchemas().isEmpty()) {
            body.set("tools", req.toolSchemas());
        }
        AgentRuntime.RunState state = new AgentRuntime.RunState();
        TurnControl heartbeat = new TurnControl(TurnControl.Mode.HEARTBEAT, java.util.Set.of());
        if (ExecStore.KIND_HEARTBEAT.equals(req.kind())) {
            if (body.has("tools")) body.set("tools", body.get("tools").deepCopy());
            TurnControl.addSchema(body.withArray("tools"), TurnControl.Mode.HEARTBEAT);
            state.enableControl(heartbeat);
        }

        /* 逐轮把这一轮产出就地落库，并在运行中写入结构化 JSON checkpoint（供 WorkingSetRestorer 崩溃恢复解析） */
        boolean projectWork = ExecStore.KIND_WORK.equals(req.kind());
        int[] lastRound = {0};
        AgentRuntime.Listener listener = new AgentRuntime.Listener() {
            @Override
            public void round(int round) {
                lastRound[0] = round;
            }

            @Override
            public void progress() {
                if (projectWork) return;
                execs.updateProgress(execId, state.reasoning(),
                        ChatTraceCodec.writeTrace(om, state.trace()),
                        ChatTraceCodec.writeRounds(om, state.toolRounds()));
                if (taskCheckpoints != null) {
                    try {
                        taskCheckpoints.save(execId, buildCheckpointJson(req, execId, lastRound[0], state));
                    } catch (RuntimeException ignored) { /* best-effort checkpoint */ }
                }
            }
        };

        String billingSource = billingSourceOf(req.kind());
        AgentRuntime.Result result;
        try {
            result = runtime.run(new AgentRuntime.Spec(target,
                    billingSource, body,
                    new AgentRuntime.ToolDispatch() {
                        @Override
                        public String run(JsonNode call) {
                            requireActiveSource(execId);
                            if (ExecStore.KIND_HEARTBEAT.equals(req.kind()) && !cc.ginpika.rukksh.ai.core.tool.ToolRegistry
                                    .exposed(body, call.path("function").path("name").asText())) {
                                return ToolResult.denied("当前心跳不可调用此工具");
                            }
                            return dispatch(req.dispatch(), call, execId);
                        }

                        @Override
                        public boolean parallelizable(String name) {
                            return req.dispatch().parallelizable(name);
                        }
                    },
                    listener, state, null, effectivePreparation, control, maxRounds));
        } catch (java.util.concurrent.CancellationException cancelled) {
            if (projectWork) {
                execs.finishExec(execId, TaskStore.ST_CANCELLED, null, null, null, "项目分析停止");
                throw cancelled;
            }
            execs.finishExec(execId, TaskStore.ST_CANCELLED, state.reasoning(),
                    ChatTraceCodec.writeTrace(om, state.trace()),
                    ChatTraceCodec.writeRounds(om, state.toolRounds()),
                    cancelled.getMessage() == null ? "执行已取消" : cancelled.getMessage());
            throw cancelled;
        } catch (RuntimeException error) {
            if (projectWork) {
                execs.failExec(execId, "项目分析失败");
                throw error;
            }
            execs.finishExec(execId, TaskStore.ST_FAILED, state.reasoning(),
                    ChatTraceCodec.writeTrace(om, state.trace()),
                    ChatTraceCodec.writeRounds(om, state.toolRounds()),
                    error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            throw error;
        }

        if (projectWork) {
            boolean ok = result.end() == AgentRuntime.End.ANSWERED;
            String status = ok ? "done" : "failed";
            execs.finishExec(execId, status, null, null, null, ok ? null : "未产出结论");
            return new Outcome(execId, status, ok ? result.content() : null, null);
        }
        if (result.end() != AgentRuntime.End.ANSWERED) {
            execs.finishExec(execId, "failed", state.reasoning(),
                    ChatTraceCodec.writeTrace(om, state.trace()),
                    ChatTraceCodec.writeRounds(om, state.toolRounds()), "未产出结论");
            return new Outcome(execId, "failed", null, "未产出结论");
        }
        String output = result.content();
        artifact(execId, req.title(), output);
        execs.finishExec(execId, "done", state.reasoning(),
                ChatTraceCodec.writeTrace(om, state.trace()),
                ChatTraceCodec.writeRounds(om, state.toolRounds()), null);
        // 已交付的结论不能被旁路记忆故障反转为失败。实名委派只回投来源会话，不在收件人全局提炼。
        if (delegated || ExecStore.KIND_AGENT_MESSAGE.equals(req.kind())) {
            return new Outcome(execId, "done", output, null);
        }
        try {
            if (access != null && !access.traceAllowed()) return new Outcome(execId, "done", output, null);
            if (!heartbeat.silent()) {
                memory.onExecDone(execId, req.kind(), req.title(), output);
                memoryIngest.tapExec(req.title(), output);
            }
        } catch (RuntimeException error) {
            org.slf4j.LoggerFactory.getLogger(AgentRunner.class).warn("执行 {} 已完成，记忆采集失败", execId, error);
            return new Outcome(execId, "done", output, null);
        }
        // 独立执行确实结束：仅收尾该任务的工作集，不蒸馏派发方整个会话。
        var scope = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.get();
        if (scope != null && workingSet != null && memoryItems != null) {
            var taskScope = new cc.ginpika.rukksh.ai.core.MemoryExec(scope.userId(), scope.agentId(),
                    scope.projectId(), null, execId, scope.surface(), false, scope.turnId(), scope.identityOrInferred());
            try {
                memoryItems.closeTask(taskScope);
                workingSet.distill(taskScope);
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(AgentRunner.class).warn("任务记忆收尾失败，保留工作状态：{}", e.getMessage());
            }
        }
        return new Outcome(execId, "done", output, null);
    }

    private String buildCheckpointJson(Request req, long execId, int round, AgentRuntime.RunState state) {
        ObjectNode root = om.createObjectNode();
        root.put("title", req.title() == null ? "" : req.title());
        root.put("kind", req.kind() == null ? "" : req.kind());
        root.put("round", round);
        root.put("updatedAt", System.currentTimeMillis());
        ArrayNode work = root.putArray("work");
        var scope = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.get();
        if (workingSet != null && scope != null && (access == null || access.allowed(scope))) {
            try {
                for (var item : workingSet.open(scope, 10)) {
                    if (item.recentInput()) continue;
                    work.addObject()
                            .put("kind", item.kind() == null ? WorkingSetService.KIND_PROGRESS : item.kind())
                            .put("title", item.title() == null ? "" : item.title() + "：")
                            .put("body", item.body() == null ? "" : item.body());
                }
            } catch (RuntimeException ignored) {
                // fallback to tool step progress below
            }
        }
        if (work.isEmpty()) {
            long toolCount = state.trace().stream().filter(s -> "tool".equals(s.type())).count();
            String lastTool = state.trace().stream().filter(s -> "tool".equals(s.type()))
                    .reduce((a, b) -> b).map(s -> s.name() == null ? "" : s.name()).orElse("");
            work.addObject()
                    .put("kind", WorkingSetService.KIND_PROGRESS)
                    .put("title", (req.title() == null ? "执行 #" + execId : req.title()) + "：")
                    .put("body", "已推进至第 " + (round + 1) + " 轮（完成 " + toolCount + " 次工具调用"
                            + (lastTool.isBlank() ? "" : "，最近工具：" + lastTool) + "）");
        }
        return root.toString();
    }

    /**
     * 后台执行（心跳 / 计划 / 普通子代理 / 成员消息）统一发送前窗口准入：
     * 超限时按滞回与熔断器自动压缩旧工具/对话切片，拒绝向供应商提交必然 400 的超窗请求。
     */
    private ModelLoop.RequestPreparation backgroundWindowGuard(SettingsService.ResolvedModel resolved, long execId) {
        int window = resolved.contextWindow();
        int reserve = contextProps != null ? contextProps.outputReserve(resolved.target()) : 4096;
        var guard = new cc.ginpika.rukksh.ai.runtime.ContextWindowManager.WindowGuard();
        return new ModelLoop.RequestPreparation() {
            @Override public int maxToolOutputChars() { return 32_000; }

            @Override
            public ModelLoop.PreparedRequest prepare(int round, ObjectNode body) {
                requireActiveSource(execId);
                var outcome = guard.admit(om, body, window, reserve, compactor, resolved.target());
                if (outcome.overflow()) {
                    throw new cc.ginpika.rukksh.shared.error.DomainException(
                            cc.ginpika.rukksh.shared.error.DomainException.ErrorKind.BAD_REQUEST,
                            "后台执行上下文超出模型窗口（" + window + " token），已停止继续提交");
                }
                return new ModelLoop.PreparedRequest(body, null);
            }
        };
    }

    private void requireActiveSource(long execId) {
        if (tasks.retracted(execId)) {
            throw new java.util.concurrent.CancellationException("来源轮次已回退");
        }
    }

    private static String billingSourceOf(String kind) {
        if (ExecStore.KIND_AGENT.equals(kind)) return TokenUsageService.SOURCE_SUBAGENT;
        if (ExecStore.KIND_PLAN.equals(kind)) return TokenUsageService.SOURCE_PLAN;
        if (ExecStore.KIND_AGENT_MESSAGE.equals(kind)) return TokenUsageService.SOURCE_SUBAGENT;
        return TokenUsageService.SOURCE_HEARTBEAT;
    }

    /** 落地一次调用：写库类工具的调用收进变更集（旧表 sub_exec_edit 已退役） */
    private String dispatch(Dispatch dispatch, JsonNode call, long execId) {
        /* 校验节点（STEP 4）：写入 / 执行类工具落地前过一道参数自检（只读放行），拒了不落执行 */
        String invalid = validator.validate(call.path("function").path("name").asText(""),
                call.path("function").path("arguments").asText(""));
        if (invalid != null) {
            return invalid;
        }
        ToolResult outcome = dispatch.run(call, execId);
        if (outcome.write()) {
            /* 写操作收进变更集（一次执行一个 changeset，每条写操作一个 item）——
               它就是「写库清单」的正本，页面按 exec 读它（见 ExecStore#editsByExec） */
            changes.record(execId, outcome.name(), outcome.args(), outcome.content());
        }
        return outcome.content();
    }

    /**
     * 结论落成一条任务产物（{@link TaskStore#ART_TEXT}）：任务行说「谁在跑、过程如何」，
     * 产物说「跑出了什么」。
     *
     * <p>执行就是那行任务（见 {@link TaskStore#beginExec}），所以 execId 就是 taskId。
     */
    private void artifact(long execId, String title, String output) {
        if (output == null || output.isBlank()) {
            return;
        }
        tasks.addArtifact(execId, execId, TaskStore.ART_TEXT, title, output, null);
    }

    /** 落库的 messages JSON 反序列化回来做缩进展示；解析失败原样返回（供 read_subagent_run 用） */
    public static String pretty(ObjectMapper om, String json) {
        if (json == null || json.isBlank()) {
            return "";
        }
        try {
            return om.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(om.readValue(json, new TypeReference<List<JsonNode>>() {
                    }));
        } catch (Exception e) {
            return json;
        }
    }
}
