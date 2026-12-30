package cc.ginpika.rukksh.agent.runtime;

import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;
import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;

import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.ai.core.tool.ToolPurpose;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.agent.chat.ChatTrace;
import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.context.ChatProtocol;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.llm.OpenAiChatClient;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.MemorySnapshot;
import cc.ginpika.rukksh.ai.runtime.ModelLoop;
import cc.ginpika.rukksh.config.ModelTarget;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Agent 内核：<b>唯一</b>的一条「模型往返 + 工具批 + 分段」循环。
 *
 * <p>从两份逻辑同构、各写一遍的循环合并而来——{@code ChatTurnRunner.runChatInner}（会话那条流：
 * 流式、停止标志、取消落库）与 {@code AgentRunner.run}（子代理 / 心跳 / 计划：逐轮增量落库）。
 * 内核只做执行，<b>不碰任何存储</b>：拿到的 messages 进去，结论出来，过程通过 {@link Listener}
 * 与 {@link RunState} 交给调用方——于是「谁来落库、落到哪张表」完全由调用方决定。
 *
 * <p>因此它两头都不认识：既不知道 {@code chat_message}，也不知道 {@code task}。调用方把
 * 组装好的请求体（{@link Spec#body()}）与「一次工具调用该由谁办」（{@link Spec#dispatch()}）交进来，
 * 把「过程要通知谁」（{@link Spec#listener()}，可为空）与累计态的落点（{@link Spec#runState()}）备好。
 *
 * <p>工具协议约定：
 * <ul>
 *   <li>保留工具能力，直到模型给出最终回答；</li>
 *   <li>带 {@code tool_calls} 的 assistant 轮次补 {@code reasoning_content}（思考模型的续轮硬要求），
 *       工具结果按 {@code tool_call_id} 配对续在同一串 messages 上——协议闭合。</li>
 * </ul>
 *
 * <p><b>异常</b>：内核不吞异常。上游拒绝、用户停止（{@link Listener#round} / {@link Listener#deltaListener}
 * 里抛的）都原样冒泡——停止与取消是调用方的语义，内核不替它决定。
 */
@Component
public class AgentRuntime {

    private static final int DEFAULT_MAX_RETRIES = 2;
    private static final int DEFAULT_MAX_OUTPUT_CONTINUATIONS = 2;
    private static final int TRACE_BODY_CAP_CHARS = 65_536;

    private final OpenAiChatClient client;
    private final ModelLoop modelLoop;
    private cc.ginpika.rukksh.ai.memory.MemoryLiveContext liveMemory;
    private cc.ginpika.rukksh.config.ContextProps contextProps;

    @org.springframework.beans.factory.annotation.Autowired
    public AgentRuntime(OpenAiChatClient client, ModelLoop modelLoop) {
        this.client = client;
        this.modelLoop = modelLoop == null ? new ModelLoop(client) : modelLoop;
    }

    public AgentRuntime(OpenAiChatClient client) {
        this(client, new ModelLoop(client));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setLiveMemory(cc.ginpika.rukksh.ai.memory.MemoryLiveContext liveMemory) {
        this.liveMemory = liveMemory;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setContextProps(cc.ginpika.rukksh.config.ContextProps contextProps) {
        this.contextProps = contextProps;
    }

    // ---------- 契约 ----------

    public record Spec(ModelTarget target, String source, ObjectNode body, ToolDispatch dispatch,
                       Listener listener, RunState runState, ModelLoop.Steering steering,
                       ModelLoop.RequestPreparation preparation, OpenAiChatClient.CallControl control,
                       int maxRounds) {
        public Spec(ModelTarget target, String source, ObjectNode body, ToolDispatch dispatch,
                    Listener listener, RunState runState) {
            this(target, source, body, dispatch, listener, runState, null, null, null, 0);
        }
        public Spec(ModelTarget target, String source, ObjectNode body, ToolDispatch dispatch,
                    Listener listener, RunState runState, ModelLoop.Steering steering) {
            this(target, source, body, dispatch, listener, runState, steering, null, null, 0);
        }
        public Spec(ModelTarget target, String source, ObjectNode body, ToolDispatch dispatch,
                    Listener listener, RunState runState, ModelLoop.Steering steering,
                    ModelLoop.RequestPreparation preparation) {
            this(target, source, body, dispatch, listener, runState, steering, preparation, null, 0);
        }
    }

    /** 一次工具调用的执行入口：调用方决定这件工具归谁办、能不能并行 */
    public interface ToolDispatch {
        /** 落地一条调用，返回要回给模型的文本 */
        String run(JsonNode call);

        default String answerAfterTools(List<JsonNode> calls, List<String> results) { return null; }

        default String answerAfterTools(int round, List<JsonNode> calls, List<String> results) {
            return answerAfterTools(calls, results);
        }

        /** 该工具名是否可并行（默认不可并行） */
        default boolean parallelizable(String name) {
            return false;
        }
    }

    /** 执行过程的回调：全部默认空实现，调用方只覆写关心的阶段 */
    public interface Listener {
        /** 进入第 round 轮补全；用户停止可在这里抛异常解栈 */
        default void round(int round) {
        }

        /** 为第 round 轮造一个增量监听器（返回 null = 这一轮不要流式） */
        default OpenAiChatClient.DeltaListener deltaListener(int round) {
            return null;
        }

        /** 模型请求调用一次工具（在真正执行之前） */
        default void tool(JsonNode call, String name, String args) {
            tool(name, args);
        }

        default void tool(JsonNode call, String name, String args, String purpose, Long startedAtMs) {
            tool(call, name, args);
        }

        default void toolResult(JsonNode call, String text, String outcome) {
        }

        default void toolResult(JsonNode call, String text, String outcome, Long durationMs) {
            toolResult(call, text, outcome);
        }

        default void tool(String name, String args) {
        }

        /** 一轮工具往返结束（逐轮增量落库的时机） */
        default void progress() {
        }

        /** 上游拒收这次补全；调用方可记下出站形态便于排障 */
        default void rejected(int round, ObjectNode body, RuntimeException error) {
        }

        /** 本轮没给正文、回退用思考内容作答；调用方可留痕 */
        default void fallbackToReasoning(int round, int chars, String rawResponse) {
        }

        /** 本轮模型请求触发可重试失败并准备重试；流式调用方应清空本轮已输出的半截内容，防止正文拼接污染 */
        default void retrying(int round, int retry, int max, long delayMs, RuntimeException error) {
        }
    }

    /**
     * 一次执行的累计态：由<b>调用方</b>持有并传进来，内核就地写入——于是中途抛错（用户停止、
     * 上游失败）时，调用方仍读得到已经产出的那部分（取消时把半截回答落库就靠它）。
     */
    public static final class RunState {
        private final StringBuilder reasoningChain = new StringBuilder();
        private final List<ChatDtos.TraceSegment> trace = new ArrayList<>();
        // Provider IDs may repeat. Parallel workers report by call identity, then the loop commits in order.
        private final java.util.IdentityHashMap<JsonNode, ToolResult.Status> outcomes = new java.util.IdentityHashMap<>();

        public synchronized void track(JsonNode call, ToolResult.Status status) {
            if (status != ToolResult.Status.LEGACY) outcomes.put(call, status);
        }

        private synchronized String outcome(JsonNode call, String text) {
            var status = outcomes.remove(call);
            if (status == null) status = ToolExecutionRecorder.legacyStatus(text);
            return status.name().toLowerCase(java.util.Locale.ROOT);
        }

        private final List<JsonNode> toolRounds = new ArrayList<>();
        /** 本 Turn 每一次 LLM 调用的完整留痕（请求体 + 响应体），按轮次升序 */
        private final List<ChatDtos.LlmCall> llmCalls = new ArrayList<>();
        private String lastRawResponse;
        private TurnControl control;
        public void enableControl(TurnControl value) { control = value; }

        /** 累计思考链（空则为 null），分隔线与逐轮拼接规则与落库一致 */
        public String reasoning() {
            return reasoningChain.length() == 0 ? null : reasoningChain.toString();
        }

        /** 思考链的写入口（取消分支要往末尾追加半截思考） */
        public StringBuilder reasoningChain() {
            return reasoningChain;
        }

        /** 结构化分段（思考 / 工具）：可直接序列化落库 */
        public List<ChatDtos.TraceSegment> trace() {
            return trace;
        }

        /** 工具往返的原生消息（assistant 含 tool_calls + 配对 tool 结果） */
        public List<JsonNode> toolRounds() {
            return toolRounds;
        }

        /** 本 Turn 每一次 LLM 调用的留痕（请求体 + 响应体），按轮次升序 */
        public List<ChatDtos.LlmCall> llmCalls() {
            return llmCalls;
        }

        /** 最近一次补全的原始返回 */
        public String lastRawResponse() {
            return lastRawResponse;
        }
    }

    /** 这次执行怎么收的尾 */
    public enum End {
        /** 拿到最终回答 */
        ANSWERED,
        /** 模型这一轮既没正文也没思考（供应商形态异常） */
        EMPTY_CONTENT
    }

    /** 执行结果：内容为空时看 {@link #end()} 区分成因，调用方据此报错与留痕 */
    public record Result(String content, String rawResponse, End end, int round) {
    }

    // ---------- 循环 ----------

    /** Answer a follow-up while an earlier tool is still running. This completion cannot invoke tools. */
    public String replyWhileWorking(ModelTarget target, ObjectNode body, String source,
                                    OpenAiChatClient.CallControl control, MemorySnapshot snapshot,
                                    ModelLoop.RequestPreparation preparation) {
        // 保留已有 tools 前缀并通过 tool_choice="none" 禁调工具，避免含历史 tool_use 时触发 Anthropic 400 并保护缓存
        body.remove("parallel_tool_calls");
        if (body.path("tools").isArray() && !body.path("tools").isEmpty()) {
            body.put("tool_choice", "none");
        } else {
            body.remove("tool_choice");
        }
        if (control.cancelled()) { return ""; }
        if (liveMemory != null && snapshot != null) {
            var previous = MemoryLiveContext.current();
            MemoryLiveContext.restore(snapshot);
            try {
                MemoryScopeCtx.runVoid(snapshot.exec(), () -> liveMemory.refresh((ArrayNode) body.path("messages")));
            } finally {
                MemoryLiveContext.restore(previous);
            }
        }
        var prepared = preparation == null ? new ModelLoop.PreparedRequest(body, null) : preparation.prepare(0, body);
        var submission = prepared.beforeAttempt() == null ? null : prepared.beforeAttempt().apply(0);
        var response = submission == null ? client.chatRaw(target, prepared.body(), null, source, control)
                : client.chatRaw(target, prepared.body(), null, source, control, submission);
        return response.message().path("content").asText("");
    }

    /** 跑一次：多轮模型往返与工具批，直到拿到最终回答、用户停止或上游失败 */
    public Result run(Spec spec) {
        var previous = cc.ginpika.rukksh.ai.memory.MemoryLiveContext.begin((ArrayNode) spec.body().get("messages"));
        try {
            return runScoped(spec);
        } finally {
            cc.ginpika.rukksh.ai.memory.MemoryLiveContext.restore(previous);
        }
    }

    private Result runScoped(Spec spec) {
        int resolvedMaxRounds = spec.maxRounds() > 0 ? spec.maxRounds()
                : (contextProps != null ? Math.max(0, contextProps.getMaxToolRounds()) : 0);
        int resolvedRetries = contextProps != null ? Math.max(0, contextProps.getMaxModelRetries()) : DEFAULT_MAX_RETRIES;
        var hooks = new ModelLoop.Hooks() {
            private final java.util.IdentityHashMap<JsonNode, Integer> traceIndices = new java.util.IdentityHashMap<>();
            private final java.util.IdentityHashMap<JsonNode, Long> toolStartNanos = new java.util.IdentityHashMap<>();
            private final java.util.Map<String,String> privateCalls = new java.util.HashMap<>();

            // Keep live tool results in the model loop only. Both chat modes persist these traces.
            private boolean hasHistoryReferences() {
                var snapshot = MemoryLiveContext.current();
                return snapshot != null && snapshot.progress().stream().anyMatch(p -> p.reference());
            }

            private JsonNode forTrace(JsonNode message) {
                if (hasHistoryReferences() && message.path("content").asText().contains(MemoryLiveContext.START)) {
                    return ((ObjectNode) message).deepCopy().put("content", ConversationTools.REDACTED);
                }
                if ("tool".equals(message.path("role").asText())
                        && privateCalls.containsKey(message.path("tool_call_id").asText())) {
                    return ((ObjectNode) message).deepCopy().put("content", privateCalls.get(message.path("tool_call_id").asText()));
                }
                return message;
            }

            private String boundTraceBody(ObjectNode body) {
                if (privateCalls.isEmpty() && !hasHistoryReferences()) return truncateTrace(body);
                ObjectNode trace = body.objectNode().setAll(body);
                ArrayNode messages = trace.putArray("messages");
                body.path("messages").forEach(message -> messages.add(forTrace(message)));
                return truncateTrace(trace);
            }

            @Override public int maxRounds() { return resolvedMaxRounds; }
            @Override public int maxRequestRetries() { return resolvedRetries; }
            @Override public int maxOutputContinuations() { return DEFAULT_MAX_OUTPUT_CONTINUATIONS; }
            @Override public String archiveOutput(com.fasterxml.jackson.databind.JsonNode message, String name, String text) {
                return spec.preparation() == null ? null : spec.preparation().archiveOutput(message, name, text);
            }
            @Override public int maxToolOutputChars() { return spec.preparation() == null ? 32_000 : spec.preparation().maxToolOutputChars(); }
            @Override public void retrying(int round, int retry, int maximum, long delayMillis, RuntimeException error) {
                if (spec.listener() != null) {
                    spec.listener().retrying(round, retry, maximum, delayMillis, error);
                }
            }
            @Override public void beforeRound(int round, ObjectNode body) {
                if (spec.listener() != null) { spec.listener().round(round); }
            }
            @Override public void beforeAttempt(int round, int retry, ObjectNode body) {
                if (liveMemory != null) { liveMemory.refresh((ArrayNode) body.get("messages")); }
            }
            @Override public OpenAiChatClient.DeltaListener deltas(int round) {
                return spec.listener() == null ? null : spec.listener().deltaListener(round);
            }
            @Override public void response(int round, ObjectNode body, OpenAiChatClient.RawResult raw, boolean tools) {
                spec.runState().lastRawResponse = raw.rawResponse();
                spec.runState().llmCalls.add(new ChatDtos.LlmCall(round, boundTraceBody(body), raw.rawResponse(), tools));
            }
            @Override public void rejected(int round, ObjectNode body, RuntimeException error, boolean tools) {
                interrupted(round, body, tools);
                if (spec.listener() != null) { spec.listener().rejected(round, body, error); }
            }
            @Override public void interrupted(int round, ObjectNode body, boolean tools) {
                spec.runState().llmCalls.add(new ChatDtos.LlmCall(round, boundTraceBody(body), null, tools));
            }
            @Override public void reasoning(int round, String text) {
                var state = spec.runState();
                if (!state.reasoningChain.isEmpty()) { state.reasoningChain.append(ChatTrace.REASONING_SEPARATOR); }
                state.reasoningChain.append(text);
                state.trace.add(new ChatDtos.TraceSegment(ChatTrace.SEG_REASONING, text, null, null, round));
            }
            @Override public void requested(int round, JsonNode call) {
                String name = call.path("function").path("name").asText("");
                if (ExpressTool.NAME.equals(name)) return; // UI-only, no tool row or activity in chat.
                String rawArgs = call.path("function").path("arguments").asText("");
                String purpose = ToolPurpose.extract(call);
                String args = ToolPurpose.stripArgs(rawArgs);
                long startedAtMs = System.currentTimeMillis();
                toolStartNanos.put(call, System.nanoTime());
                if (ClientEnvironmentTool.NAME.equals(name)) privateCalls.put(call.path("id").asText(""),ClientEnvironmentTool.REDACTED);
                if (ConversationTools.handles(name) || "manage_project".equals(name))
                    privateCalls.put(call.path("id").asText(""),ConversationTools.REDACTED);
                traceIndices.put(call, spec.runState().trace.size());
                spec.runState().trace.add(new ChatDtos.TraceSegment(ChatTrace.SEG_TOOL, null, name, args, round,
                        null, null, null, null, purpose, startedAtMs, null));
                if (spec.listener() != null) { spec.listener().tool(call, name, args, purpose, startedAtMs); }
            }
            @Override public void toolResult(JsonNode call, String text) {
                Integer index = traceIndices.remove(call);
                Long startedNanos = toolStartNanos.remove(call);
                if (index == null) return;
                Long durationMs = startedNanos == null ? null
                        : Math.max(0L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
                String outcome = spec.runState().outcome(call, text);
                var trace = spec.runState().trace;
                trace.set(index, trace.get(index).withOutcome(outcome, null, durationMs));
                if (spec.listener() != null) {
                    spec.listener().toolResult(call, privateCalls.getOrDefault(call.path("id").asText(""), text),
                            outcome, durationMs);
                }
            }
            @Override public void message(JsonNode message) { spec.runState().toolRounds.add(forTrace(message)); }
            @Override public void interjection() {
                spec.runState().toolRounds.add(spec.body().objectNode().put(ChatTrace.INTERJECTION_MARKER, true));
            }
            @Override public void progress() { if (spec.listener() != null) { spec.listener().progress(); } }
            @Override public String answerAfterTools(int round, List<JsonNode> calls, List<String> results) {
                var control = spec.runState().control;
                if (control != null && control.answer()!=null) return control.answer();
                return spec.dispatch().answerAfterTools(round, calls, results);
            }
            @Override public void fallback(int round, String text, String raw) {
                if (spec.listener() != null) { spec.listener().fallbackToReasoning(round, text.length(), raw); }
            }
        };
        var result = modelLoop.run(
                new ModelLoop.Spec(spec.target(), spec.source(), spec.body(),
                        true,
                        calls -> spec.runState().control != null && calls.stream().anyMatch(TurnControl::handles)
                                ? spec.runState().control.accept(calls)
                                : ToolBatch.run(calls, spec.dispatch()::parallelizable, call -> {
                            if (spec.steering() != null && spec.steering().hasPending()) {
                                spec.runState().track(call, ToolResult.Status.CANCELLED);
                                return "收到用户的新消息，本次工具调用尚未执行。请先处理新消息，再判断是否仍需调用。";
                            }
                            return spec.dispatch().run(call);
                        }), hooks, spec.control(), spec.steering(), spec.preparation()));
        return new Result(result.content(), result.rawResponse(), End.valueOf(result.end().name()), result.round());
    }

    /** 防止 20 轮工具调用在 RunState.llmCalls 与 chat_message.context 中产生 O(N²) 内存与 SQLite 膨胀。 */
    private static String truncateTrace(ObjectNode body) {
        String raw = body.toString();
        if (raw.length() <= TRACE_BODY_CAP_CHARS) {
            return raw;
        }
        return raw.substring(0, TRACE_BODY_CAP_CHARS) + "…[truncated " + (raw.length() - TRACE_BODY_CAP_CHARS) + " chars]";
    }
}
