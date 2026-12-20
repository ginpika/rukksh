package cc.ginpika.rukksh.ai.core.tool;

import cc.ginpika.rukksh.ai.core.tool.chat.ExpressTool;
import cc.ginpika.rukksh.ai.core.tool.chat.SpeakTool;
import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;
import cc.ginpika.rukksh.ai.core.tool.plan.WriteTodosTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * 工具管理器：把散落在各工具类里的工具定义汇总成一次 LLM 调用所需的 tools 数组。
 *
 * <p>支持核心常驻工具 + 按需延迟加载（Deferred Tools）：单聊默认只展开核心工具，其余专用工具通过
 * 静态目录提示与 {@link LoadToolsTool} 按需加载，大幅降低每轮输入 token 税并保持前缀缓存稳定。
 */
@Component
public class ToolRegistry {
    private cc.ginpika.rukksh.ai.core.util.SemanticRanker ranker =
            cc.ginpika.rukksh.ai.core.util.SemanticRanker.DISABLED;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRanker(cc.ginpika.rukksh.ai.core.util.SemanticRanker ranker) {
        this.ranker = ranker;
    }


    /** 单聊默认常驻展开的高频核心工具集（稳定集合，其余走按需加载） */
    public static final Set<String> CORE_CHAT_TOOLS = Set.of(
            LoadToolsTool.NAME,
            SpeakTool.NAME,
            ExpressTool.NAME,
            ClientEnvironmentTool.NAME,
            "read_context_source",
            ConversationTools.SEARCH, ConversationTools.READ, ConversationTools.REFERENCE,
            "recall_memory",
            "update_memory",
            "forget_memory",
            "search_vector_chunks",
            "read_document",
            "search_web",
            "fetch_web",
            WriteTodosTool.NAME,
            "request_user_input",
            "manage_scene",
            "delegate_subagent",
            "read_subagent_run",
            "run_command",
            "coding_task",
            "now"
    );

    private static final int MAX_QUERY_LOAD = 6;
    private static final int CATALOG_DESC_CHARS = 56;

    private final List<AiTool> tools;
    private final ObjectMapper om;

    public ToolRegistry(List<AiTool> tools, ObjectMapper om) {
        /* 按名字排序：Spring 注入的 List 顺序不保证稳定，固定顺序让请求体可复现、便于比对 */
        this.tools = tools.stream().sorted(Comparator.comparing(AiTool::name)).toList();
        this.om = om;
    }

    /** Only tools exposed in this run may be dispatched. A directory entry is not a grant. */
    public static boolean exposed(JsonNode body, String name) {
        if (name == null || name.isBlank()) return false;
        for (var schema : body.path("tools")) {
            if (name.equals(schema.path("function").path("name").asText())) return true;
        }
        return false;
    }

    /** 全部已登记的工具（构造时已按名字排序）：工具清单页只读展示 */
    public List<AiTool> allTools() {
        return tools;
    }

    /** 当前已启用且属于指定运行场景的工具；主 Agent 与能力页共用此清单。 */
    public List<AiTool> availableTools(ToolSurface surface) {
        return tools.stream().filter(t -> t.available() && t.surfaces().contains(surface)).toList();
    }

    /** 某工具面的全部工具定义（无则返回空数组） */
    public ArrayNode toolsOf(ToolSurface surface) {
        ArrayNode out = om.createArrayNode();
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface)) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /**
     * 某工具面上、落在给定能力域集合内的工具定义（分层路由的落点：先选域，再注入该域）。
     *
     * <p>与 {@link #toolsOf(ToolSurface)} 一样无视 {@link AiTool#agentsMayCall()}——那是「谁能自动拿到」
     * 的关卡，由调用方另行把关，这里只负责「域选中了就取定义」。空集返回空数组。
     */
    public ArrayNode toolsOfDomains(Set<ToolDomain> domains, ToolSurface surface) {
        ArrayNode out = om.createArrayNode();
        if (domains == null || domains.isEmpty()) {
            return out;
        }
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface) && domains.contains(tool.domain())) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /** 按名字查找工具定义。 */
    public Optional<AiTool> find(String name) {
        String canonical = WriteTodosTool.LEGACY_NAME.equals(name) ? WriteTodosTool.NAME : name;
        return tools.stream().filter(t -> t.name().equals(canonical)).findFirst();
    }

    /**
     * 按名字挑出某个工具面上的工具定义（任务计划与子代理按自己声明的名字取工具用）。
     *
     * <p>只认「worker 能调的」（{@link AiTool#agentsMayCall()}）且落在给定工具面上的：
     * 声明里就算写了 create_heartbeat 这类「管编制 / 翻别人过程」的工具也拿不到，
     * 写了会话工具（open_thread / send_message，属 THREAD 面）也拿不到——会话渠道由
     * {@code channels} 单独授权，不由工具名声明。
     */
    public ArrayNode toolsOf(List<String> names, ToolSurface surface) {
        ArrayNode out = om.createArrayNode();
        if (names == null || names.isEmpty()) {
            return out;
        }
        for (AiTool tool : tools) {
            if (tool.available() && tool.agentsMayCall() && tool.surfaces().contains(surface)
                    && names.contains(tool.name())) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /**
     * 按名字挑出某个工具面上的工具定义，<b>但不过 {@link AiTool#agentsMayCall()} 这一关</b>。
     *
     * <p>给「人显式授权」的场景用：{@link #toolsOf(List, ToolSurface)} 会挡掉
     * {@code run_command} / {@code list_terminals} 这类「不给子代理自动拿」的工具，
     * 而成员页上由人亲手勾选、或绑定了工作空间才授予的终端工具，正该走得通。
     *
     * <p>授权面由调用方把关（谁能拿到哪些名字），这里只负责取定义。
     */
    public ArrayNode grantedToolsOf(List<String> names, ToolSurface surface) {
        ArrayNode out = om.createArrayNode();
        if (names == null || names.isEmpty()) {
            return out;
        }
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface) && names.contains(tool.name())) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /**
     * 某个工具面上全部可由 agent 调用的工具定义：多智能体成员统一拿到这一份。
     *
     * <p>工具不再逐成员授权；{@link AiTool#agentsMayCall()} 只用于挡掉「不该自动交给 agent」的
     * 管理类工具，其余全部开放。终端工具仍由工作空间绑定单独授予，不在本清单里。
     */
    public ArrayNode agentToolsOf(ToolSurface surface) {
        ArrayNode out = om.createArrayNode();
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface) && tool.agentsMayCall()) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /** 是否属于会写知识库（文档 / 图谱）的工具：调用后应记入写库清单 */
    public boolean isWriteTool(String name) {
        return tools.stream().anyMatch(t -> t.writes() && t.name().equals(name));
    }

    /** 纯只读、无副作用、彼此独立的查询类工具：多路调用时可安全并行提速 */
    private static final Set<String> PARALLEL_READ_TOOLS = Set.of(
            "search_vector_chunks",
            "read_document",
            "list_documents",
            "search_documents_by_title",
            "search_web",
            "fetch_web",
            "read_web_snapshot",
            "recall_memory",
            "search_graph_entities",
            "query_entity_relations",
            "query_entity_path",
            "explore_subgraph",
            "read_my_anchor",
            "read_subagent_run",
            "read_context_source",
            "read_project_knowledge",
            "read_personal_todos",
            "list_agents",
            "read_agent_message",
            "list_terminals",
            "now"
    );

    /** 该工具是否可并行执行：显式声明 parallelizable 或属于无副作用只读检索工具均可并行 */
    public boolean isParallelizable(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        if (PARALLEL_READ_TOOLS.contains(name)) {
            return true;
        }
        return tools.stream().anyMatch(t -> t.parallelizable() && t.name().equals(name));
    }

    /** Default read-only capability: task/command side effects are excluded even when they do not write knowledge. */
    public ArrayNode readOnlyToolsOf(ToolSurface surface) {
        ArrayNode out = om.createArrayNode();
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface) && tool.risk() == ToolRisk.READ && tool.agentsMayCall()) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /** 仅返回核心常驻工具定义（保持名称排序，最大化前缀缓存稳定性） */
    public ArrayNode coreToolsOf(ToolSurface surface, Predicate<AiTool> allow) {
        ArrayNode out = om.createArrayNode();
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface)
                    && (allow == null || allow.test(tool))
                    && CORE_CHAT_TOOLS.contains(tool.name())) {
                out.add(tool.schema(om));
            }
        }
        return out;
    }

    /** 返回被延迟展开的工具清单（已按名称稳定排序） */
    public List<AiTool> deferredToolsOf(ToolSurface surface, Predicate<AiTool> allow) {
        List<AiTool> out = new ArrayList<>();
        for (AiTool tool : tools) {
            if (tool.available() && tool.surfaces().contains(surface)
                    && (allow == null || allow.test(tool))
                    && !CORE_CHAT_TOOLS.contains(tool.name())) {
                out.add(tool);
            }
        }
        return out;
    }

    /** 生成可放入静态 system 前缀的极简延迟工具目录（确定性排序，不影响前缀缓存） */
    public String deferredCatalog(ToolSurface surface, Predicate<AiTool> allow) {
        List<AiTool> deferred = deferredToolsOf(surface, allow);
        if (deferred.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(
                "【按需扩展工具目录】以下专用工具未默认展开参数定义；需要时先调用 " + LoadToolsTool.NAME
                        + "(names=[...]) 或 " + LoadToolsTool.NAME + "(query=\"...\") 加载后再调用：\n");
        for (AiTool tool : deferred) {
            sb.append("- ").append(tool.name())
                    .append(" [").append(tool.domain().name()).append("]: ")
                    .append(shortDesc(tool.description())).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /**
     * 按名称或关键词将延迟工具的完整 schema 追加到当前请求体的 {@code tools} 末尾（不打乱已有工具前缀顺序）。
     */
    public String loadTools(ArrayNode activeSchemas, ToolSurface surface, Predicate<AiTool> allow,
                            Collection<String> requestedNames, String query) {
        Set<String> already = new LinkedHashSet<>();
        if (activeSchemas != null) {
            for (JsonNode node : activeSchemas) {
                String n = node.path("function").path("name").asText("");
                if (!n.isEmpty()) {
                    already.add(n);
                }
            }
        }
        List<AiTool> pool = tools.stream()
                .filter(t -> t.available() && t.surfaces().contains(surface) && (allow == null || allow.test(t)))
                .toList();
        List<String> loaded = new ArrayList<>();
        List<String> alreadyLoaded = new ArrayList<>();
        List<String> notFound = new ArrayList<>();

        if (requestedNames != null) {
            for (String raw : requestedNames) {
                String name = raw == null ? "" : raw.strip();
                if (name.isEmpty()) continue;
                Optional<AiTool> found = pool.stream().filter(t -> t.name().equals(name)).findFirst();
                if (found.isEmpty()) {
                    notFound.add(name);
                    continue;
                }
                if (already.contains(name)) {
                    alreadyLoaded.add(name);
                    continue;
                }
                if (activeSchemas != null) {
                    activeSchemas.add(found.get().schema(om));
                }
                already.add(name);
                loaded.add(name);
            }
        }

        if (query != null && !query.isBlank()) {
            String q = query.strip().toLowerCase(Locale.ROOT);
            String[] parts = q.split("[\\s,，、/|]+");
            var candidates = pool.stream().filter(t -> !already.contains(t.name())).toList();
            var descriptions = candidates.stream().map(t -> t.name() + " " + t.domain().name()
                    + " " + java.util.Objects.toString(t.description(), "")).toList();
            var similarity = ranker.scores(q, descriptions);
            record Match(AiTool tool, double score) {}
            List<Match> matches = new ArrayList<>();
            for (int i=0; i<candidates.size(); i++) {
                var tool = candidates.get(i);
                String hay = descriptions.get(i).toLowerCase(Locale.ROOT);
                double lexical = tool.name().equalsIgnoreCase(q) ? 3 : hay.contains(q) ? 1 : 0;
                if (lexical == 0) {
                    long hits = java.util.Arrays.stream(parts).filter(part -> part.length() >= 2 && hay.contains(part)).count();
                    lexical = 0.6 * hits / Math.max(1, parts.length);
                }
                double score = lexical + similarity.getOrDefault(i, 0d);
                if (score > 0) matches.add(new Match(tool, score));
            }
            matches.sort(Comparator.comparingDouble(Match::score).reversed().thenComparing(m -> m.tool().name()));
            for (var match : matches.stream().limit(MAX_QUERY_LOAD).toList()) {
                if (activeSchemas != null) activeSchemas.add(match.tool().schema(om));
                loaded.add(match.tool().name());
            }
        }

        ObjectNode result = om.createObjectNode();
        result.put("status", loaded.isEmpty() && alreadyLoaded.isEmpty() ? "no_match" : "ok");
        ArrayNode loadedArr = result.putArray("loaded");
        loaded.forEach(loadedArr::add);
        if (!alreadyLoaded.isEmpty()) {
            ArrayNode arr = result.putArray("already_loaded");
            alreadyLoaded.forEach(arr::add);
        }
        if (!notFound.isEmpty()) {
            ArrayNode arr = result.putArray("not_found");
            notFound.forEach(arr::add);
        }
        result.put("hint", loaded.isEmpty()
                ? "未加载新工具；请核对「按需扩展工具目录」中的工具名或描述要完成的任务。"
                : "以上工具定义已加载至本轮工具列表，下一轮可直接调用。");
        return result.toString();
    }

    private static String shortDesc(String desc) {
        if (desc == null || desc.isBlank()) return "";
        String clean = desc.replace('\n', ' ').replace('\r', ' ').strip();
        int cut = clean.indexOf('。');
        if (cut > 0 && cut <= CATALOG_DESC_CHARS) {
            return clean.substring(0, cut);
        }
        return clean.length() <= CATALOG_DESC_CHARS ? clean : clean.substring(0, CATALOG_DESC_CHARS) + "…";
    }
}
