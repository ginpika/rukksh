package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.web.support.ClientEnvironmentReader;
import cc.ginpika.rukksh.agent.chat.ChatTurnRunner;
import cc.ginpika.rukksh.agent.chat.ChatAttachments;
import cc.ginpika.rukksh.agent.chat.ChatCompactionService;
import cc.ginpika.rukksh.agent.chat.ChatContextManifests;
import cc.ginpika.rukksh.agent.chat.ChatContextService;
import cc.ginpika.rukksh.agent.chat.ChatScenes;
import cc.ginpika.rukksh.agent.chat.ChatSessionService;
import cc.ginpika.rukksh.agent.chat.ChatLiveStore;
import cc.ginpika.rukksh.agent.chat.ChatStream;
import cc.ginpika.rukksh.agent.chat.SessionTasks;
import cc.ginpika.rukksh.todo.TodoDtos;
import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.web.support.ChatAttachmentParser;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * AI 会话接口（B4）：/api/sessions*、/api/chat（SSO 门禁见 WebConfig/SsoInterceptor）。
 *
 * <p>传输层负责 HTTP / SSE，生成、会话管理与在途续传由对应应用服务处理。
 */
@RestController
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    /** 包含 ComfyUI 等长工具等待；覆盖最长 3600s 工作流并为模型收尾留余量。 */
    private static final long STREAM_TIMEOUT_MS = 3_900_000L;

    private final ClientEnvironmentReader environments;
    private final ChatTurnRunner turns;
    private final ChatContextService context;
    private final ChatContextManifests manifests;
    private final ChatSessionService sessions;
    private final ChatLiveStore live;
    private final SessionTasks todo;
    private final ChatScenes sceneService;
    private final ChatCompactionService compaction;
    private final ObjectMapper om;
    /** 流式会话在独立线程里跑（虚拟线程）：边收 LLM 边推前端，不占请求线程 */
    private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public ChatController(ChatTurnRunner turns, ChatContextService context, ChatSessionService sessions,
                          ChatLiveStore live, SessionTasks todo, ChatScenes sceneService,
                          ChatCompactionService compaction, ObjectMapper om,
                          ChatContextManifests manifests, ClientEnvironmentReader environments) {
        this.environments = environments;
        this.turns = turns;
        this.context = context;
        this.manifests = manifests;
        this.sessions = sessions;
        this.live = live;
        this.todo = todo;
        this.sceneService = sceneService;
        this.compaction = compaction;
        this.om = om;
    }

    @PostMapping("/api/chat")
    public ChatDtos.ChatReply chat(@RequestBody ChatDtos.ChatRequest req, jakarta.servlet.http.HttpServletRequest http) {
        String input = req.input() == null ? "" : req.input().trim();
        if (input.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "input 为空");
        }
        try (var actor = cc.ginpika.rukksh.ai.core.UserScope.bind(codingOwner(http))) {
            return turns.chatFromClient(req, input, actorId(http), null, List.of(),
                    environments.capture(http, req.clientContext()));
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
        }
    }

    /**
     * 流式会话：SSE 依次推送 meta（user 落库 id）/ round（工具轮边界）/
     * reasoning、content（增量片段）/ tool（一次工具调用：name+args）。
     * 补充消息、阶段回复和丢弃临时输出分别推送 steer、interim、reset。
     * 结束推 done（完整回复），异常推 error。
     *
     * <p>每一片增量同时写进在途生成仓（经 {@link ChatLiveStore}）：发起方这条连接断了（刷新页面等）
     * 不再中断生成，结果照常落库、在途状态也让后来者能续看（见下面的续传流）。
     */
    @PostMapping(value = "/api/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody ChatDtos.ChatRequest req, jakarta.servlet.http.HttpServletRequest http) {
        String input = req.input() == null ? "" : req.input().trim();
        if (input.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "input 为空");
        }
        return streamChat(req, input, List.of(), http);
    }

    @PostMapping(value = "/api/chat/stream/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatWithAttachments(@RequestPart("request") ChatDtos.ChatRequest req,
            @RequestPart("files") List<MultipartFile> files, HttpServletRequest http) {
        List<ChatAttachments.Content> attachments;
        try {
            attachments = ChatAttachmentParser.read(files);
        } catch (IllegalArgumentException error) {
            throw new RejectedAttachment(error.getMessage());
        }
        String input = blank(req.input()) ? "请查看附件。" : req.input().trim();
        return streamChat(req, input, attachments, http);
    }

    @ExceptionHandler(RejectedAttachment.class)
    public ResponseEntity<Map<String, String>> invalidAttachment(RejectedAttachment error) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", error.getMessage()));
    }

    private static final class RejectedAttachment extends RuntimeException {
        RejectedAttachment(String message) { super(message); }
    }

    private SseEmitter streamChat(ChatDtos.ChatRequest req, String input,
            List<ChatAttachments.Content> attachments, HttpServletRequest http) {
        String owner = codingOwner(http);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        var environment = environments.capture(http, req.clientContext());
        LiveChatStream stream = new LiveChatStream(emitter, input, actorId(http));
        streamExecutor.execute(() -> {
            try (var actor = cc.ginpika.rukksh.ai.core.UserScope.bind(owner)) {
                ChatDtos.ChatReply reply = turns.chatFromClient(req, input, stream.actorId(), stream, attachments, environment);
                stream.finish(reply);
            } catch (ChatStream.ChatCancelledException e) {
                /* 用户主动停止且无任何正文产出：在途状态落定（有正文的部分回答已由 service 落库），静默收尾不推 error */
                stream.finish(null);
            } catch (Exception e) {
                String msg = e instanceof ResponseStatusException error && error.getReason() != null
                        ? error.getReason() : e.getMessage() == null ? e.toString() : e.getMessage();
                /* 出错即落日志（含堆栈），便于回溯「请求被打断」的具体成因 */
                log.warn("流式会话失败：sessionId={} error={}", req.sessionId(), msg, e);
                stream.fail(msg);
            }
        });
        return emitter;
    }

    /** 发起方与续传方的事件顺序保持一致，即使补充消息和模型输出来自不同线程。 */
    private final class LiveChatStream implements ChatStream {
        private final SseEmitter emitter;
        private final String userText;
        private final String actorId;
        private final AtomicBoolean alive = new AtomicBoolean(true);
        private ChatLiveStore.Run run;

        private LiveChatStream(SseEmitter emitter, String userText, String actorId) {
            this.emitter = emitter;
            this.userText = userText;
            this.actorId = actorId;
        }

        @Override
        public boolean steerable() {
            return true;
        }

        @Override
        public String actorId() {
            return actorId;
        }

        @Override
        public synchronized void meta(String sessionId, long messageId) {
            run = live.start(sessionId, messageId, userText);
            send("meta", Map.of("sessionId", sessionId, "messageId", messageId));
        }

        @Override
        public synchronized void round(int round) {
            live.round(run, round);
            send("round", Map.of("round", round));
        }

        @Override
        public synchronized void delta(String reasoning, String content) {
            Long progressMs = live.delta(run, reasoning, content);
            if (reasoning != null) {
                send("reasoning", Map.of("delta", reasoning));
            }
            if (content != null) {
                send("content", progressMs == null ? Map.of("delta", content) : Map.of("delta", content, "progressMs", progressMs));
            }
        }

        @Override
        public synchronized void tool(String callId, String name, String args) {
            tool(callId, name, args, null, null);
        }

        @Override
        public synchronized void tool(String callId, String name, String args, String purpose, Long startedAtMs) {
            send("tool", live.tool(run, callId, name, args, purpose, startedAtMs));
        }

        @Override
        public synchronized void toolResult(String callId, String result, String outcome) {
            toolResult(callId, result, outcome, null);
        }

        @Override
        public synchronized void toolResult(String callId, String result, String outcome, Long durationMs) {
            var event = new ChatDtos.ToolResult(callId, result, outcome, durationMs);
            live.toolResult(run, event);
            send("tool_result", event);
        }

        @Override
        public synchronized void toolActivity(String callId, String name, String target, boolean running) {
            var activity = new ChatDtos.ToolActivity(callId, name, target, running);
            if (live.activity(run, activity)) {
                send("activity", activity);
            }
        }

        @Override
        public synchronized void steer(long messageId, String input) {
            var message = new ChatDtos.SteerMessage(messageId, input);
            live.steer(run, message);
            send("steer", message);
        }

        @Override
        public synchronized void interim(long messageId, String content) {
            publishInterim(new ChatDtos.InterimReply(messageId, content, "steer_reply"));
        }

        @Override
        public synchronized void expression(String agentId, String expression) {
            var event = Map.of("agentId", agentId, "expression", expression);
            live.expression(run, event);
            send("expression", event);
        }

        @Override
        public synchronized void progress(long messageId, String content) {
            publishInterim(new ChatDtos.InterimReply(messageId, content, SpeakTool.KIND));
        }

        private void publishInterim(ChatDtos.InterimReply reply) {
            live.interim(run, reply);
            send("interim", reply);
        }

        @Override
        public synchronized void reset(int round) {
            send("reset", live.reset(run, round));
        }

        private synchronized void finish(ChatDtos.ChatReply reply) {
            if (run != null) {
                ChatDtos.LiveRun snapshot = live.finish(run, reply == null ? "" : reply.message(),
                        reply == null || reply.stopped());
                if (reply == null) {
                    reply = new ChatDtos.ChatReply(snapshot.sessionId(), snapshot.userMessageId(), "", null, true, null, true);
                }
            }
            if (reply != null) {
                send("done", reply);
            }
            emitter.complete();
        }

        private synchronized void fail(String error) {
            if (run != null) {
                live.fail(run, error);
            }
            send("error", Map.of("error", error));
            emitter.complete();
        }

        private void send(String name, Object payload) {
            sendQuiet(emitter, alive, name, payload);
        }
    }

    /** 该会话此刻的在途生成快照（前端刷新后先查它：running=true 才去订阅下面的续传流） */
    @GetMapping("/api/sessions/{id}/live")
    public ChatDtos.LiveRun live(@PathVariable String id) {
        return live.snapshot(id);
    }

    /**
     * 续传流：先推一份完整快照（snapshot），再接着推后续 round / delta / tool / activity，
     * 收尾推 done / error（payload 同为快照，running 已是 false）。
     *
     * <p>该会话没有在途生成时只推一份 snapshot（running=false）即收尾，前端据此照常走历史加载。
     * 生成超过本流的最长保持时长时连接会被掐断，前端重新查一次快照再挂上即可（增量不会丢：快照即全量）。
     */
    @GetMapping(value = "/api/sessions/{id}/live/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter liveStream(@PathVariable String id) {
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        AtomicBoolean alive = new AtomicBoolean(true);
        boolean attached = live.attach(id, (name, payload) -> {
            boolean sent = sendQuiet(emitter, alive, name, payload);
            if ("done".equals(name) || "error".equals(name)) {
                emitter.complete();
                return false;
            }
            return sent;
        });
        if (!attached && alive.get()) {
            emitter.complete();
        }
        return emitter;
    }

    /**
     * 停止该会话进行中的流式生成（前端发送按钮在等待期间变成的「停止」按钮调用）：
     * 通知后端当前等待的响应不再需要——生成线程停止等待/消费 LLM 输出，
     * 已产出的部分回答照常落库。stopped=false 表示该会话当前没有进行中的流。
     */
    @PostMapping("/api/chat/stop")
    public ChatDtos.StopResult stop(@RequestBody ChatDtos.StopRequest req, jakarta.servlet.http.HttpServletRequest http) {
        boolean stopped = req != null && (req.messageId() == null ? turns.requestStop(req.sessionId())
                : turns.requestStop(req.sessionId(), req.messageId(), actorId(http)));
        return new ChatDtos.StopResult(stopped);
    }

    @PostMapping("/api/chat/steer")
    public ChatDtos.SteerResult steer(@RequestBody ChatDtos.SteerRequest req,
                                     jakarta.servlet.http.HttpServletRequest http) {
        String input = req.input() == null ? "" : req.input().trim();
        if (blank(req.sessionId()) || req.messageId() == null || req.messageId() <= 0 || input.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "补充消息需要会话、当前轮次和正文");
        }
        return new ChatDtos.SteerResult(turns.steer(req.sessionId(), req.messageId(), input, actorId(http)));
    }

    @GetMapping("/api/sessions")
    public List<ChatDtos.SessionItem> sessions(@RequestParam(defaultValue = "false") boolean includeArchived) {
        return sessions.list(includeArchived);
    }

    /** 最近正文的轻量预览：不打开会话，不清未读。 */
    @GetMapping("/api/sessions/previews")
    public Map<String, String> sessionPreviews() {
        return sessions.previews();
    }

    /**
     * 新建会话。可带 {@code projectId} 绑定项目（memory-v6 §15.2）——项目决定记忆归属：
     * 真实项目的共享事实按项目隔离，会话提炼的 L2 私有记忆按来源会话隔离。
     */
    @PostMapping("/api/sessions")
    public ChatDtos.NewSession createSession(@RequestBody(required = false) ChatDtos.ProjectBind req) {
        return sessions.create(req == null ? null : req.projectId(), req != null && Boolean.TRUE.equals(req.memoryOff()));
    }

    /** 绑定 / 解绑会话所属项目（记忆作用域切换：旧项目条目不删除、只是不再注入） */
    @PutMapping("/api/sessions/{id}/project")
    public ChatDtos.NewSession bindProject(@PathVariable String id,
                                          @RequestBody(required = false) ChatDtos.ProjectBind req) {
        return sessions.setProject(id, req == null ? null : req.projectId());
    }

    /** 重命名单聊会话 */
    @PutMapping("/api/sessions/{id}/title")
    public ChatDtos.SessionItem renameSession(@PathVariable String id,
                                              @RequestBody(required = false) ChatDtos.RenameRequest req) {
        return sessions.rename(id, req == null ? null : req.title());
    }

    /** 置顶 / 取消置顶单聊会话 */
    @PutMapping("/api/sessions/{id}/pin")
    public ChatDtos.SessionItem pinSession(@PathVariable String id,
                                           @RequestBody(required = false) ChatDtos.PinRequest req) {
        return sessions.setPinned(id, req != null && Boolean.TRUE.equals(req.pinned()));
    }

    /** 归档 / 取消归档单聊会话 */
    @PutMapping("/api/sessions/{id}/archive")
    public ChatDtos.SessionItem archiveSession(@PathVariable String id,
                                               @RequestBody(required = false) ChatDtos.ArchiveRequest req) {
        return sessions.setArchived(id, req != null && Boolean.TRUE.equals(req.archived()));
    }

    /** 清空指定 Agent（缺省/builtin 为主 Agent）的全部单聊历史会话（跳过正在生成的会话） */
    @DeleteMapping("/api/sessions")
    public ChatDtos.SessionsCleared clearSessions(@RequestParam(required = false) String agentId) {
        return sessions.clearByAgent(agentId);
    }

    /** 删除会话（含其消息正本）：最近会话列表的删除按钮调用 */
    @DeleteMapping("/api/sessions/{id}")
    public ChatDtos.SessionDeleted deleteSession(@PathVariable String id) {
        return sessions.delete(id);
    }

    @GetMapping("/api/sessions/{id}/messages")
    public List<ChatDtos.MessageRow> messages(@PathVariable String id) {
        try {
            return sessions.messages(id);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
        }
    }

    @GetMapping("/api/sessions/{id}/messages/{messageId}/tools/{index}")
    public ResponseEntity<ChatDtos.ToolResult> toolResult(@PathVariable String id, @PathVariable long messageId,
                                                         @PathVariable int index) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ChatDtos.ToolResult(null, sessions.toolResult(id, messageId, index)));
    }

    @GetMapping("/api/sessions/{id}/messages/{messageId}/attachments/{index}")
    public ResponseEntity<byte[]> attachment(@PathVariable String id, @PathVariable long messageId,
                                             @PathVariable int index) {
        var file = sessions.attachment(id, messageId, index);
        MediaType type = switch (file.mediaType()) {
            case "image/png" -> MediaType.IMAGE_PNG;
            case "image/jpeg" -> MediaType.IMAGE_JPEG;
            case "image/gif" -> MediaType.IMAGE_GIF;
            case "text/plain" -> new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8);
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件格式不可预览");
        };
        byte[] body = file.image() ? attachmentImageBytes(file) : file.value().getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type)
                .header("X-Content-Type-Options", "nosniff").body(body);
    }

    private static byte[] attachmentImageBytes(ChatAttachments.Content file) {
        String prefix = "data:" + file.mediaType() + ";base64,";
        if (!file.value().startsWith(prefix)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "图片附件不可用");
        }
        try {
            return Base64.getDecoder().decode(file.value().substring(prefix.length()));
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "图片附件不可用");
        }
    }

    @GetMapping("/api/sessions/{id}/todos")
    public List<TodoDtos.Item> todos(@PathVariable String id,HttpServletRequest http) {
        return todo.list(PersonalTodoController.owner(http),id);
    }

    @PostMapping("/api/sessions/{id}/todos")
    public TodoDtos.Item createTodo(@PathVariable String id,@RequestBody TodoDtos.ItemRequest body,HttpServletRequest http) {
        return todo.create(PersonalTodoController.owner(http),id,body);
    }

    @PutMapping("/api/sessions/{id}/todos/{todoId}")
    public TodoDtos.Item linkTodo(@PathVariable String id,@PathVariable String todoId,HttpServletRequest http) {
        return todo.attach(PersonalTodoController.owner(http),id,todoId);
    }

    @DeleteMapping("/api/sessions/{id}/todos/{todoId}")
    public TodoDtos.Deleted unlinkTodo(@PathVariable String id,@PathVariable String todoId,HttpServletRequest http) {
        todo.detach(PersonalTodoController.owner(http),id,todoId);
        return new TodoDtos.Deleted(true);
    }

    @GetMapping("/api/sessions/{id}/steps")
    public List<SessionTasks.Step> steps(@PathVariable String id,HttpServletRequest http) {
        return todo.steps(PersonalTodoController.owner(http),id);
    }

    @PostMapping("/api/sessions/{id}/steps/{stepId}/todo")
    public TodoDtos.Item keepStep(@PathVariable String id,@PathVariable long stepId,HttpServletRequest http) {
        return todo.promote(PersonalTodoController.owner(http),id,stepId);
    }

    /** 以会话当前配置重组上下文预览，并附各 Turn 在 messages 中的切片。 */
    @GetMapping("/api/sessions/{id}/raw-context")
    public ChatDtos.RawContext rawContext(@PathVariable String id, HttpServletResponse response) {
        response.setHeader("X-Rukksh-Context-Kind", "preview");
        return context.rawContext(id);
    }

    @GetMapping("/api/sessions/{id}/context-usage")
    public ChatDtos.ContextUsage contextUsage(@PathVariable String id, @RequestParam(required = false) String modelId,
                                             HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return context.contextUsage(id, modelId);
    }

    /** 单聊试点实际出站请求的元数据，按模型请求尝试与 HTTP 正文发送区分。 */
    @GetMapping("/api/sessions/{id}/context-manifests")
    public List<ChatContextManifests.Manifest> contextManifests(@PathVariable String id,
            @RequestParam(required = false) Long turnId, @RequestParam(defaultValue = "30") int limit,
            HttpServletRequest http, HttpServletResponse response) {
        response.setHeader("X-Rukksh-Context-Kind", "outbound");
        response.setHeader("Cache-Control", "no-store");
        return manifests.recent(id, actorId(http), turnId, limit);
    }

    /** 某条回答（一个 Turn）的 LLM 调用留痕：每一轮真正发出的请求体与收到的响应体。
     *  「查看原始上下文」里每个 Turn 的「请求 / 响应」按钮调用（replyMessageId 取自 raw-context 的切片） */
    @GetMapping("/api/sessions/{id}/turns/{replyMessageId}/llm-calls")
    public ChatDtos.TurnCalls turnCalls(@PathVariable String id, @PathVariable long replyMessageId) {
        return context.turnCalls(id, replyMessageId);
    }

    /** 会话配置（「…」菜单在该会话的选择：模型 / 提示词 / 是否显示 CoT）：仅更新传入的字段 */
    @PutMapping("/api/sessions/{id}/config")
    public ChatDtos.SessionConfig updateConfig(@PathVariable String id,
                                               @RequestBody ChatDtos.ConfigRequest req) {
        return sessions.updateConfig(id, req);
    }

    /** 回退到某条提问之前：该条及其后的消息一并删除 */
    @PostMapping("/api/sessions/{id}/rewind")
    public ChatDtos.Rewind rewind(@PathVariable String id, @RequestBody ChatDtos.RewindRequest req) {
        return sessions.rewind(id,
                req == null ? null : req.messageId(),
                req == null ? null : req.keep(), req == null ? null : req.lastMessageId());
    }

    /** 分支：以某条消息为界，创建一个副本会话——源会话到此为止的转录整段复制进新会话 */
    @PostMapping("/api/sessions/{id}/branch")
    public ChatDtos.NewSession branch(@PathVariable String id,
                                      @RequestBody ChatDtos.BranchRequest req) {
        return sessions.branch(id, req == null ? null : req.messageId());
    }

    /** 结构化压缩当前会话（或当前活动任务段）的较早历史，保留最近 keepTurns 轮原文，不删转录。 */
    @PostMapping("/api/sessions/{id}/compact")
    public ChatDtos.CompactResult compact(@PathVariable String id,
                                          @RequestBody(required = false) ChatDtos.CompactRequest req) {
        int keepTurns = req != null && req.keepTurns() != null && req.keepTurns() > 0 ? req.keepTurns() : 2;
        var cp = compaction.compact(id, keepTurns);
        if (cp == null) {
            return new ChatDtos.CompactResult(false, null, 0, null);
        }
        return new ChatDtos.CompactResult(true, cp.cutoffMessageId(), cp.compactedCount(), cp.summary());
    }

    // ---------- 任务段（R1）：同一会话内显式切换工作内容 ----------

    /** 当前活动任务段与可恢复任务段 */
    @GetMapping("/api/sessions/{id}/scenes")
    public ChatDtos.SceneState scenes(@PathVariable String id) {
        var state = sceneService.state(id);
        boolean forkEnabled = context != null && context.isSceneForkEnabled(id);
        Boolean forkOverride = sceneService.sceneForkOverride(id);
        return new ChatDtos.SceneState(toItem(state.active()),
                state.resumable().stream().map(ChatController::toItem).toList(),
                forkEnabled, forkOverride);
    }

    /** 开始一段任务：名称 + 可选临时角色 / 任务约束；只在安全点提交（生成中拒绝） */
    @PostMapping("/api/sessions/{id}/scenes")
    public ChatDtos.SceneItem startScene(@PathVariable String id,
                                         @RequestBody(required = false) ChatDtos.SceneStartRequest req) {
        return toItem(sceneService.start(id,
                req == null ? null : req.name(),
                req == null ? null : req.rolePrompt(),
                req == null ? null : req.constraints()));
    }

    /** 结束当前任务段：回到普通聊天，此前的普通段与刚结束的任务段不再默认回放 */
    @PostMapping("/api/sessions/{id}/scenes/{sceneId}/end")
    public ChatDtos.SceneItem endScene(@PathVariable String id, @PathVariable long sceneId) {
        return toItem(sceneService.end(id, sceneId));
    }

    /** 恢复已有任务段：仍有效的约束与续接重新装配，退出期间的其他过程不自动进入 */
    @PostMapping("/api/sessions/{id}/scenes/{sceneId}/resume")
    public ChatDtos.SceneItem resumeScene(@PathVariable String id, @PathVariable long sceneId) {
        return toItem(sceneService.resume(id, sceneId));
    }

    /** 从主线分叉可抛弃副本窗口（如 RP 战斗/日常支线）：只读继承主线大纲与最近 inheritTurns 轮 */
    @PostMapping("/api/sessions/{id}/scenes/fork")
    public ChatDtos.SceneItem forkScene(@PathVariable String id,
                                        @RequestBody(required = false) ChatDtos.SceneForkRequest req) {
        int inherit = req != null && req.inheritTurns() != null ? req.inheritTurns() : 4;
        return toItem(sceneService.fork(id,
                req == null ? null : req.name(),
                req == null ? null : req.rolePrompt(),
                req == null ? null : req.constraints(),
                inherit));
    }

    /** 结算当前副本窗口：mode=merge_summary（提炼结算回主线）或 discard（直接丢弃），无损保留主线历史与缓存 */
    @PostMapping("/api/sessions/{id}/scenes/{sceneId}/settle")
    public ChatDtos.SceneSettleResult settleScene(@PathVariable String id, @PathVariable long sceneId,
                                                  @RequestBody(required = false) ChatDtos.SceneSettleRequest req) {
        ChatScenes.SettleMode mode = req != null && "discard".equalsIgnoreCase(req.mode())
                ? ChatScenes.SettleMode.DISCARD : ChatScenes.SettleMode.MERGE_SUMMARY;
        var res = sceneService.settle(id, sceneId, mode, req == null ? null : req.outcome());
        return new ChatDtos.SceneSettleResult(toItem(res.scene()), res.mode().name().toLowerCase(),
                res.summary(), res.mergedMessageId());
    }

    /** 切换会话级可抛弃副本窗口开关（true=强制开，false=强制关，null=按项目创作属性自动判定） */
    @PutMapping("/api/sessions/{id}/scenes/branching")
    public java.util.Map<String, Object> setSceneBranching(@PathVariable String id,
                                                           @RequestBody(required = false) ChatDtos.SceneBranchingRequest req) {
        Boolean saved = sceneService.setSceneForkEnabled(id, req == null ? null : req.enabled());
        java.util.LinkedHashMap<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("sessionId", id);
        out.put("enabled", saved);
        return out;
    }

    private static ChatDtos.SceneItem toItem(ChatScenes.SceneRow row) {
        if (row == null) {
            return null;
        }
        boolean forked = row.parentContext() != null && !row.parentContext().isBlank();
        return new ChatDtos.SceneItem(row.id(), row.name(), row.rolePrompt(),
                row.constraints(), row.status(), iso(row.createdAt()), forked);
    }

    private static String iso(long ms) {
        return java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms),
                java.time.ZoneId.systemDefault()).toString();
    }

    /**
     * 发送一个 SSE 事件（data 为 JSON 字符串）；写失败即客户端已断开，此时只把这条连接标记作废并返回
     * false，不再抛错。
     *
     * <p>断开不再中断生成：回答照常产出并落库，在途状态留在在途生成仓里，用户刷新回来
     * 还能续看（断点续传）；要真正打断由「停止」按钮走 {@code /api/chat/stop}。
     */
    private boolean sendQuiet(SseEmitter emitter, AtomicBoolean alive, String name, Object payload) {
        if (!alive.get()) {
            return false;
        }
        try {
            emitter.send(SseEmitter.event().name(name).data(om.writeValueAsString(payload)));
            return true;
        } catch (Exception e) {
            alive.set(false);
            return false;
        }
    }

    private static String codingOwner(jakarta.servlet.http.HttpServletRequest request) {
        String actor = actorId(request);
        return cc.ginpika.rukksh.coding.CodingService.allowsActorAt(actor, request.getRemoteAddr()) ? actor : null;
    }

    private static String actorId(jakarta.servlet.http.HttpServletRequest request) {
        return request.getAttribute(SsoInterceptor.ATTR) instanceof SsoUser user ? user.getId() : null;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
