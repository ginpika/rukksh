package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.tool.ToolResult;
import cc.ginpika.rukksh.ai.core.tool.memory.BackfillMemoryVectorsTool;
import cc.ginpika.rukksh.ai.core.tool.memory.ForgetMemoryTool;
import cc.ginpika.rukksh.ai.core.tool.memory.NoteWorkingTool;
import cc.ginpika.rukksh.ai.core.tool.memory.PublishKnowledgeTool;
import cc.ginpika.rukksh.ai.core.tool.memory.RecallMemoryTool;
import cc.ginpika.rukksh.ai.core.tool.memory.ReflectLearnTool;
import cc.ginpika.rukksh.ai.core.tool.memory.UpdateMemoryTool;
import cc.ginpika.rukksh.ai.core.util.ToolTextPage;
import cc.ginpika.rukksh.ai.llm.EmbeddingClient;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.ai.memory.graph.MemoryGraphStore;
import cc.ginpika.rukksh.ai.memory.recall.MemoryItemRecall;
import cc.ginpika.rukksh.ai.memory.recall.MemoryRecall;
import cc.ginpika.rukksh.config.MemoryProps;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * 记忆域工具执行器：承载记忆召回、发布、交接、工作集记录、改写、遗忘与向量补齐，
 * 与知识库检索工具解耦以保持模块单向边界。
 */
@Component
public class MemoryToolExecutor {
    @org.springframework.beans.factory.annotation.Autowired
    private cc.ginpika.rukksh.ai.core.MemoryAccess access;

    private static final String MANAGE_HANDOFF_TOOL = "manage_handoff";

    private static final Set<String> HANDLED = Set.of(
            RecallMemoryTool.NAME,
            PublishKnowledgeTool.NAME,
            MANAGE_HANDOFF_TOOL,
            NoteWorkingTool.NAME,
            UpdateMemoryTool.NAME,
            ForgetMemoryTool.NAME,
            BackfillMemoryVectorsTool.NAME,
            ReflectLearnTool.NAME);

    private final MemoryRecall memoryRecall;
    private final MemoryItemRecall memoryItems;
    private final MemoryEmbeddingWriter memoryVectors;
    private final MemoryItemEmbeddingWriter memoryItemVectors;
    private final MemoryPublisher memoryPublisher;
    private final WorkingSetService workingSet;
    private final MemoryEditService memoryEdit;
    private final EmbeddingClient embedding;
    private final MemoryProps memoryProps;
    private final ObjectMapper om;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CognitiveEvolutionStore evolution;

    public void setEvolution(CognitiveEvolutionStore evolution) {
        this.evolution = evolution;
    }

    public MemoryToolExecutor(MemoryRecall memoryRecall,
                              MemoryItemRecall memoryItems,
                              MemoryEmbeddingWriter memoryVectors,
                              MemoryItemEmbeddingWriter memoryItemVectors,
                              MemoryPublisher memoryPublisher,
                              WorkingSetService workingSet,
                              MemoryEditService memoryEdit,
                              EmbeddingClient embedding,
                              MemoryProps memoryProps,
                              ObjectMapper om) {
        this.memoryRecall = memoryRecall;
        this.memoryItems = memoryItems;
        this.memoryVectors = memoryVectors;
        this.memoryItemVectors = memoryItemVectors;
        this.memoryPublisher = memoryPublisher;
        this.workingSet = workingSet;
        this.memoryEdit = memoryEdit;
        this.embedding = embedding;
        this.memoryProps = memoryProps;
        this.om = om;
    }

    public static boolean handles(String name) {
        return HANDLED.contains(name);
    }

    public String run(String name, JsonNode args) {
        if ((memoryProps != null && !memoryProps.isEnabled())
                || (access != null && !access.allowed(ScopeGuard.resolve(null)))) {
            return ToolResult.denied("当前会话未启用记忆，已拒绝本次操作。");
        }
        return switch (name) {
            case RecallMemoryTool.NAME -> recallMemoryTool(args);
            case PublishKnowledgeTool.NAME -> publishKnowledgeTool(args);
            case MANAGE_HANDOFF_TOOL -> manageHandoff(args);
            case NoteWorkingTool.NAME -> noteWorkingTool(args);
            case UpdateMemoryTool.NAME -> updateMemoryTool(args);
            case ForgetMemoryTool.NAME -> forgetMemoryTool(args);
            case BackfillMemoryVectorsTool.NAME -> backfillMemoryVectorsTool(args);
            case ReflectLearnTool.NAME -> reflectLearnTool(args);
            default -> ToolResult.denied("未知记忆工具: " + name);
        };
    }

    private String recallMemoryTool(JsonNode args) {
        if ("evidence".equals(args.path("mode").asText())) {
            if (!args.path("id").canConvertToLong()) {
                return ToolResult.denied("mode=evidence 需要事实 id");
            }
            String evidence = MemoryGraphStore.encode(memoryItems.evidence(
                    ScopeGuard.resolveRead(null),
                    args.path("id").asLong(),
                    args.path("offset").asInt(),
                    args.path("limit").asInt(8)));
            return ToolTextPage.slice(om, evidence,
                    args.path("text_offset").asInt(),
                    args.path("max_chars").asInt(6000)).toString();
        }
        String query = args.path("query").asText("").trim();
        boolean timed = args.hasNonNull("occurred_from")
                || args.hasNonNull("occurred_to")
                || args.hasNonNull("temporal_kind");
        if (query.isEmpty() && !timed) {
            return ToolResult.denied("参数缺少 query");
        }
        if ("event".equalsIgnoreCase(args.path("mode").asText("").trim())) {
            return recallMemoryEvents(args, query);
        }
        String scope = blankToNull(args.path("scope").asText(null));
        int limit = clamp(args.path("limit").asInt(8), 1, 30);
        MemoryExec exec = ScopeGuard.resolveRead(null);
        ZoneId zone;
        Long from;
        Long to;
        String temporalKind = blankToNull(args.path("temporal_kind").asText(null));
        if (temporalKind != null && !List.of("event", "state", "timeless", "unknown").contains(temporalKind)) {
            return ToolResult.denied("temporal_kind 无效");
        }
        try {
            zone = ZoneId.of(args.path("time_zone").asText(memoryProps.getTimeZone()));
            from = MemoryTime.instant(args.path("occurred_from").asText(null), zone);
            to = MemoryTime.instant(args.path("occurred_to").asText(null), zone);
            if (from != null && to != null && from >= to) {
                return ToolResult.denied("时间区间必须满足 occurred_from < occurred_to");
            }
        } catch (DateTimeException e) {
            return ToolResult.denied("时间或时区格式无效，请使用 ISO 日期/时间和 IANA 时区");
        }
        String text = MemoryItemRecall.hitsText(memoryItems.recall(exec, query, scope, limit, from, to, temporalKind));
        return text.isEmpty() ? "（没有相关的记忆）" : text;
    }

    private String noteWorkingTool(JsonNode args) {
        String body = args.path("body").asText("").trim();
        if (body.isEmpty()) {
            return ToolResult.denied("参数缺少 body");
        }
        String kind = args.path("kind").asText("").trim();
        String title = args.path("title").asText("").trim();
        MemoryExec exec = ScopeGuard.resolve(null);
        if (exec == null) {
            return ToolResult.denied("当前执行没有记忆作用域，无法记录工作状态（memory-v6 I1）");
        }
        long id = workingSet.record(exec, kind, title, body, null, null);
        return id > 0
                ? "已记入本会话工作集（work=" + id + "）"
                : ToolResult.denied("未记录：当前执行没有会话 / 任务绑定（工作状态必须可归属）");
    }

    private String updateMemoryTool(JsonNode args) {
        String body = args.path("new_content").asText("").trim();
        Long itemId = args.path("item_id").isNumber() ? args.path("item_id").asLong() : null;
        String match = blankToNull(args.path("match").asText(null));
        String title = blankToNull(args.path("title").asText(null));
        MemoryExec exec = ScopeGuard.resolve(null);
        if (exec == null) {
            return ToolResult.denied("当前执行没有记忆作用域，无法改写（memory-v6 I1）");
        }
        var outcome = memoryEdit.update(exec, itemId, match, title, body);
        return outcome.ok() ? outcome.message() : ToolResult.denied(outcome.message());
    }

    private String forgetMemoryTool(JsonNode args) {
        Long itemId = args.path("item_id").isNumber() ? args.path("item_id").asLong() : null;
        String match = blankToNull(args.path("match").asText(null));
        String reason = blankToNull(args.path("reason").asText(null));
        MemoryExec exec = ScopeGuard.resolve(null);
        if (exec == null) {
            return ToolResult.denied("当前执行没有记忆作用域，无法遗忘（memory-v6 I1）");
        }
        var outcome = memoryEdit.forget(exec, itemId, match, reason);
        return outcome.ok() ? outcome.message() : ToolResult.denied(outcome.message());
    }

    private String publishKnowledgeTool(JsonNode args) {
        String content = args.path("content").asText("").trim();
        if (content.isEmpty()) {
            return ToolResult.denied("参数缺少 content");
        }
        String toKind = args.path("to_kind").asText("").trim().toLowerCase();
        switch (toKind) {
            case "agent", "project", "session", "user" -> {
            }
            default -> {
                return ToolResult.denied("参数 to_kind 非法（agent|project|session|user）：" + toKind);
            }
        }
        MemoryExec exec = ScopeGuard.resolve(null);
        if (exec == null) {
            return ToolResult.denied("当前执行没有记忆作用域，无法发布（memory-v6 I1）");
        }
        String toRef = publishTarget(toKind, args.path("to_ref").asText("").trim(), exec);
        if (toRef == null && !"user".equals(toKind)) {
            return ToolResult.denied("缺少接收方：" + toKind + "（当前执行也没有可用的默认目标）");
        }
        String title = args.path("title").asText("").trim();
        String note = args.path("note").asText("");
        boolean handoff = args.path("handoff").asBoolean(false);
        try {
            long[] ids = memoryPublisher.publishNew(exec, content, title, toKind, toRef, note, handoff);
            return "已发布到 " + toKind + ":" + (toRef == null ? "all" : toRef) + "（share=" + ids[0] + "）";
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ToolResult.denied("发布失败：" + e.getMessage());
        }
    }

    private static String publishTarget(String toKind, String toRef, MemoryExec exec) {
        if (toRef != null && !toRef.isBlank()) {
            return toRef;
        }
        return switch (toKind) {
            case "agent" -> exec.agentOrBuiltin();
            case "project" -> exec.projectId();
            case "session" -> exec.sessionId();
            default -> null;
        };
    }

    private String manageHandoff(JsonNode args) {
        MemoryExec exec = ScopeGuard.resolve(null);
        if (exec == null) {
            return ToolResult.denied("无记忆执行作用域");
        }
        String action = args.path("action").asText("list");
        if ("list".equals(action)) {
            return om.valueToTree(Stream.concat(memoryPublisher.inbox(exec, 50).stream(),
                    memoryPublisher.inbox(exec, 50, "accepted").stream()).toList()).toString();
        }
        memoryPublisher.move(exec, args.path("handoff_id").asLong(), action);
        return "交接状态已更新为 " + action;
    }

    private String recallMemoryEvents(JsonNode args, String query) {
        Long since = null;
        if (args.path("days").isNumber()) {
            since = System.currentTimeMillis()
                    - (long) (args.path("days").asDouble() * 86_400_000L);
        }
        List<MemoryRecall.Hit> hits = memoryRecall.recall(ScopeGuard.resolveRead(null), query, since, null,
                blankToNull(args.path("kind").asText(null)),
                blankToNull(args.path("actor").asText(null)),
                clamp(args.path("limit").asInt(8), 1, 30));
        String text = MemoryRecall.hitsText(hits);
        return text.isEmpty() ? "（记忆事件流中没有匹配的记录）" : text;
    }

    private String reflectLearnTool(JsonNode args) {
        if (memoryProps != null && !memoryProps.isEnabled()) {
            return ToolResult.denied("记忆与自我演化总开关已关闭，跳过反思操作。");
        }
        if (evolution == null) {
            return ToolResult.denied("自我演化存储未就绪。");
        }
        String action = args.path("action").asText("").trim().toLowerCase(java.util.Locale.ROOT);
        MemoryExec exec = "list_lessons".equals(action) || "list_signals".equals(action)
                ? ScopeGuard.resolveRead(null)
                : ScopeGuard.resolve(null);
        if (exec == null) {
            return ToolResult.denied("当前执行缺少有效记忆作用域，无法执行反思。");
        }
        if (!evolution.allowed(exec)) return ToolResult.denied("当前身份或自主策略不允许读取或修改经验。");
        String agentId = exec.agentOrBuiltin();
        int limit = clamp(args.path("limit").asInt(10), 1, 30);
        return switch (action) {
            case "record_lesson" -> {
                if (exec.narrative() || exec.identityOrInferred() == cc.ginpika.rukksh.ai.core.MemoryIdentity.FICTION) {
                    yield ToolResult.denied("创作/角色扮演上下文中禁止写入现实自我演化经验。");
                }
                String kind = args.path("kind").asText(CognitiveEvolutionStore.KIND_PLAYBOOK);
                String trigger = args.path("trigger_hint").asText("");
                String principle = args.path("principle").asText("");
                String verification = args.path("verification_hint").asText("");
                if (principle.isBlank()) {
                    yield ToolResult.denied("缺少 principle：请用一句可执行、可证伪的话总结经验。");
                }
                String refs = CognitiveEvolutionStore.evidence(evolution.source(exec));
                Long id = evolution.recordLesson(exec, kind, trigger, principle, verification, refs);
                yield id == null
                        ? ToolResult.denied("记录经验失败（可能处于虚构上下文或正文为空）。")
                        : "已沉淀自我演化经验 lesson=" + id + "（状态：hypothesis 待验证；须由用户确认后生效）。";
            }
            case "feedback" -> {
                if (!args.path("lesson_id").canConvertToLong()) {
                    yield ToolResult.denied("feedback 需要提供整数 lesson_id。");
                }
                long lessonId = args.path("lesson_id").asLong();
                String outcome = args.path("outcome").asText("").trim().toLowerCase(java.util.Locale.ROOT);
                if (!"helped".equals(outcome) && !"harmed".equals(outcome)) {
                    yield ToolResult.denied("outcome 必须为 helped 或 harmed。");
                }
                var updated = evolution.recordFeedback(exec, lessonId, "helped".equals(outcome));
                yield updated.map(row -> "已更新 lesson=" + row.id()
                                + "：status=" + row.status()
                                + " helped=" + row.helpedCount()
                                + " harmed=" + row.harmedCount())
                        .orElseGet(() -> ToolResult.denied("经验不可用或本次任务已反馈 lesson=" + lessonId));
            }
            case "list_lessons" -> {
                var list = evolution.approved(agentId, exec.projectId(), limit);
                if (list.isEmpty()) {
                    yield "（当前尚未沉淀自我演化经验）";
                }
                StringBuilder sb = new StringBuilder();
                for (var l : list) {
                    sb.append("- [lesson=").append(l.id())
                            .append(" · ").append(l.status())
                            .append(" · ").append(l.kind())
                            .append(" · +").append(l.helpedCount()).append("/-").append(l.harmedCount())
                            .append("] trigger=").append(l.triggerHint())
                            .append(" => ").append(l.principle()).append('\n');
                }
                yield sb.toString().stripTrailing();
            }
            case "list_signals" -> {
                var list = evolution.pending(agentId, exec.projectId(), 50).stream()
                        .filter(signal -> java.util.Objects.equals(exec.sessionId(),signal.sessionId())).limit(limit).toList();
                if (list.isEmpty()) {
                    yield "（近期没有未消化的认知摩擦信号）";
                }
                StringBuilder sb = new StringBuilder();
                for (var s : list) {
                    sb.append("- [signal=").append(s.id())
                            .append(" · ").append(s.signalType());
                    if (s.subject() != null && !s.subject().isBlank()) {
                        sb.append(" · ").append(s.subject());
                    }
                    sb.append("] ").append(s.detail()).append('\n');
                }
                yield sb.toString().stripTrailing();
            }
            default -> "action 必须为 record_lesson | feedback | list_lessons | list_signals";
        };
    }

    private String backfillMemoryVectorsTool(JsonNode args) {
        if (!embedding.configured()) {
            return ToolResult.denied("embedding 未配置，无法补齐记忆向量（请先在设置页配置 embedding 端点）");
        }
        int done = memoryVectors.backfill(clamp(args.path("limit").asInt(16), 1,
                MemoryEmbeddingWriter.BACKFILL_MAX));
        int itemDone = memoryItemVectors.backfill(clamp(args.path("limit").asInt(16), 1, 64));
        return "已补齐事件向量 " + done + " 条、记忆条目向量 " + itemDone + " 条";
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
