package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.agent.member.AgentAnchorService;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.heartbeat.HeartbeatDashboardService;
import cc.ginpika.rukksh.agent.heartbeat.HeartbeatService;
import cc.ginpika.rukksh.agent.heartbeat.dto.HeartbeatDtos;
import cc.ginpika.rukksh.agent.heartbeat.store.PlanStore;
import cc.ginpika.rukksh.agent.runtime.ExecStore;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.agent.subagent.SubagentService;
import cc.ginpika.rukksh.ai.knowledge.recall.RagRecallStore;
import cc.ginpika.rukksh.ai.runtime.AgentActivitySource;
import cc.ginpika.rukksh.agent.member.AgentDtos;
import cc.ginpika.rukksh.agent.member.AgentStore.AgentRow;
import cc.ginpika.rukksh.ai.core.prompt.dto.PromptDtos;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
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
 * 智能体名册与单 Agent 后台接口：名册配置、提示词、图谱人格锚点、心跳与职责、子代理、RAG 召回观测台。
 * 多智能体群聊接口由统一的 {@link GroupChatController}（{@code /api/groups/**}）提供。
 */
@RestController
@RequestMapping("/api/agents")
public class AgentController {

    /** SSE 流最长保持：与 nginx 的 proxy_read_timeout（300s）对齐 */
    private static final long STREAM_TIMEOUT_MS = 300_000L;

    /** 后台观测台快照间隔 / 保活间隔 */
    private static final long PULSE_MS = 2_000L;
    private static final long PING_MS = 15_000L;

    /** 资源视图窗口上限（一年） */
    private static final int RESOURCE_HOURS_MAX = 24 * 365;

    /** 字符量 → 估算 token 的除数：CJK 约 1 字 1 token、其余约 4 字符 1 token，取中间值作量级参考 */
    private static final int CHARS_PER_TOKEN = 3;

    private final AgentDirectory peers;
    private final AgentPromptService peerPrompts;
    private final AgentAnchorService peerAnchors;
    private final ObjectMapper om;
    /** 逐 Agent 后台：心跳调度（开关 / 节拍 / 手动敲 / 单跑职责）与逐 Agent 观测台 */
    private final HeartbeatService heartbeat;
    private final HeartbeatDashboardService dashboard;
    private final PlanStore plans;
    private final ExecStore execs;
    /** 任务：子代理列表据此把「重跑」接到任务上 */
    private final TaskStore tasks;
    private final List<AgentActivitySource> activitySources;
    /** 子代理模块：重跑一条被中断的子代理任务由它重新派活 */
    private final SubagentService subagent;
    /** RAG 召回留痕：各 Agent 的「RAG 召回」子页（只读 + 清空） */
    private final RagRecallStore ragRecalls;
    /** 后台观测台 SSE 流式推送线程 */
    private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private cc.ginpika.rukksh.coding.CodingService coding;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCoding(@org.springframework.context.annotation.Lazy cc.ginpika.rukksh.coding.CodingService coding) {
        this.coding = coding;
    }

    public AgentController(AgentDirectory peers,
                           AgentPromptService peerPrompts, AgentAnchorService peerAnchors,
                           ObjectMapper om,
                           HeartbeatService heartbeat, HeartbeatDashboardService dashboard,
                           PlanStore plans, ExecStore execs,
                           TaskStore tasks, SubagentService subagent, RagRecallStore ragRecalls,
                           List<AgentActivitySource> activitySources) {
        this.activitySources = activitySources;
        this.peers = peers;
        this.peerPrompts = peerPrompts;
        this.peerAnchors = peerAnchors;
        this.om = om;
        this.heartbeat = heartbeat;
        this.dashboard = dashboard;
        this.plans = plans;
        this.execs = execs;
        this.tasks = tasks;
        this.subagent = subagent;
        this.ragRecalls = ragRecalls;
    }

    // ---------- 名册（配置面） ----------

    /** 只返回忙碌成员的 ID，避免轮询名册头像、任务明细和历史记录。 */
    @GetMapping("/working")
    public Set<String> working(HttpServletRequest request) {
        Set<String> ids = new LinkedHashSet<>(tasks.workingAgentIds());
        String owner = codingOwner(request);
        for (AgentActivitySource source : activitySources) {
            for (var activity : source.activities(owner, null)) {
                if (activity.working() && activity.agentId() != null) ids.add(activity.agentId());
            }
        }
        return ids;
    }

    @GetMapping("/peers")
    public List<AgentDtos.AgentView> peers() {
        return peers.peers().stream().map(this::toPeer).toList();
    }

    @PostMapping("/peers")
    public AgentDtos.AgentView createPeer(@RequestBody AgentDtos.AgentRequest req) {
        if (req == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写智能体名称");
        try {
            return toPeer(peers.create(req.name(), req.terminals(), req.modelId(), req.note(),
                    req.avatar(), req.role(), req.roleColor()));
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
        }
    }

    @PutMapping("/peers/{id}")
    public AgentDtos.AgentView updatePeer(@PathVariable String id,
                                              @RequestBody AgentDtos.AgentRequest req) {
        AgentRow row = peers.update(id, req == null ? null : req.name(),
                req == null ? null : req.terminals(), req == null ? null : req.modelId(),
                req == null ? null : req.sort(), req == null ? null : req.note(),
                req == null ? null : req.avatar(),
                req == null ? null : req.role(), req == null ? null : req.roleColor());
        return toPeer(row);
    }

    @DeleteMapping("/peers/{id}")
    public AgentDtos.AgentDeleted deletePeer(@PathVariable String id) {
        peers.delete(id);
        return new AgentDtos.AgentDeleted(id);
    }

    // ---------- 成员提示词（每个智能体独立一套「对话」提示词） ----------

    /**
     * 这位成员自己那套「对话」提示词的全量视图：结构与提示词页一致（大类 → 上下文 → 提示词位），
     * 只是大类只有「对话」，且版本 / 生效项 / 顺序都是这位成员自己的。
     */
    @GetMapping("/peers/{id}/prompts")
    public PromptDtos.PromptsView peerPrompts(@PathVariable String id) {
        return peerPrompts.view(id);
    }

    /** 为这位成员的某提示词位新增一份版本 */
    @PostMapping("/peers/{id}/prompts/slots/{slot}/versions")
    public PromptDtos.PromptsView createPeerPromptVersion(@PathVariable String id,
                                                          @PathVariable String slot,
                                                          @RequestBody PromptDtos.VersionRequest req) {
        peerPrompts.createVersion(id, slot, req);
        return peerPrompts.view(id);
    }

    /** 改这位成员某份版本的正文 / 名字 */
    @PutMapping("/peers/{id}/prompts/versions/{vid}")
    public PromptDtos.PromptsView updatePeerPromptVersion(@PathVariable String id,
                                                          @PathVariable String vid,
                                                          @RequestBody PromptDtos.VersionRequest req) {
        peerPrompts.updateVersion(id, vid, req);
        return peerPrompts.view(id);
    }

    @DeleteMapping("/peers/{id}/prompts/versions/{vid}")
    public PromptDtos.PromptsView deletePeerPromptVersion(@PathVariable String id,
                                                          @PathVariable String vid) {
        peerPrompts.deleteVersion(id, vid);
        return peerPrompts.view(id);
    }

    /** 选定这位成员某提示词位生效的版本；versionId 为空或 builtin = 回退全局 */
    @PutMapping("/peers/{id}/prompts/slots/{slot}/binding")
    public PromptDtos.PromptsView bindPeerPromptSlot(@PathVariable String id,
                                                     @PathVariable String slot,
                                                     @RequestBody PromptDtos.BindRequest req) {
        peerPrompts.bind(id, slot, req);
        return peerPrompts.view(id);
    }

    /** 保存这位成员某提示词位当前生效的正文：已绑定版本则改它，否则自动分叉一份专属版本 */
    @PutMapping("/peers/{id}/prompts/slots/{slot}/content")
    public PromptDtos.PromptsView savePeerPromptSlotContent(@PathVariable String id,
                                                            @PathVariable String slot,
                                                            @RequestBody PromptDtos.ContentRequest req) {
        peerPrompts.saveContent(id, slot, req);
        return peerPrompts.view(id);
    }

    /** 覆盖这位成员某上下文内提示词位的拼装顺序（拖拽调整位置） */
    @PutMapping("/peers/{id}/prompts/contexts/{context}/order")
    public PromptDtos.PromptsView savePeerPromptContextOrder(@PathVariable String id,
                                                             @PathVariable String context,
                                                             @RequestBody PromptDtos.OrderRequest req) {
        peerPrompts.saveOrder(id, context, req);
        return peerPrompts.view(id);
    }

    // ---------- 图谱人格锚点（成员与知识图谱锚点实体的绑定） ----------

    /** 这位成员的图谱人格锚点视图：锚点实体 + 它的一跳子图；未绑定时 anchor=null */
    @GetMapping("/peers/{id}/anchor")
    public AgentDtos.AnchorView peerAnchor(@PathVariable String id) {
        return peerAnchors.view(id);
    }

    /** 新建并绑定：以成员名落一个锚点实体（types 含 ANCHOR）；已绑定时幂等 */
    @PostMapping("/peers/{id}/anchor")
    public AgentDtos.AnchorView createPeerAnchor(@PathVariable String id) {
        return peerAnchors.create(id);
    }

    /** 解除绑定：只断开成员与锚点的关联，锚点实体与其关系保留在图中 */
    @DeleteMapping("/peers/{id}/anchor")
    public AgentDtos.AnchorView deletePeerAnchor(@PathVariable String id) {
        return peerAnchors.unbind(id);
    }

    // ---------- 逐 Agent 的后台（心跳 / 职责 / 执行留痕 / 子代理 / RAG 召回 / 资源） ----------
    //
    // 「后台」已逐 Agent 化：每个 Agent 各有一套心跳与职责名册，本组接口全部以 /{agentId} 定位。
    // 全局的东西（工具词典、全局观测台）在 SystemController 的 /api/system 下。

    /** 某 Agent 的心跳：库里没落过时给出内置正文与默认节拍 */
    @GetMapping("/{agentId}/heartbeat")
    public HeartbeatDtos.HeartbeatView heartbeat(@PathVariable String agentId) {
        requirePeer(agentId);
        return toHeartbeat(heartbeat.heartbeat(agentId));
    }

    /** 保存某 Agent 的心跳（正文 / 模型 / 开关 / 节拍，各字段给 null 表示不改） */
    @PutMapping("/{agentId}/heartbeat")
    public HeartbeatDtos.HeartbeatView saveHeartbeat(@PathVariable String agentId,
                                                     @RequestBody HeartbeatDtos.HeartbeatRequest req) {
        requirePeer(agentId);
        heartbeat.saveHeartbeat(agentId, req == null ? null : req.content(),
                req == null ? null : req.modelId(),
                req == null ? null : req.enabled(), req == null ? null : req.tickMs());
        return toHeartbeat(heartbeat.heartbeat(agentId));
    }

    /** 手动敲一次：让该 Agent 的心跳主会话立刻出场，由它决定这一拍派谁 */
    @PostMapping("/{agentId}/heartbeat/beat")
    public HeartbeatDtos.BeatView beat(@PathVariable String agentId) {
        requirePeer(agentId);
        return toBeat(heartbeat.beat(agentId, "manual"));
    }

    /** 名册：该 Agent 全部职责的完整定义（页面只读；立改撤都在大模型的工具里） */
    @GetMapping("/{agentId}/plans")
    public List<HeartbeatDtos.PlanView> plans(@PathVariable String agentId) {
        requirePeer(agentId);
        return plans.plans(agentId).stream().map(this::toPlan).toList();
    }

    /** 启用 / 停用一份职责——本页唯一的写入口（停用只挡自动派出，不删定义） */
    @PutMapping("/{agentId}/plans/{id}/enabled")
    public HeartbeatDtos.PlanView setPlanEnabled(@PathVariable String agentId,
                                                 @PathVariable String id,
                                                 @RequestBody HeartbeatDtos.PlanEnabledRequest req) {
        requirePeer(agentId);
        if (req == null || req.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled 不能为空");
        }
        PlanStore.PlanRow plan = requirePlan(agentId, id);
        plans.setPlanEnabled(plan.id(), req.enabled());
        return toPlan(plans.planById(id).orElse(plan));
    }

    /** 人工把某份职责单跑一次（页面上的「立即执行」）：绕过主会话，独占一批 */
    @PostMapping("/{agentId}/plans/{id}/run")
    public HeartbeatDtos.BeatView runPlan(@PathVariable String agentId, @PathVariable String id) {
        requirePeer(agentId);
        requirePlan(agentId, id);
        return toBeat(heartbeat.runPlan(agentId, id));
    }

    /** 某份职责最近若干次被派出的记录 */
    @GetMapping("/{agentId}/plans/{id}/execs")
    public List<HeartbeatDtos.ExecView> planExecs(@PathVariable String agentId,
                                                  @PathVariable String id,
                                                  @RequestParam(defaultValue = "20") int limit) {
        requirePeer(agentId);
        requirePlan(agentId, id);
        return execs.execsByPlan(id, clampLimit(limit)).stream()
                .map(r -> dashboard.toExec(r, false, null))
                .toList();
    }

    /** 该 Agent 的最近几批（观测台按批分组） */
    @GetMapping("/{agentId}/runs")
    public List<HeartbeatDtos.RunView> runs(@PathVariable String agentId,
                                            @RequestParam(defaultValue = "30") int limit) {
        requirePeer(agentId);
        return execs.runs(agentId, clampLimit(limit)).stream().map(HeartbeatDashboardService::toRun).toList();
    }

    /** 某批里的各次执行 */
    @GetMapping("/{agentId}/runs/{id}/execs")
    public List<HeartbeatDtos.ExecView> runExecs(@PathVariable String agentId,
                                                 @PathVariable String id) {
        requirePeer(agentId);
        return execs.execsByRun(id).stream().filter(r -> subagent.auditVisibleTo(agentId, r.id()))
                .map(r -> dashboard.toExec(r, false, null)).toList();
    }

    /** 某一次执行的完整过程：组装出的上下文、思维链、过程分段、写库清单 */
    @GetMapping("/{agentId}/execs/{id}")
    public HeartbeatDtos.ExecView exec(@PathVariable String agentId, @PathVariable long id) {
        requirePeer(agentId);
        ExecStore.ExecRow row = execs.exec(id)
                .filter(r -> subagent.auditVisibleTo(agentId, r.id()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "执行记录不存在: " + id));
        return dashboard.toExecWithEdits(row);
    }

    /** 该 Agent 的最近若干条任务（倒序）；kind 缺省看全部 */
    @GetMapping("/{agentId}/tasks")
    public List<HeartbeatDtos.TaskView> tasks(@PathVariable String agentId,
                                              @RequestParam(defaultValue = "100") int limit,
                                              @RequestParam(required = false) String kind,
                                              jakarta.servlet.http.HttpServletRequest request) {
        requirePeer(agentId);
        String owner=codingOwner(request);
        return tasks.recent(agentId, blank(kind) ? null : kind.trim(), clampLimit(limit)).stream()
                .filter(row -> !"coding".equals(row.origin()) || (coding!=null && coding.ownsTask(owner,row.id())))
                .map(AgentController::toTask)
                .toList();
    }

    /** 重跑一条子代理任务（按它留下的 payload 重新派一次），新任务挂为原任务的子任务 */
    @PostMapping("/{agentId}/tasks/{id}/run")
    public HeartbeatDtos.TaskRunView rerunTask(@PathVariable String agentId,
                                               @PathVariable long id, HttpServletRequest request) {
        requirePeer(agentId);
        String actorId = request.getAttribute(SsoInterceptor.ATTR) instanceof SsoUser user ? user.getId() : null;
        long execId = subagent.rerunTask(agentId, id, actorId);
        if (execId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该任务不可重跑: id=" + id);
        }
        return new HeartbeatDtos.TaskRunView(id, execId);
    }

    /** 该 Agent 最近若干次子代理调用（它们不建档案，只有「跑过的记录」） */
    @GetMapping("/{agentId}/subagents")
    public List<HeartbeatDtos.ExecView> subagents(@PathVariable String agentId,
                                                  @RequestParam(defaultValue = "30") int limit) {
        requirePeer(agentId);
        return execs.latestExecs(ExecStore.KIND_AGENT, clampLimit(limit), agentId).stream()
                .map(r -> dashboard.toExec(r, false, r.id()))
                .toList();
    }

    /** 该 Agent 最近若干条三路召回留痕（倒序）；channel 缺省看全部 */
    @GetMapping("/{agentId}/rag-recalls")
    public List<HeartbeatDtos.RagRecallView> ragRecalls(
            @PathVariable String agentId,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(required = false) String channel) {
        requirePeer(agentId);
        return ragRecalls.recent(clampLimit(limit), blank(channel) ? null : channel.trim(), agentId)
                .stream().map(AgentController::toRagRecall).toList();
    }

    /** 清空该 Agent 的召回留痕 */
    @DeleteMapping("/{agentId}/rag-recalls")
    public HeartbeatDtos.RagRecallCleared clearRagRecalls(@PathVariable String agentId) {
        requirePeer(agentId);
        return new HeartbeatDtos.RagRecallCleared(ragRecalls.clear(agentId));
    }

    /** 该 Agent 后台的资源使用快照（窗口内执行量 / 耗时 / 工具往返 / token 估算） */
    @GetMapping("/{agentId}/resources")
    public HeartbeatDtos.ResourceView resources(@PathVariable String agentId,
                                                @RequestParam(defaultValue = "24") int hours) {
        requirePeer(agentId);
        int h = Math.max(1, Math.min(hours, RESOURCE_HOURS_MAX));
        long since = System.currentTimeMillis() - h * 3_600_000L;
        List<PlanStore.PlanRow> roster = plans.plans(agentId);
        PlanStore.HeartbeatRow hb = heartbeat.heartbeat(agentId);
        return new HeartbeatDtos.ResourceView(hb.enabled(), hb.tickMs(),
                heartbeat.running(agentId), h, roster.size(),
                toTotals(execs.usage(since, null, agentId)),
                toTotals(execs.usage(since, ExecStore.KIND_AGENT, agentId)),
                toTotals(execs.usage(since, ExecStore.KIND_PLAN, agentId)),
                toTotals(execs.usage(since, ExecStore.KIND_HEARTBEAT, agentId)),
                planUsage(since, agentId, roster),
                heartbeat.idleSkips());
    }

    /** 该 Agent 后台的观测台快照（首屏拉取） */
    @GetMapping("/{agentId}/pulse")
    public HeartbeatDtos.PulseView pulse(@PathVariable String agentId) {
        requirePeer(agentId);
        return dashboard.agentPulse(agentId);
    }

    /** 该 Agent 后台的实时流：变化时推 pulse，无变化时发注释帧保活 */
    @GetMapping(value = "/{agentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String agentId) {
        requirePeer(agentId);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        AtomicBoolean alive = new AtomicBoolean(true);
        streamExecutor.execute(() -> {
            String last = null;
            long lastPing = System.currentTimeMillis();
            try {
                while (alive.get()) {
                    HeartbeatDtos.PulseView pulse = dashboard.agentPulse(agentId);
                    String key = HeartbeatDashboardService.pulseKey(pulse);
                    long now = System.currentTimeMillis();
                    if (!key.equals(last)) {
                        last = key;
                        lastPing = now;
                        sendQuiet(emitter, alive, "pulse", pulse);
                    } else if (now - lastPing >= PING_MS) {
                        lastPing = now;
                        emitter.send(SseEmitter.event().comment("ping"));
                    }
                    Thread.sleep(PULSE_MS);
                }
                emitter.complete();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                emitter.complete();
            } catch (Exception e) {
                emitter.complete();
            }
        });
        return emitter;
    }

    // ---------- 映射与流助手 ----------

    private AgentDtos.AgentView toPeer(AgentRow row) {
        return new AgentDtos.AgentView(row.id(), row.name(), row.builtin(),
                peers.declaredTerminals(row), row.modelId(), row.sort(),
                row.note(), row.avatar(), row.role(), row.roleColor(),
                "CHAT");
    }

    // ---------- 逐 Agent 后台的映射 ----------

    private HeartbeatDtos.HeartbeatView toHeartbeat(PlanStore.HeartbeatRow r) {
        return new HeartbeatDtos.HeartbeatView(r.agentId(), r.content(), r.modelId(), r.enabled(),
                r.tickMs(), r.lastBeatAt());
    }

    private HeartbeatDtos.PlanView toPlan(PlanStore.PlanRow r) {
        return new HeartbeatDtos.PlanView(r.id(), r.agentId(), r.name(), r.role(), r.content(),
                names(r.tools()), names(r.channels()), r.intervalMs(), r.input(), r.modelId(),
                r.sort(), r.lastBeatAt(), r.rationale(), r.enabled());
    }

    private static HeartbeatDtos.TaskView toTask(TaskStore.TaskRow r) {
        /* 只有真正的执行（origin 非空）才留下执行留痕、可点开看全过程；
           前台会话任务（origin 为空，正文在会话里）没有执行上下文，execId 留空 → 行不可点 */
        Long execId = r.origin() == null ? null : r.id();
        return new HeartbeatDtos.TaskView(r.id(), r.parentId(), r.kind(), r.status(), r.title(),
                r.sessionId(), r.agentId(), "coding".equals(r.origin())?null:execId, r.createdAt(), r.updatedAt(),
                "coding".equals(r.origin())?r.payload():null);
    }

    private static String codingOwner(jakarta.servlet.http.HttpServletRequest request){
        Object actor=request.getAttribute(cc.ginpika.rukksh.web.sso.SsoInterceptor.ATTR);
        return actor instanceof cc.ginpika.rukksh.web.sso.SsoUser user && cc.ginpika.rukksh.coding.CodingService.allowsActorAt(user.getId(),request.getRemoteAddr())?user.getId():null;
    }

    private static HeartbeatDtos.RagRecallView toRagRecall(RagRecallStore.RecallRow r) {
        return new HeartbeatDtos.RagRecallView(r.id(), r.channel(), r.tool(), r.source(),
                r.agentId(), r.query(), r.result(), r.resultChars(), r.createdAt());
    }

    /** 用量行 → 视图：字符量按 {@link #CHARS_PER_TOKEN} 折成 token 估算（只作量级参考） */
    private static HeartbeatDtos.UsageTotals toTotals(ExecStore.UsageRow r) {
        return new HeartbeatDtos.UsageTotals(r.runs(), r.done(), r.failed(), r.avgMs(),
                r.maxMs(), r.toolRounds(), r.chars() / CHARS_PER_TOKEN);
    }

    /** 逐份职责的用量：聚合结果按 planId 对上名册，名册里没跑过的补一条空用量 */
    private List<HeartbeatDtos.PlanUsage> planUsage(long since, String agentId,
                                                    List<PlanStore.PlanRow> roster) {
        List<HeartbeatDtos.PlanUsage> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (ExecStore.PlanUsageRow r : execs.planUsage(since, agentId)) {
            seen.add(r.planId());
            out.add(new HeartbeatDtos.PlanUsage(r.planId(), planName(roster, r.planId()),
                    r.runs(), r.done(), r.failed(), r.avgMs(), r.maxMs(), r.toolRounds(),
                    r.chars() / CHARS_PER_TOKEN, r.lastAt()));
        }
        for (PlanStore.PlanRow p : roster) {
            if (!seen.contains(p.id())) {
                out.add(new HeartbeatDtos.PlanUsage(p.id(), p.name(), 0, 0, 0, 0, 0, 0, 0, null));
            }
        }
        return out;
    }

    /** planId → 展示名；计划已被撤掉时留空（历史留痕仍在，不应凭空消失） */
    private static String planName(List<PlanStore.PlanRow> roster, String planId) {
        return roster.stream().filter(p -> p.id().equals(planId)).findFirst()
                .map(PlanStore.PlanRow::name).orElse(null);
    }

    private HeartbeatDtos.BeatView toBeat(HeartbeatService.BeatSummary summary) {
        if (summary == null) {
            return new HeartbeatDtos.BeatView(false, null, 0, null, 0);
        }
        return new HeartbeatDtos.BeatView(true, summary.runId(), summary.beat(), summary.trigger(),
                summary.agents());
    }

    private void requirePeer(String agentId) {
        if (peers.peer(agentId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "成员不存在: " + agentId);
        }
    }

    /** 取某 Agent 名下的一份职责；不属于该 Agent 时按不存在处理 */
    private PlanStore.PlanRow requirePlan(String agentId, String planId) {
        PlanStore.PlanRow plan = plans.planById(planId).orElse(null);
        if (plan == null || !agentId.equals(plan.agentId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "职责不存在: " + planId);
        }
        return plan;
    }

    /** JSON 字符串数组文本 → 清单；空/坏数据回退空列表 */
    private List<String> names(String json) {
        if (blank(json)) {
            return List.of();
        }
        try {
            return om.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private static int clampLimit(int limit) {
        return Math.max(1, Math.min(limit, 200));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 发一个 SSE 事件（data 为 JSON 字符串）；写失败即客户端已断开，标记连接作废并返回 false，
     * 不再抛错——断开不打断生成，本轮照常跑完落库。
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
}
