package cc.ginpika.rukksh.agent.runtime;

import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;

import cc.ginpika.rukksh.ai.core.tool.ClientEnvironmentTool;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEvent;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventBus;
import cc.ginpika.rukksh.agent.runtime.event.RuntimeEventType;
import com.fasterxml.jackson.databind.JsonNode;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 工具执行的记录器：把每一次工具调用包成一个<b>有生命周期的执行</b>（设计一 §五-2 / §六）。
 *
 * <p>包在 {@code AgentRuntime.ToolDispatch} 上——那是所有流（首页对话、圆桌成员发言）唯一的
 * 工具分发入口，于是「每次调用都有记录、都发事件」只需在一处保证。
 *
 * <p>它对结果<b>不做任何改写</b>：成功原样返回、异常原样抛出。它只负责：
 * <ul>
 *   <li>落一条 {@code running} → 终态的记录（{@link ToolExecutionStore}）；</li>
 *   <li>发 {@code TOOL_STARTED} / {@code TOOL_COMPLETED} / {@code TOOL_FAILED} 事件——事件是
 *       系统推进的基本单位，工具结果因此也进事件正本，而不是只塞回模型上下文。</li>
 * </ul>
 */
@Component
public class ToolExecutionRecorder {

    /** 结果摘要的字符上限（只留可读的一小段，全文不落库） */
    private static final int RESULT_MAX = 500;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.ai.core.tool.ToolRegistry registry;
    private final ToolExecutionStore store;
    private final RuntimeEventBus events;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore evolution;
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    public ToolExecutionRecorder(ToolExecutionStore store, RuntimeEventBus events) {
        this.store = store;
        this.events = events;
    }

    public void setEvolution(cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore evolution) {
        this.evolution = evolution;
    }

    /**
     * 执行一次工具调用，并记录其生命周期。
     *
     * @param sessionId  归属会话
     * @param taskId     归属任务（可空）
     * @param batchRunId 本次派活的批次（可空；与调用一起构成幂等键）
     * @param call       工具调用（含 name 与 arguments）
     * @param action     真正的执行动作
     */
    public String record(String sessionId, String taskId, String batchRunId, JsonNode call,
                         Supplier<String> action) {
        return recordResult(sessionId,taskId,batchRunId,call,()->new ToolResult("", "", action.get(), false));
    }

    public String recordResult(String sessionId, String taskId, String batchRunId, JsonNode call,
                               Supplier<ToolResult> action) {
        return recordResult(sessionId, taskId, batchRunId, call, action, status -> {});
    }

    public String recordResult(String sessionId, String taskId, String batchRunId, JsonNode call,
                               Supplier<ToolResult> action, Consumer<ToolResult.Status> onOutcome) {
        String name = call.path("function").path("name").asText("");
        String args = call.path("function").path("arguments").asText("");
        String callId = call.path("id").asText("");
        var scope = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.get();
        String turn = scope == null || scope.turnId() == null ? taskId : scope.turnId();
        boolean identifiable = !callId.isBlank() && turn != null;
        String idemKey = identifiable ? "call:" + idemKey(sessionId,turn,"",callId)
                : idemKey(sessionId,batchRunId,name,args);
        long id;
        try {
            id = store.start(sessionId, taskId, name, args, idemKey, false);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            var prior = store.byIdemKey(idemKey).orElseThrow(() -> duplicate);
            onOutcome.accept(ToolResult.Status.DENIED);
            return "操作已登记，禁止自动重投。请核对工具记录 #" + prior.id() + "，状态 " + prior.status();
        }
        publish(sessionId, RuntimeEventType.TOOL_STARTED, name, idemKey, null);
        try {
            ToolResult output = action.get();
            String result = output.content();
            ToolResult.Status status = output.status() == ToolResult.Status.LEGACY
                    ? legacyStatus(result) : output.status();
            onOutcome.accept(status);
            if (status != ToolResult.Status.DONE) {
                String softError = summarize(result);
                store.finish(id, status.name().toLowerCase(java.util.Locale.ROOT), softError, softError);
                publish(sessionId, RuntimeEventType.TOOL_FAILED, name, idemKey, softError);
                if (status == ToolResult.Status.FAILED) recordCognitiveSignal(sessionId, taskId,
                        cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore.SIG_TOOL_FAILURE,
                        name, softError);
            } else {
                store.finish(id, ToolExecutionStore.STATUS_DONE,
                        ClientEnvironmentTool.NAME.equals(name) ? ClientEnvironmentTool.REDACTED :
                                ConversationTools.handles(name) || "manage_project".equals(name) ? ConversationTools.REDACTED : summarize(result), null);
                publish(sessionId, RuntimeEventType.TOOL_COMPLETED, name, idemKey, null);
                recordCognitiveSignal(sessionId, taskId,
                        cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore.SIG_TOOL_RECOVERY,
                        name, "工具已恢复");
            }
            return result;
        } catch (RuntimeException e) {
            boolean mayHaveCommitted = cc.ginpika.rukksh.ai.computer.terminal.TerminalService.handles(name)
                    || cc.ginpika.rukksh.coding.integration.CodingTaskTool.NAME.equals(name)
                    || (registry != null && registry.isWriteTool(name));
            String state = e instanceof java.util.concurrent.CancellationException && !mayHaveCommitted
                    ? ToolExecutionStore.STATUS_CANCELLED : ToolExecutionStore.STATUS_UNCERTAIN;
            store.finish(id, state, null, e.getMessage());
            publish(sessionId, RuntimeEventType.TOOL_FAILED, name, idemKey, e.getMessage());

            throw e;
        }
    }

    /** Older JSON adapters still report structured status in their payload. Plain text is data. */
    static ToolResult.Status legacyStatus(String result) {
        if (result == null || result.isBlank()) {
            return ToolResult.Status.DONE;
        }
        String trimmed = result.stripLeading();
        if (trimmed.startsWith("{")) {
            try {
                var value = JSON.readTree(trimmed);
                String state = value.path("status").asText("").toLowerCase(java.util.Locale.ROOT);
                if (value.hasNonNull("error") && (state.isBlank() || value.path("status").asInt(0) >= 400)) return ToolResult.Status.FAILED;
                if ("denied".equals(state)) return ToolResult.Status.DENIED;
                if ("cancelled".equals(state)) return ToolResult.Status.CANCELLED;
                if ("uncertain".equals(state)) return ToolResult.Status.UNCERTAIN;
                if (java.util.Set.of("failed","denied","unavailable","error","cancelled","uncertain").contains(state)
                        || value.path("success").isBoolean() && !value.path("success").asBoolean()) return ToolResult.Status.FAILED;
            } catch (java.io.IOException ignored) { /* legacy plain text */ }
        }
        return ToolResult.Status.DONE;
    }

    private void recordCognitiveSignal(String sessionId, String taskId, String type, String tool, String detail) {
        if (evolution == null || detail == null || detail.isBlank()) {
            return;
        }
        try {
            var exec = cc.ginpika.rukksh.ai.core.MemoryScopeCtx.get();
            if (exec != null) evolution.recordSignal(exec, type, tool, detail);
        } catch (RuntimeException ignored) {
            // best-effort telemetry, never disrupt tool execution
        }
    }

    /** Identified calls use the provider call id within a turn. Legacy keys remain audit-only. */
    private static String idemKey(String sessionId, String batchRunId, String name, String args) {
        String rawArgs = args == null ? "" : args;
        String digest;
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(rawArgs.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            digest = java.util.HexFormat.of().formatHex(h, 0, 8);
        } catch (Exception e) {
            digest = Integer.toHexString(rawArgs.hashCode());
        }
        return (sessionId == null ? "" : sessionId) + "|" + (batchRunId == null ? "" : batchRunId)
                + "|" + name + "|" + digest;
    }

    /** 结果摘要：压平空白并截断，避免把大段产物塞进事件正本 */
    private static String summarize(String result) {
        if (result == null) {
            return null;
        }
        String flat = result.replaceAll("\\s+", " ").strip();
        return flat.length() <= RESULT_MAX ? flat : flat.substring(0, RESULT_MAX) + "…";
    }

    private void publish(String sessionId, RuntimeEventType type, String tool, String idemKey,
                         String error) {
        java.util.LinkedHashMap<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("tool", tool);
        payload.put("idemKey", idemKey);
        if (error != null) {
            payload.put("error", error);
        }
        try {
            events.publish(RuntimeEvent.of(type, sessionId, "tool", null, null, null, payload));
        } catch (RuntimeException errorPublishing) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("工具事件发布失败 {}",idemKey,errorPublishing);
        }
    }
}
