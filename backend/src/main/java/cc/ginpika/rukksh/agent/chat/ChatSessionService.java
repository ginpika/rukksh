package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.agent.chat.dto.ChatDtos;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore;
import cc.ginpika.rukksh.agent.chat.store.ChatMessageStore.MessageRow;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore;
import cc.ginpika.rukksh.agent.chat.store.HubSessionStore.HubRow;
import cc.ginpika.rukksh.agent.context.ChatProtocol;
import cc.ginpika.rukksh.agent.member.AgentDirectory;
import cc.ginpika.rukksh.agent.chat.turn.TurnStore;
import cc.ginpika.rukksh.agent.runtime.TaskCheckpointService;
import cc.ginpika.rukksh.agent.runtime.TaskStore;
import cc.ginpika.rukksh.ai.memory.MemoryIngest;
import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 会话域：会话的增删改查、转录读取、回退，以及围绕它们的那几条规则。
 *
 * <p>会话管理与执行编排分开：
 * 这里不调模型、不跑工具、不参与循环；回退时同步撤回依赖被丢弃消息的记忆与工作状态。
 *
 * <p>规则集中在这里，不再散落于循环的各个调用点：
 * <ul>
 *   <li>配置的部分更新（仅更新请求里非 null 的项）；</li>
 *   <li>回退只认「本会话的一条 user 提问」，回答或别的会话的 id 一律拒；</li>
 *   <li>打开会话即清未读。</li>
 * </ul>
 *
 * <p><b>刻意不含</b>：运行时状态（在途生成 / 停止标志，见 {@link ChatLiveStore}）与对话循环
 * （见 {@link ChatTurnRunner}）。会话在这里是「事实」，不是「流程」。
 */
@Service
public class ChatSessionService {

    private final HubSessionStore sessions;
    private final ChatMessageStore messages;
    /** 列表要带上「该会话此刻是否在生成」，供前端在答完时弹通知 */
    private final ChatLiveStore live;
    /** 删除会话时一并清掉它的待办清单（plan-of-record），免得留下孤儿行 */
    private final SessionTodoService todo;
    private final ObjectMapper om;
    private final TurnStore turns;
    private final MemoryIngest memoryIngest;
    private final MemoryRetractionStore memoryRetractions;
    private final TaskCheckpointService checkpoints;
    private final TaskStore tasks;
    private ProjectWorkflowService projectWorkflows;
    private cc.ginpika.rukksh.project.ProjectProgressStore projectProgress;
    private SubagentToolPort subagents;
    @org.springframework.beans.factory.annotation.Autowired
    public void setProjectProgress(cc.ginpika.rukksh.project.ProjectProgressStore progress) { projectProgress=progress; }
    @org.springframework.beans.factory.annotation.Autowired
    public void setProjectWorkflows(ProjectWorkflowService workflows) { this.projectWorkflows=workflows; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSubagents(SubagentToolPort subagents) { this.subagents = subagents; }



    public ChatSessionService(HubSessionStore sessions, ChatMessageStore messages,
                              ChatLiveStore live, SessionTodoService todo, ObjectMapper om,
                              TurnStore turns, MemoryIngest memoryIngest,
                              MemoryRetractionStore memoryRetractions, TaskCheckpointService checkpoints,
                              TaskStore tasks) {
        this.sessions = sessions;
        this.messages = messages;
        this.live = live;
        this.todo = todo;
        this.om = om;
        this.turns = turns;
        this.memoryIngest = memoryIngest;
        this.memoryRetractions = memoryRetractions;
        this.checkpoints = checkpoints;
        this.tasks = tasks;
    }

    /** 会话列表（最近在前）：带「此刻是否在生成」标记；默认不包含已归档会话 */
    public List<ChatDtos.SessionItem> list() {
        return list(false);
    }

    public List<ChatDtos.SessionItem> list(boolean includeArchived) {
        return sessions.listWithActivity(includeArchived).stream()
                .map(item -> toItem(item.session(), live.isRunning(item.session().id()), item.lastInteractionAt()))
                .toList();
    }

    /** 侧栏的最近消息摘要；可见范围与会话列表相同，读取不会清除未读标记。 */
    public Map<String, String> previews() {
        return messages.latestPreviews();
    }

    /** 新建一个空会话（无项目：记忆归属退化为 Agent 私有） */
    public ChatDtos.NewSession create() {
        return create(null);
    }

    /**
     * 新建会话并绑定项目（memory-v6 §7.1 / D1 修复）：项目是记忆归属与跨项目隔离的依据——
     * 项目中的自动提炼仍按来源会话隔离，绑定不授予会话续接权限。
     */
    public ChatDtos.NewSession create(String projectId) {
        return create(projectId, false);
    }

    @Transactional
    public ChatDtos.NewSession create(String projectId, boolean memoryOff) {
        if (blankToNull(projectId)!=null) { projectWorkflows.validateProject(projectId); }
        String hubId = UUID.randomUUID().toString();
        sessions.insert(hubId, null, blankToNull(projectId));
        if (memoryOff) sessions.setMemoryOff(hubId, true);
        return new ChatDtos.NewSession(hubId, blankToNull(projectId));
    }

    /** 绑定 / 解绑会话所属项目（切换后记忆读侧立即按新作用域生效；旧项目条目不删除、只是不可见） */
    public ChatDtos.NewSession setProject(String hubId, String projectId) {
        sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        String pid = blankToNull(projectId);
        projectWorkflows.bind(hubId, pid);
        return new ChatDtos.NewSession(hubId, pid);
    }

    /** 手动重命名单聊会话（自动命名不会覆盖非空标题） */
    @Transactional
    public ChatDtos.SessionItem rename(String hubId, String title) {
        HubRow row = requireSingleChatSession(hubId, "请使用群聊专用的编辑入口");
        String clean = blankToNull(title);
        if (clean == null) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "会话名称不能为空");
        }
        if (clean.length() > 120) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "会话名称最多 120 字");
        }
        sessions.rename(row.id(), clean);
        return loadSessionItem(row.id());
    }

    /** 置顶 / 取消置顶单聊会话 */
    @Transactional
    public ChatDtos.SessionItem setPinned(String hubId, boolean pinned) {
        HubRow row = requireSingleChatSession(hubId, "群聊暂不支持置顶操作");
        if (pinned && row.archived()) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "已归档会话无法置顶，请先取消归档");
        }
        sessions.setPinned(row.id(), pinned);
        return loadSessionItem(row.id());
    }

    /** 归档 / 取消归档单聊会话（归档时拒绝正在生成中的会话并自动取消置顶） */
    @Transactional
    public ChatDtos.SessionItem setArchived(String hubId, boolean archived) {
        HubRow row = requireSingleChatSession(hubId, "群聊暂不支持归档操作");
        if (archived && live.isRunning(row.id())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "请先停止当前回复再归档会话");
        }
        sessions.setArchived(row.id(), archived);
        return loadSessionItem(row.id());
    }

    private HubRow requireSingleChatSession(String hubId, String groupMessage) {
        HubRow row = sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        if ("group".equals(row.mode()) || "multi-agent".equals(row.mode())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, groupMessage);
        }
        return row;
    }

    private ChatDtos.SessionItem loadSessionItem(String hubId) {
        var activity = sessions.findActivityById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        return toItem(activity.session(), live.isRunning(hubId), activity.lastInteractionAt());
    }

    /**
     * 会话对话归属 Agent：{@code agent_id} 为空 = 内置 Agent。
     *
     * <p>这是<b>「按会话归属」数据的唯一口径</b>：待办清单的写入侧（{@code ChatTurnRunner#agentOf}）
     * 与读取侧（{@code SessionTasks#steps}）都委托本方法，两处不再各写一份 fallback——
     * 否则会话一旦在「…」菜单绑了某位成员，写进去的清单会读不回来。
     */
    public static String ownerOf(String agentId) {
        return (agentId == null || agentId.isBlank()) ? AgentDirectory.BUILTIN_ID : agentId;
    }

    /** 某会话的对话归属 Agent（读取该会话清单等按它定位）；会话不存在时回退内置 Agent */
    public String owner(String hubId) {
        return sessions.findById(hubId).map(r -> ownerOf(r.agentId()))
                .orElse(AgentDirectory.BUILTIN_ID);
    }

    /** 更新会话配置（「…」菜单在该会话的选择）：仅更新请求中非 null 的项，返回更新后的完整配置 */
    public ChatDtos.SessionConfig updateConfig(String hubId, ChatDtos.ConfigRequest req) {
        HubRow row = sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        String modelId = req == null ? null : req.modelId();
        String promptId = req == null ? null : req.promptId();
        String agentId = req == null ? null : req.agentId();
        if (agentId != null && !ownerOf(agentId).equals(ownerOf(row.agentId())) && live.isRunning(hubId)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "请先停止当前回复再切换成员");
        }
        Boolean showCot = req == null ? null : req.showCot();
        Boolean autoCompact = req == null ? null : req.autoCompact();
        Boolean contextTrace = req == null ? null : req.contextTrace();
        Integer maxRounds = 0; // Ignore historical client limits; keep the wire/storage shape compatible.
        Boolean showRounds = req == null ? null : req.showRounds();
        sessions.updateConfig(row.id(), modelId, promptId, agentId, showCot, contextTrace, maxRounds,
                showRounds, autoCompact);
        return new ChatDtos.SessionConfig(row.id(),
                modelId != null ? modelId : row.modelId(),
                promptId != null ? promptId : row.promptId(),
                agentId != null ? (agentId.isBlank() ? null : agentId) : row.agentId(),
                showCot != null ? showCot : row.showCot(),
                contextTrace != null ? contextTrace : row.contextTrace(),
                0,
                showRounds != null ? showRounds : row.showRounds(),
                autoCompact != null ? autoCompact : row.autoCompact());
    }

    /** 删除会话：连同其消息正本与待办清单一并清除（不存在的会话返回 404） */
    @Transactional
    public ChatDtos.SessionDeleted delete(String hubId) {
        var session = sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        if ("group".equals(session.mode()) || "multi-agent".equals(session.mode())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "请使用群聊专用的删除入口");
        }
        if (live.isRunning(hubId)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "请先停止当前回复再删除会话");
        }
        return new ChatDtos.SessionDeleted(hubId, deleteSessionContents(hubId));
    }

    /**
     * 清空指定 Agent（null / 空白 / builtin 均指向主 Agent）的全部单聊历史会话。
     * 正在生成回复的会话不会被强删，而是跳过并在返回中记录 {@code skippedRunning}。
     */
    @Transactional
    public ChatDtos.SessionsCleared clearByAgent(String agentId) {
        String targetOwner = ownerOf(agentId);
        List<HubRow> candidates = sessions.listAll().stream()
                .filter(row -> !row.archived() && targetOwner.equals(ownerOf(row.agentId())))
                .toList();
        List<String> deletedIds = new ArrayList<>();
        List<String> reserved = new ArrayList<>();
        int removedMessages = 0;
        int skippedRunning = 0;
        boolean deferredRelease = false;
        try {
            for (HubRow row : candidates) {
                String hubId = row.id();
                if (live.isRunning(hubId) || !live.reserve(hubId)) {
                    skippedRunning++;
                    continue;
                }
                reserved.add(hubId);
                if (live.snapshot(hubId).running()) {
                    skippedRunning++;
                    continue;
                }
                removedMessages += deleteSessionContents(hubId);
                deletedIds.add(hubId);
            }
            if (!reserved.isEmpty() && TransactionSynchronizationManager.isSynchronizationActive()) {
                List<String> toRelease = List.copyOf(reserved);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        toRelease.forEach(live::release);
                    }
                });
                deferredRelease = true;
            }
        } finally {
            if (!deferredRelease) {
                reserved.forEach(live::release);
            }
        }
        return new ChatDtos.SessionsCleared(deletedIds.size(), removedMessages, skippedRunning, deletedIds);
    }

    private int deleteSessionContents(String hubId) {
        if (subagents != null) subagents.cancelSession(hubId);
        turns.deleteBySession(hubId);
        int removed = messages.deleteBySession(hubId);
        todo.clear(hubId);
        if (projectProgress != null) projectProgress.clear(hubId);
        if (projectWorkflows != null) projectWorkflows.clearProposal(hubId);
        sessions.delete(hubId);
        return removed;
    }

    /** 历史：user/assistant 行与 Agent 消息发送标签；assistant 带思维链与分段供回放；
     *  子代理结论气泡带 kind 与元信息（标题/摘要/状态/执行 id），content 仍是完整结论（点开看全文）。
     *  打开会话即清未读。 */
    public List<ChatDtos.MessageRow> messages(String hubId) {
        sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        sessions.clearUnread(hubId);
        var executions = turns.messageExecutions(hubId);
        var unknown = new TurnStore.MessageExecution(null, false);
        return messages.listBySession(hubId).stream()
                .filter(m -> "user".equals(m.role()) || "assistant".equals(m.role())
                        || ChatMessageStore.KIND_AGENT_MESSAGE_SENT.equals(m.kind()))
                .map(m -> {
                    var execution = executions.getOrDefault(m.id(), unknown);
                    return new ChatDtos.MessageRow(m.id(), m.role(), m.content(), m.reasoning(),
                            ChatTraceCodec.readTrace(om, m.trace()), m.kind(),
                            ChatProtocol.readSubagentBrief(om, m.kind(), m.meta()),
                            iso(m.createdAt()), ChatAttachments.info(ChatAttachments.read(om, m.attachments())),
                            execution.stopped(), execution.agentId());
                })
                .toList();
    }

    public String toolResult(String hubId, long messageId, int index) {
        return ChatTraceCodec.readToolResult(om, messages.assistantToolRounds(hubId, messageId), index);
    }

    public ChatAttachments.Content attachment(String hubId, long messageId, int index) {
        var attachments = ChatAttachments.read(om, messages.userAttachments(hubId, messageId));
        if (index < 0 || index >= attachments.size()) {
            throw new DomainException(DomainException.ErrorKind.NOT_FOUND, "附件不存在");
        }
        return attachments.get(index);
    }

    /**
     * 回退到某条提问之前：删除该条（含）及其后的全部消息，正本与上下文一并回到提问前，
     * 该条提问由前端放回输入框的未发送状态。
     *
     * <p>定位：messageId 优先；缺省时用 keep=保留的消息条数（发送失败时前端尚无落库 id）。
     */
    @Transactional
    public ChatDtos.Rewind rewind(String hubId, Long messageId, Integer keep) {
        return rewind(hubId, messageId, keep, null);
    }

    @Transactional
    public ChatDtos.Rewind rewind(String hubId, Long messageId, Integer keep, Long expectedLast) {
        var session = sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        if ("multi-agent".equals(session.mode()) || "group".equals(session.mode())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,
                    "多 Agent 群聊会话请使用群聊专用的回退入口");
        }
        if (live.isRunning(hubId)) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT, "请先停止当前回复再回退");
        }
        List<MessageRow> rows = messages.listBySession(hubId);
        if (expectedLast != null && !expectedLast.equals(rows.stream()
                .filter(m -> "user".equals(m.role()) || "assistant".equals(m.role()))
                .map(MessageRow::id).max(Long::compare).orElse(null))) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,"消息已变化，请刷新会话后再回退");
        }
        MessageRow target;
        if (messageId != null) {
            target = rows.stream().filter(m -> messageId.equals(m.id())).findFirst().orElse(null);
        } else if (keep != null && keep >= 0 && keep < rows.size()) {
            target = rows.get(keep);
        } else {
            target = null;
        }
        /* 只认本会话（rows 即本会话）的一条提问：拿回答或别的会话的 id 一律拒绝，避免误删整段历史 */
        if (target == null || !"user".equals(target.role())) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST,
                    "回退位置无效（需为本会话的一条提问）: messageId=" + messageId + ", keep=" + keep);
        }
        List<Long> discarded = rows.stream().filter(m -> m.id() >= target.id()).map(MessageRow::id).toList();
        Set<Long> discardedIds = new HashSet<>(discarded);
        List<TurnStore.TurnRow> discardedTurns = turns.turns(hubId).stream()
                .filter(t -> discardedIds.contains(t.triggerMessageId()) || discardedIds.contains(t.replyMessageId()))
                .toList();
        List<Long> turnTasks = discardedTurns.stream()
                .map(TurnStore.TurnRow::taskId)
                .filter(Objects::nonNull).distinct().toList();
        List<String> sourceTurns = discardedTurns.stream().map(t -> Long.toString(t.id())).toList();
        List<Long> taskIds = tasks.idsWithDelegates(hubId, turnTasks, sourceTurns);
        Set<Long> directTaskIds = new HashSet<>(turnTasks);
        List<String> turnIds = Stream.concat(
                sourceTurns.stream(),
                taskIds.stream().filter(id -> !directTaskIds.contains(id)).map(id -> "task:" + id)).toList();
        memoryRetractions.retractChat(hubId, discarded, taskIds, turnIds,
                target.createdAt() == null ? 0 : target.createdAt());
        taskIds.forEach(id -> checkpoints.save(id, null));
        int removed = messages.deleteFrom(hubId, target.id());
        sessions.invalidateContextStage(hubId);
        if (subagents != null) subagents.cancelSession(hubId);
        // 数据库回退成功后再裁剪内存；写入前的来源校验同时挡住已经在提炼中的旧批次。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override public void afterCommit() { memoryIngest.rewind(hubId, discardedIds); }
                    });
        } else {
            memoryIngest.rewind(hubId, discardedIds);
        }
        return new ChatDtos.Rewind(hubId, removed);
    }

    /**
     * 分支：以某条消息为界，创建一个副本会话——把源会话到这条消息（含）为止的转录整段复制进新会话，
     * 并继承源会话的「…」菜单配置（模型 / 提示词 / Agent / CoT / 轮数等），此后两边的走向各自独立。
     *
     * <p>分支点只认本会话的一条消息（user 或 assistant）；拿别的会话或系统行的 id 一律拒。
     * 源会话本身不动（与回退相反：回退是删，分支是复制）。
     */
    @Transactional
    public ChatDtos.NewSession branch(String hubId, Long messageId) {
        HubRow src = sessions.findById(hubId)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "会话不存在: " + hubId));
        if ("multi-agent".equals(src.mode()) || "group".equals(src.mode())) {
            throw new DomainException(DomainException.ErrorKind.CONFLICT,"群聊不支持复制为个人分支");
        }
        if (messageId == null) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "缺少分支位置 messageId");
        }
        boolean found = messages.listBySession(hubId).stream().anyMatch(m -> messageId.equals(m.id())
                && ("user".equals(m.role()) || "assistant".equals(m.role())));
        if (!found) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST,
                    "分支位置无效（需为本会话的一条消息）: " + messageId);
        }
        String newId = UUID.randomUUID().toString();
        String base = (src.title() == null || src.title().isBlank()) ? "未命名会话" : src.title();
        /* 分支继承项目绑定：同一工作域内的分叉不该掉出项目（记忆归属随之一致） */
        sessions.insert(newId, base + " · 分支", src.projectId());
        sessions.setMemoryOff(newId, sessions.memoryOff(hubId));
        messages.copyUpTo(hubId, newId, messageId);
        /* 继承会话级配置：模型 / 提示词 / Agent / CoT / 上下文留痕 / 轮次计数 */
        sessions.updateConfig(newId, src.modelId(), src.promptId(), src.agentId(), src.showCot(),
                src.contextTrace(), 0, src.showRounds(), src.autoCompact());
        return new ChatDtos.NewSession(newId, src.projectId());
    }

    private static ChatDtos.SessionItem toItem(HubRow row, boolean generating, long lastInteractionAt) {
        return new ChatDtos.SessionItem(row.id(), row.title(), row.modelId(), row.promptId(), row.agentId(),
                row.projectId(), row.showCot(), row.contextTrace(), 0, row.showRounds(),
                row.unread(), generating, iso(row.updatedAt() != null ? row.updatedAt() : row.createdAt()), row.memoryOff(),
                lastInteractionAt, row.autoCompact(), row.pinned(), row.pinnedAt(), row.archived(), row.archivedAt());
    }

    /** 空串 / 空白 → null（项目绑定：空 = 无项目） */
    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String iso(Long ms) {
        return ms == null ? null
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).toString();
    }
}
