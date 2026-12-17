package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.ai.core.*;
import cc.ginpika.rukksh.ai.memory.MemoryEditService;
import cc.ginpika.rukksh.ai.memory.MemoryPolicy;
import cc.ginpika.rukksh.ai.memory.MemoryLiveContext;
import cc.ginpika.rukksh.ai.memory.WorkingSetService;
import cc.ginpika.rukksh.ai.memory.dto.MemoryViews;
import cc.ginpika.rukksh.ai.memory.store.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

/** 用户管理面的只读观察；Agent 视角使用实际 SQL 权限，不构建快照、不调用模型。 */
@RestController
@RequestMapping("/api/memory/observation")
public class MemoryObservationController {
    private final MemoryItemStore items;
    private final MemoryShareStore shares;
    private final MemorySnapshotStore snapshots;
    private final MemoryWorkStore works;
    private final TurnStore turns;
    private final ObjectMapper json;
    private final WorkingSetService workingSet;
    public MemoryObservationController(MemoryItemStore items, MemoryShareStore shares,
            MemorySnapshotStore snapshots, MemoryWorkStore works, TurnStore turns, ObjectMapper json, WorkingSetService workingSet) {
        this.items=items; this.shares=shares; this.snapshots=snapshots; this.works=works; this.turns=turns; this.json=json;
        this.workingSet=workingSet;
    }
    public record Access(long itemId, List<String> reasons, boolean editableByAgent) { }
    public record Visibility(MemoryExec context, long checkedAt, List<Access> entries, List<MemoryViews.WorkingView> work) { }

    @GetMapping("/visibility")
    public Visibility visibility(@RequestParam String agentId, @RequestParam(required=false) String projectId,
            @RequestParam(required=false) String sessionId, @RequestParam(required=false) Long taskId) {
        if (agentId.isBlank()) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择 Agent"); }
        MemoryExec exec = new MemoryExec(null,agentId,blank(projectId),blank(sessionId),taskId,
                MemorySurface.SYSTEM,false,null,MemoryIdentity.INFERRED);
        Map<Long,List<MemoryShareStore.ShareRow>> grants = new HashMap<>();
        for (var share : shares.listPublished()) { grants.computeIfAbsent(share.itemId(),id->new ArrayList<>()).add(share); }
        List<Access> access = new ArrayList<>();
        for (var it : items.visible(exec,null,Integer.MAX_VALUE)) {
            List<String> reasons = new ArrayList<>();
            if (MemoryPolicy.canRead(exec,it.owner(),it.domain(),it.projectId(),it.agentId(),it.sessionId(),it.taskId(),it.layer())) {
                if ("USER".equals(it.owner())) { reasons.add("正式用户画像或规则，所有 Agent 可读"); }
                else if ("L1".equals(it.layer())) { reasons.add("当前项目的已确认共享记忆"); }
                else if ("L2".equals(it.layer()) && it.sessionId()!=null) { reasons.add("归属当前 Agent 且来源会话一致"); }
                else if ("L2".equals(it.layer())) { reasons.add(it.projectId()==null ? "归属当前 Agent 的私有记忆" : "当前项目内归属该 Agent 的私有记忆"); }
                else { reasons.add("命中当前会话或任务绑定" + ("AGENT".equals(it.owner()) ? "，且归属当前 Agent" : "")); }
            }
            for (var s : grants.getOrDefault(it.id(),List.of())) {
                boolean matches = switch(s.toKind()) {
                    case "user" -> true;
                    case "agent" -> agentId.equals(s.toRef());
                    case "project" -> exec.projectId()!=null && exec.projectId().equals(s.toRef());
                    case "session" -> exec.sessionId()!=null && exec.sessionId().equals(s.toRef());
                    default -> false;
                };
                if (matches) { reasons.add("显式发布授权：" + s.toKind() + (s.toRef()==null ? "" : ":" + s.toRef())); }
            }
            access.add(new Access(it.id(),List.copyOf(reasons),MemoryEditService.canEdit(exec,it)));
        }
        return new Visibility(exec,System.currentTimeMillis(),access,workingSet.open(exec,200).stream().map(MemoryViews.WorkingView::of).toList());
    }

    public record SnapshotSummary(String turnId, String sessionId, String agentId, String projectId,
            long watermark, int itemCount, List<Long> itemIds, Integer workCount, int budgetTokens, long builtAt, boolean complete) { }
    @GetMapping("/snapshots")
    public List<SnapshotSummary> recent(@RequestParam(required=false) String agentId,
            @RequestParam(required=false) String projectId, @RequestParam(required=false) String sessionId,
            @RequestParam(defaultValue="100") int limit) {
        return snapshots.recent(agentId,projectId,sessionId,limit).stream().map(row -> {
            JsonNode content = parse(row.contentJson());
            boolean complete = complete(content);
            return new SnapshotSummary(row.turnId(),row.sessionId(),row.agentId(),row.projectId(),row.watermark(),
                    row.itemIds().size(), row.itemIds(), complete ? content.path("work").size() : null,row.tokens(),row.builtAt(),complete);
        }).toList();
    }
    public record RequestMemory(int round, boolean requestRecorded, boolean memorySectionPresent,
            String memoryText, boolean responseRecorded) { }
    public record SnapshotDetail(SnapshotSummary summary, JsonNode content, List<Long> itemIds,
            List<RequestMemory> requests, String requestNote) { }
    @GetMapping("/snapshots/{turnId}")
    public SnapshotDetail detail(@PathVariable String turnId) {
        var row = snapshots.find(turnId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"快照不存在"));
        JsonNode content = parse(row.contentJson());
        boolean complete = complete(content);
        var summary = new SnapshotSummary(row.turnId(),row.sessionId(),row.agentId(),row.projectId(),row.watermark(),
                row.itemIds().size(),row.itemIds(),complete ? content.path("work").size() : null,row.tokens(),row.builtAt(),complete);
        List<RequestMemory> requests = new ArrayList<>();
        String note = "该执行没有可关联的逐次模型请求留痕；启动快照不能证明最终发送内容。";
        if (turnId.matches("[0-9]+") && row.sessionId()!=null && !row.sessionId().isBlank()) {
            List<String> records = turns.replyContexts(turnId, row.sessionId());
            JsonNode calls = records.isEmpty() ? null : parse(records.get(0));
            if (calls!=null && calls.isArray()) {
                for (JsonNode call : calls) {
                    JsonNode request = parse(call.path("request").asText(null));
                    if (request!=null && (!request.isObject() || !request.path("messages").isArray())) { request=null; }
                    String memory = memorySection(request);
                    requests.add(new RequestMemory(call.path("round").asInt(),request!=null,
                            memory!=null,memory,call.hasNonNull("response")));
                }
                if (!requests.isEmpty()) { note="以下来自已保存的实际请求。响应是否留存不等于回答正确使用了记忆。"; }
            }
        }
        return new SnapshotDetail(summary,complete ? content : null,row.itemIds(),requests,note);
    }
    @GetMapping("/answers/{sessionId}/{replyId}")
    public List<String> answer(@PathVariable String sessionId, @PathVariable long replyId) {
        var turn = turns.turns(sessionId).stream()
                .filter(t -> Objects.equals(t.replyMessageId(),replyId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"找不到此轮请求"));
        Set<String> sent = new LinkedHashSet<>(turns.deliveredLessons(turn.id(),sessionId));
        for (var record : turns.replyContexts(Long.toString(turn.id()), sessionId)) {
            var calls = parse(record);
            if (calls == null) continue;
            for (JsonNode call : calls) {
                var body = parse(call.path("request").asText(null));
                if (body == null) continue;
                String memory = memorySection(body);
                if (memory != null) sent.add(memory);
                for (var message : body.path("messages")) {
                    String text = message.path("content").asText("");
                    if (text.startsWith("<context-reminder source=\"cognitive_evolution\"")
                            || text.startsWith("<context-reminder source=\"" + MemoryLiveContext.DIRECTIVES + "\"")) {
                        sent.add(text.substring(text.indexOf('>')+1).replace("</context-reminder>","").strip());
                    }
                }
            }
        }
        return List.copyOf(sent);
    }

    @GetMapping("/working")
    public List<MemoryViews.WorkingView> observedWork(@RequestParam(defaultValue="200") int limit) {
        return works.recentObserved(limit).stream().map(MemoryViews.WorkingView::of).toList();
    }
    @GetMapping(value="/working", params="beforeId")
    public List<MemoryViews.WorkingView> workPage(@RequestParam long beforeId, @RequestParam(defaultValue="200") int limit) {
        return works.observedBefore(beforeId, limit).stream().map(MemoryViews.WorkingView::of).toList();
    }
    private String memorySection(JsonNode request) {
        if (request==null) { return null; }
        List<String> sections=new ArrayList<>();
        for (JsonNode message : request.path("messages")) {
            // 兼容新 Prefix-Stable 布局（非 system 动态提醒块）与旧历史留痕（system 块）
            String role = message.path("role").asText("");
            if (!"system".equals(role) && !"user".equals(role)) { continue; }
            String text=message.path("content").asText("");
            String start = MemoryLiveContext.START;
            String end = MemoryLiveContext.END;
            int from = text.indexOf(start);
            if (from < 0) {
                start = "<minis-memory>";
                end = "</minis-memory>";
                from = text.indexOf(start);
            }
            if (from >= 0) {
                int contentStart = from + start.length();
                int to = text.indexOf(end, contentStart);
                if (to >= 0) sections.add(text.substring(contentStart, to).trim());
            }
        }
        return sections.isEmpty() ? null : String.join("\n\n",sections);
    }
    private JsonNode parse(String value) {
        if (value==null || value.isBlank()) { return null; }
        try { return json.readTree(value); } catch(Exception ignored) { return null; }
    }
    private static boolean complete(JsonNode content) {
        return content!=null && content.path("items").isArray() && content.path("work").isArray();
    }
    private static String blank(String value) { return value==null || value.isBlank() ? null : value; }
}
