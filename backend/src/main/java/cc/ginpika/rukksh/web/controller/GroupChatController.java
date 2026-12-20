package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.web.support.ClientEnvironmentReader;
import cc.ginpika.rukksh.agent.group.GroupChatService;
import cc.ginpika.rukksh.agent.group.GroupDtos;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 统一多智能体群聊接口（{@code /api/groups/**}）：取代旧的 48 类圆桌与协作任务状态机，
 * 直接构建在统一 {@code AgentRuntime} + {@code GroupContextAssembler} + 共享项目 Graph Memory 之上。
 */
@RestController
@RequestMapping("/api/groups")
public class GroupChatController {

    private static final long STREAM_TIMEOUT_MS = 300_000L;

    private final ClientEnvironmentReader environments;
    private final GroupChatService groups;
    private final ObjectMapper om;
    private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public GroupChatController(GroupChatService groups, ObjectMapper om, ClientEnvironmentReader environments) {
        this.environments = environments;
        this.groups = groups;
        this.om = om;
    }

    @GetMapping
    public List<GroupDtos.GroupView> list() {
        return groups.listGroups();
    }

    @PostMapping
    public GroupDtos.GroupView create(@RequestBody(required = false) GroupDtos.CreateGroupRequest req) {
        return groups.createGroup(req);
    }

    @GetMapping("/{id}")
    public GroupDtos.GroupView get(@PathVariable String id) {
        return groups.getGroup(id);
    }

    @PutMapping("/{id}")
    public GroupDtos.GroupView update(@PathVariable String id,
                                      @RequestBody(required = false) GroupDtos.UpdateGroupRequest req) {
        return groups.updateGroup(id, req);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        groups.deleteGroup(id);
        return Map.of("deleted", true, "id", id);
    }

    @GetMapping("/{id}/messages")
    public List<GroupDtos.GroupMessageView> messages(@PathVariable String id,
            @RequestParam(required=false) Long before, @RequestParam(defaultValue="60") int limit) {
        return groups.page(id,before,limit);
    }

    @GetMapping("/{id}/messages/{messageId}/context")
    public GroupDtos.MessageContextView messageContext(@PathVariable String id,
                                                       @PathVariable long messageId) {
        return groups.messageContext(id, messageId);
    }

    @PostMapping("/{id}/rewind")
    public Map<String, Object> rewind(@PathVariable String id,
                                      @RequestBody GroupDtos.RewindRequest req) {
        if (req == null || req.messageId() == null || req.messageId() <= 0
                || req.lastMessageId() == null || req.lastMessageId() < req.messageId()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供有效的消息和末条消息编号");
        }
        int removed = groups.rewind(id, req.messageId(), req.lastMessageId());
        return Map.of("sessionId", id, "removed", removed);
    }

    @PostMapping("/{id}/compact")
    public GroupDtos.CompactResult compact(@PathVariable String id,
                                           @RequestParam(required = false) String modelId) {
        return groups.compact(id, modelId);
    }

    @PostMapping("/{id}/stop")
    public Map<String, Boolean> stop(@PathVariable String id) {
        return Map.of("stopped", groups.stop(id));
    }

    @PostMapping(value = "/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String id,
                             @RequestBody GroupDtos.SendRequest req,
                             HttpServletRequest http) {
        if (req == null || req.input() == null || req.input().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息内容不能为空");
        }
        String userId = userIdOf(http);
        var environment = environments.capture(http, req.clientContext());
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        AtomicBoolean alive = new AtomicBoolean(true);
        emitter.onCompletion(() -> alive.set(false));
        emitter.onTimeout(() -> {
            alive.set(false);
            emitter.complete();
        });
        emitter.onError(e -> alive.set(false));

        streamExecutor.submit(() -> {
            try (var ignored = userId == null ? null : UserScope.bind(userId)) {
                groups.sendMessage(id, req, new GroupChatService.StreamListener() {
                    @Override
                    public void onSession(String sessionId) {
                        send(emitter, alive, "session", Map.of("sessionId", sessionId));
                    }

                    @Override
                    public void onUserMessage(GroupDtos.GroupMessageView message) {
                        send(emitter, alive, "user_message", message);
                    }

                    @Override
                    public void onSpeakerStart(String peerId, String peerName, String avatar, String role) {
                        send(emitter, alive, "speaker_start", Map.of(
                                "peerId", peerId,
                                "peerName", peerName == null ? "" : peerName,
                                "avatar", avatar == null ? "" : avatar,
                                "role", role == null ? "" : role));
                    }

                    @Override
                    public void onReasoning(String peerId, String delta) {
                        send(emitter, alive, "reasoning", Map.of("peerId", peerId, "delta", delta));
                    }

                    @Override
                    public void onContent(String peerId, String delta) {
                        send(emitter, alive, "content", Map.of("peerId", peerId, "delta", delta));
                    }

                    @Override
                    public void onTool(String peerId, String name, String args) {
                        send(emitter, alive, "tool", Map.of(
                                "peerId", peerId,
                                "name", name == null ? "" : name,
                                "args", args == null ? "" : args));
                    }

                    @Override
                    public void onExpression(String peerId, String expression) {
                        send(emitter, alive, "expression", Map.of("peerId", peerId, "expression", expression));
                    }

                    @Override
                    public void onRound(String peerId) {
                        send(emitter, alive, "round", Map.of("peerId", peerId));
                    }

                    @Override
                    public void onProgress(GroupDtos.GroupMessageView message) {
                        send(emitter, alive, "progress", message);
                    }

                    @Override
                    public void onSpeakerEnd(GroupDtos.GroupMessageView message) {
                        send(emitter, alive, "speaker_end", message);
                    }

                    @Override
                    public void onPass(String peerId, String peerName) {
                        send(emitter, alive, "pass", Map.of(
                                "peerId", peerId,
                                "peerName", peerName == null ? "" : peerName));
                    }

                    @Override
                    public void onDone(GroupDtos.TurnResult result) {
                        send(emitter, alive, "done", result);
                    }

                    @Override
                    public void onError(String message) {
                        send(emitter, alive, "error", Map.of("message", message));
                    }
                }, environment);
            } catch (Exception e) {
                send(emitter, alive, "error", Map.of(
                        "message", e.getMessage() == null ? "群聊执行出错" : e.getMessage()));
            } finally {
                if (alive.compareAndSet(true, false)) {
                    try {
                        emitter.complete();
                    } catch (Exception ignored) {
                        // 客户端已断开
                    }
                }
            }
        });
        return emitter;
    }

    private void send(SseEmitter emitter, AtomicBoolean alive, String event, Object payload) {
        if (!alive.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(event).data(om.writeValueAsString(payload)));
        } catch (Exception e) {
            alive.set(false);
        }
    }

    private static String userIdOf(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object actor = request.getAttribute(SsoInterceptor.ATTR);
        if (actor instanceof SsoUser user && user.getId() != null && !user.getId().isBlank()) {
            return user.getId();
        }
        return null;
    }
}
