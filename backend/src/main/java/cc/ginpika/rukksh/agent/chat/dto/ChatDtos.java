package cc.ginpika.rukksh.agent.chat.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/** AI 会话请求/响应对（ChatController ↔ 前端） */
public final class ChatDtos {

    /** POST /api/chat body：sessionId 缺省=最近会话或新建；modelId/promptId 缺省=设置页默认项 */
    public record ChatRequest(String sessionId, String input, String modelId, String promptId,
                              String reasoningEffort, com.fasterxml.jackson.databind.JsonNode clientContext) {
        public ChatRequest(String sessionId, String input, String modelId, String promptId, String reasoningEffort) {
            this(sessionId, input, modelId, promptId, reasoningEffort, null);
        }

        public ChatRequest(String sessionId, String input, String modelId, String promptId) {
            this(sessionId, input, modelId, promptId, null);
        }
    }

    public record AttachmentInfo(String name, boolean image) {}

    /** messageId 可绑定到用户发起停止时看到的在途 turn。 */
    public record StopRequest(String sessionId, Long messageId) {
        public StopRequest(String sessionId) {
            this(sessionId, null);
        }
    }

    /** 停止结果：stopped=是否存在进行中的流式生成并被标记停止（false=该会话当前没有在生成的流） */
    public record StopResult(boolean stopped) {
    }

    /** messageId 定位到当前 turn 的第一条用户消息。 */
    public record SteerRequest(String sessionId, Long messageId, String input) {
    }

    /** 已保存的补充消息 id。 */
    public record SteerResult(long messageId) {
    }

    public record SteerMessage(long messageId, String input) {
    }

    public record InterimReply(long messageId, String content, String kind) {
    }

    /** 重置临时正文后仍应展示的思考和工具记录。 */
    public record OutputReset(String reasoning, List<TraceSegment> trace) {
    }

    public record ToolActivity(String callId, String name, String target, boolean running) {
    }

    /** 在途生成快照（断点续传用）：running=true 表示此刻还在生成；
     *  userText/userMessageId=本次提问原文与落库行 id（供前端续看时贴回列表、定位回退区间）；
     *  content/reasoning/trace=已产出的正文 / 思维链 / 结构化分段；error=失败原因（null=没失败）。
     *  该会话没有在途生成时返回 running=false 的空快照 */
    public record LiveRun(String sessionId, boolean running, String userText, Long userMessageId,
                          String content, String reasoning, List<TraceSegment> trace, String error,
                          List<SteerMessage> steers, List<InterimReply> interims, int round,
                          List<ToolActivity> activeTools, boolean stopped) {
    }

    /** 补全结果（sessionId=本条消息实际落入的会话；messageId=本次提问落库的行 id，供回退定位；
     *  rawResponse 为流式聚合重组的 /chat/completions 等价 JSON，供调试/思维链扩展） */
    public record ChatReply(String sessionId, Long messageId, String message, String rawResponse,
                            Boolean success, String error, boolean stopped) {
    }

    /** POST /api/sessions/{id}/rewind body：messageId=回退到该条提问之前（优先）；
     *  keep=仅保留前 N 条消息（发送失败时前端还没拿到落库 id，按序号兜底） */
    public record RewindRequest(Long messageId, Integer keep, Long lastMessageId) {
    }

    /** 回退结果：removed=被删除的消息行数（含该条提问与其后的回答） */
    public record Rewind(String sessionId, int removed) {
    }

    /** POST /api/sessions/{id}/branch body：messageId=分支点（复制到这条消息为止，含它本身） */
    public record BranchRequest(Long messageId) {
    }

    /** GET/POST /api/sessions 项：id=hub 侧 uuid；modelId/promptId/agentId/showCot/contextTrace/maxRounds/showRounds
     *  为「…」菜单在该会话的配置（modelId/promptId 为 null 表示未指定、回退设置页默认项；
     *  agentId 为 null 表示跟内置 Agent 对话）；
     *  unread=潜意识子代理投递过新消息且用户未查看；
     *  generating=该会话此刻有在途生成（前端据此发现「刚答完」并弹通知，见 ChatLiveStore） */
    public record SessionItem(String id, String title, String modelId, String promptId, String agentId,
                              String projectId, Boolean showCot, Boolean contextTrace, Integer maxRounds,
                              Boolean showRounds, Boolean unread, boolean generating, String updatedAt, boolean memoryOff,
                              long lastInteractionAt, boolean autoCompact,
                              boolean pinned, Long pinnedAt, boolean archived, Long archivedAt) {
        public SessionItem(String id, String title, String modelId, String promptId, String agentId,
                           String projectId, Boolean showCot, Boolean contextTrace, Integer maxRounds,
                           Boolean showRounds, Boolean unread, boolean generating, String updatedAt, boolean memoryOff,
                           long lastInteractionAt, boolean autoCompact) {
            this(id, title, modelId, promptId, agentId, projectId, showCot, contextTrace, maxRounds,
                    showRounds, unread, generating, updatedAt, memoryOff, lastInteractionAt, autoCompact,
                    false, null, false, null);
        }
    }

    /** PUT /api/sessions/{id}/title 请求体：手动重命名会话 */
    public record RenameRequest(String title) {
    }

    /** PUT /api/sessions/{id}/pin 请求体：置顶 / 取消置顶会话 */
    public record PinRequest(Boolean pinned) {
    }

    /** PUT /api/sessions/{id}/archive 请求体：归档 / 取消归档会话 */
    public record ArchiveRequest(Boolean archived) {
    }

    /** 会话配置（「…」菜单在该会话的选择）：modelId/promptId=null 回退设置页默认项；
     *  agentId=null 跟内置 Agent 对话（用全局提示词）；
     *  contextTrace=是否把历史思考与工具调用回灌上下文；maxRounds=兼容旧客户端的废弃字段，恒为 0，不限制轮数；
     *  showRounds=思维链分段是否在右侧标轮次 */
    public record SessionConfig(String id, String modelId, String promptId, String agentId, Boolean showCot,
                                Boolean contextTrace, Integer maxRounds, Boolean showRounds, Boolean autoCompact) {
    }

    /** PUT /api/sessions/{id}/config body：仅传需要改的字段，null 项保持原值 */
    public record ConfigRequest(String modelId, String promptId, String agentId, Boolean showCot,
                                Boolean contextTrace, Integer maxRounds, Boolean showRounds, Boolean autoCompact) {
    }

    /** assistant 的一次思考分段：type=reasoning（普通思考，text=思考内容）|
     *  tool（工具调用，name=工具名，args=调用参数 JSON）；前端按段渲染折叠块。
     *  round=本段属于第几轮工具往返（0 基），供前端在每段右侧标轮次；
     *  早于该字段落库的旧数据为 null（前端按「每段思考开启新一轮」回推） */
    public record TraceSegment(String type, String text, String name, String args, Integer round,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Long progressMs,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String callId,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String result,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String outcome,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String purpose,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Long startedAtMs,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Long durationMs) {
        public TraceSegment(String type, String text, String name, String args, Integer round) {
            this(type, text, name, args, round, null, null, null, null, null, null, null);
        }

        public TraceSegment(String type, String text, String name, String args, Integer round,
                            Long progressMs, String callId, String result, String outcome) {
            this(type, text, name, args, round, progressMs, callId, result, outcome, null, null, null);
        }

        public TraceSegment withProgressMs(Long ms) {
            return new TraceSegment(type, text, name, args, round, ms, callId, result, outcome,
                    purpose, startedAtMs, durationMs);
        }

        public TraceSegment withOutcome(String status, String visibleResult) {
            return withOutcome(status, visibleResult, durationMs);
        }

        public TraceSegment withOutcome(String status, String visibleResult, Long elapsedMs) {
            return new TraceSegment(type, text, name, args, round, progressMs, callId, visibleResult, status,
                    purpose, startedAtMs, elapsedMs);
        }
    }

    public record ToolResult(String callId, String result, String outcome,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Long durationMs) {
        public ToolResult(String callId, String result) { this(callId, result, null, null); }
        public ToolResult(String callId, String result, String outcome) { this(callId, result, outcome, null); }
    }

    /** 子代理结论气泡的元信息（kind=subagent 时才有）：title=标题、summary=摘要
     *  （二者由模型把长报告压缩而来，失败时本地截取兜底）、status=done|failed、
     *  execId=执行 id（可在潜意识页按它回看检索过程） */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SubagentBrief(String title, String summary, String status, Long execId) {
    }

    /** GET /api/sessions/{id}/messages 消息行（仅 user/assistant，按行序）；
     *  reasoning=assistant 的思维链纯文本（CoT，可能为 null）；trace=其结构化分段
     *  （可能为 null：非推理模型，或早于分段功能落库的旧消息），仅供回放展示；
     *  kind=消息形态（null=普通对话，subagent=子代理结论气泡）；content 恒为完整正文
     *  （子代理气泡的完整结论也在此，前端点开弹窗看它），subagent 为气泡元信息（普通对话为 null） */
    public record MessageRow(Long id, String role, String content, String reasoning,
                             List<TraceSegment> trace, String kind, SubagentBrief subagent,
                             String createdAt, List<AttachmentInfo> attachments, boolean stopped, String agentId) {
    }

    /** POST /api/sessions 返回（v6：带上项目绑定，前端据此显示项目标签） */
    public record NewSession(String id, String projectId) {
    }

    /** POST /api/sessions / PUT /api/sessions/{id}/project 请求体（projectId 为空 = 无项目） */
    public record ProjectBind(String projectId, Boolean memoryOff) {
    }

    /** DELETE /api/sessions/{id} 返回：removed=一并删除的消息行数 */
    public record SessionDeleted(String sessionId, int removed) {
    }

    /** DELETE /api/sessions 返回：按 Agent 批量清空历史对话的结果 */
    public record SessionsCleared(int deletedSessions, int removedMessages,
                                  int skippedRunning, List<String> deletedIds) {
    }

    /** 一次 LLM 调用的完整留痕：round=该 Turn 内的第几轮（0 基）；request=当时真正发出的请求体 JSON
     *  （含 model / messages / tools / stream）；response=收到的响应体 JSON（该轮失败为 null）；
     *  withTools=该轮是否带工具面（无可用工具时为 false） */
    public record LlmCall(int round, String request, String response, boolean withTools) {
    }

    /** 某条回答（一个 Turn）的全部 LLM 调用留痕；calls 按轮次升序 */
    public record TurnCalls(long replyMessageId, List<LlmCall> calls) {
    }

    /** 一个 Turn 在请求体 messages 中的切片：from（含）~ to（不含）；source=触发来源
     *  （USER_INPUT / SUBAGENT_REPORT / HEARTBEAT / PLAN / SYSTEM）；replyMessageId=回答行 id
     *  （在途 / 未落定为 null，前端据此决定是否展示「请求 / 响应」按钮） */
    public record TurnSpan(int from, int to, String source, Long replyMessageId) {
    }

    /** 请求体 messages 中的一段语义切片（与 Prefix-Stable 上下文架构对齐）：
     *  kind = system（静态系统前缀）| continuation（历史压缩交接）| turn（历史对话轮次）| reminder（动态上下文提醒）；
     *  sources = 落入该区间的全部来源名（去重保序）；replyMessageId 仅 kind=turn 且已有落定回答时非空。 */
    public record ContextSegment(int from, int to, String kind, List<String> sources, Long replyMessageId) {
    }

    /** 原始上下文预览：body 为按当前会话配置组装的请求体（model + messages + tools）；
     *  turns=各 Turn 在 messages 中的切片（仅用于按 Turn 对齐与回看，保持兼容）；
     *  segments=全部消息按 Prefix-Stable 架构对齐的语义分段切片（仅用于前端展示，复制 JSON 时只取 body） */
    public record RawContext(ObjectNode body, List<TurnSpan> turns, List<ContextSegment> segments) {
        public RawContext(ObjectNode body, List<TurnSpan> turns) {
            this(body, turns, List.of());
        }
    }

    /** 当前会话的只读输入预估，输出与安全预留单列。 */
    public record ContextUsage(int windowTokens, long systemTokens, long dialogueTokens, long contextTokens,
                               long toolTokens, long overheadTokens, long reservedOutputTokens, long safetyTokens,
                               int compactedMessages, int retainedTurns, boolean compacting, Long lastInputTokens) {}

    /** 一条任务段 / 副本窗口（R1）：id / 名称 / 临时角色 / 任务约束 / 状态（active|ended）/ 创建时间 / 是否主线分叉副本 */
    public record SceneItem(Long id, String name, String rolePrompt, String constraints,
                            String status, String createdAt, boolean forked) {
        public SceneItem(Long id, String name, String rolePrompt, String constraints,
                         String status, String createdAt) {
            this(id, name, rolePrompt, constraints, status, createdAt, false);
        }
    }

    /** GET /api/sessions/{id}/scenes 返回：当前活动段 + 可恢复历史段 + 可抛弃副本开关状态 */
    public record SceneState(SceneItem active, List<SceneItem> resumable,
                             boolean forkEnabled, Boolean forkOverride) {
        public SceneState(SceneItem active, List<SceneItem> resumable) {
            this(active, resumable, false, null);
        }
    }

    /** POST /api/sessions/{id}/scenes 请求体：开始任务段（名称 + 可选临时角色 / 任务约束） */
    public record SceneStartRequest(String name, String rolePrompt, String constraints) {
    }

    /** POST /api/sessions/{id}/scenes/fork 请求体：从主线分叉可抛弃副本窗口 */
    public record SceneForkRequest(String name, String rolePrompt, String constraints, Integer inheritTurns) {
    }

    /** POST /api/sessions/{id}/scenes/{sceneId}/settle 请求体：结算副本（merge_summary | discard） */
    public record SceneSettleRequest(String mode, String outcome) {
    }

    /** POST /api/sessions/{id}/scenes/{sceneId}/settle 返回 */
    public record SceneSettleResult(SceneItem scene, String mode, String summary, Long mergedMessageId) {
    }

    /** PUT /api/sessions/{id}/scenes/branching 请求体：切换会话级可抛弃副本窗口开关（true/false/null=自动） */
    public record SceneBranchingRequest(Boolean enabled) {
    }

    /** POST /api/sessions/{id}/compact 请求体：keepTurns 为保留原文的最近轮数（缺省 2） */
    public record CompactRequest(Integer keepTurns) {
    }

    /** POST /api/sessions/{id}/compact 返回：压缩是否生效、新的 cutoffMessageId、已压缩消息数与摘要 */
    public record CompactResult(boolean compacted, Long cutoffMessageId, int compactedCount, String summary) {
    }

    private ChatDtos() {
    }
}
