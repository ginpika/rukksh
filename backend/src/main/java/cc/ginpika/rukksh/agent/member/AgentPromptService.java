package cc.ginpika.rukksh.agent.member;

import cc.ginpika.rukksh.shared.error.DomainException;

import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.member.AgentPromptStore;
import cc.ginpika.rukksh.ai.core.prompt.PromptComposer;
import cc.ginpika.rukksh.ai.core.prompt.PromptLibrary;
import cc.ginpika.rukksh.ai.core.prompt.PromptLibrary.PromptContext;
import cc.ginpika.rukksh.ai.core.prompt.PromptService;
import cc.ginpika.rukksh.ai.core.prompt.block.IdentityBlock;
import cc.ginpika.rukksh.ai.core.prompt.dto.PromptDtos;
import cc.ginpika.rukksh.ai.core.prompt.skill.CodingSkill;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 成员提示词：<b>每个智能体独立一套</b>「对话」提示词（对话身份 / 对话增强 / 终端 / 子代理 /
 * 子代理回报摘要），在自己的内部页里管理，与首页对话的全局提示词（提示词页）完全隔离。
 *
 * <p>这套提示词取自 {@link PromptLibrary#CAT_CHAT} 这个大类——正是提示词页「系统级提示词」tab 的全部内容。
 * 迁移之后它在提示词页仍然是首页对话在用的那一份，而圆桌上的每位成员在这里各持一份：
 * <ul>
 *   <li><b>读</b>——{@link #view(String)} 给出这个成员的全量视图（与提示词页同构，前端复用同一套编排 UI）、
 *       {@link #resolve(String, String)} 解析某位当前生效的正文、{@link #system(String)} 按成员自己的
 *       顺序与绑定拼出它在圆桌上说话时的 system；</li>
 *   <li><b>写</b>——版本 / 生效绑定 / 拼装顺序的 CRUD，全部落在 {@code agent_prompt_*} 上。</li>
 * </ul>
 *
 * <p>普通成员优先使用自己的版本。未配置时，身份按成员名称生成，其余提示词沿用全局配置。
 *
 * <p><b>圆桌上下文（{@link PromptLibrary#CTX_ROUNDTABLE}）也是逐成员的</b>：它现在是一份普通提示词位，
 * 存在 {@code agent_prompt_*} 里（每个成员可各持一份协作规程），不再全桌共用一份。
 *
 * <p><b>内置 Agent 的取舍</b>：内置 Agent（{@link AgentDirectory#BUILTIN_ID}）的提示词恒等于全局提示词，
 * 故它这一侧的读写（含圆桌）一律路由到全局 {@link PromptService}——这样「改内置 = 改首页对话 / 改全局圆桌」，
 * 且内置不必在 {@code agent_prompt_*} 里另存一份（最简单、也保持内置 == 全局）。
 */
@Service
public class AgentPromptService {

    /** 自动分叉出来的版本名：成员第一次直接编辑「内置 / 全局」正文时使用 */
    private static final String FORKED_NAME = "自定义版本";

    private final AgentPromptStore store;
    private final PromptComposer composer;
    private final PromptService prompts;
    private final AgentStore peers;

    public AgentPromptService(AgentPromptStore store, PromptComposer composer, PromptService prompts,
                             AgentStore peers) {
        this.store = store;
        this.composer = composer;
        this.prompts = prompts;
        this.peers = peers;
    }

    // ---------- 读 ----------

    /**
     * 某成员提示词的全量视图：大类（对话 / 圆桌）→ 上下文 → 提示词位（按拼装顺序，
     * 含内置 / 版本 / 当前生效项）+ 运行时素材。结构与提示词页完全一致，前端因此复用同一套编排 UI。
     */
    public PromptDtos.PromptsView view(String peerId) {
        var member = requirePeer(peerId);
        Map<String, String> bindings = new HashMap<>();
        for (AgentPromptStore.BindingRow b : store.bindings(peerId)) {
            bindings.put(b.promptKey(), b.versionId());
        }
        Map<String, List<PromptDtos.VersionView>> versions = new HashMap<>();
        for (AgentPromptStore.VersionRow v : store.versions(peerId)) {
            versions.computeIfAbsent(v.promptKey(), k -> new ArrayList<>())
                    .add(new PromptDtos.VersionView(v.id(), v.name(), v.content(), v.updatedAt()));
        }
        /* 所有成员均可覆盖编程规程，未配置时沿用全局绑定。 */
        List<PromptDtos.CategoryView> categories = PromptLibrary.categories().stream()
                .filter(c -> PromptLibrary.CAT_CHAT.equals(c.key())
                        || PromptLibrary.CAT_SKILLS.equals(c.key()))
                .map(c -> new PromptDtos.CategoryView(c.key(), c.name(), c.description(),
                        c.contextKeys().stream()
                                .map(key -> contextViewOf(member, key, bindings, versions))
                                .flatMap(Optional::stream)
                                .toList()))
                .toList();
        return new PromptDtos.PromptsView(categories);
    }

    /** 某上下文在这一页的视图：内置 Agent（人设即全局）取全局那份，其余取这位成员自己那份 */
    private Optional<PromptDtos.ContextView> contextViewOf(
            AgentStore.AgentRow member, String contextKey, Map<String, String> bindings,
            Map<String, List<PromptDtos.VersionView>> versions) {
        return PromptLibrary.context(contextKey).map(ctx -> isBuiltin(member.id())
                ? prompts.contextView(ctx.key())
                : toContextView(member, ctx, bindings, versions));
    }

    /** 仅主控体读取全局人格。普通成员未绑定或绑定失效时，使用该成员的默认身份。 */
    public String resolve(String peerId, String slotKey) {
        if (isBuiltin(peerId)) {
            return prompts.resolve(slotKey);
        }
        String versionId = store.binding(peerId, slotKey).orElse(null);
        if (versionId != null && !versionId.isBlank()) {
            Optional<AgentPromptStore.VersionRow> row = store.version(versionId);
            if (row.isPresent() && row.get().peerId().equals(peerId)
                    && row.get().promptKey().equals(slotKey)) {
                return row.get().content();
            }
        }
        if (IdentityBlock.KEY.equals(slotKey)) {
            return peers.peer(peerId).map(AgentStore.AgentRow::name).map(IdentityBlock::memberDefault).orElse("");
        }
        return composer.resolve(slotKey);
    }

    /** 某成员在圆桌上说话时的 system：它自己那套「对话」提示词（身份 + 增强 + 终端，按它的顺序）；内置 Agent 取全局 */
    public String system(String peerId) {
        if (isBuiltin(peerId)) {
            return builtinSystem(null);
        }
        return composer.system(PromptLibrary.CTX_CHAT,
                store.orders(peerId, PromptLibrary.CTX_CHAT), key -> resolve(peerId, key));
    }

    /** The coding runtime activates this contract regardless of the originating UI. */
    public String codingSystem(String peerId) {
        var member = requirePeer(peerId);
        java.util.function.Function<String, String> content = key -> CodingSkill.forTask(resolve(peerId, key));
        String skill = isBuiltin(peerId)
                ? composer.system(PromptLibrary.CTX_IDE, content)
                : composer.system(PromptLibrary.CTX_IDE, store.orders(peerId, PromptLibrary.CTX_IDE), content);
        String name = member.name() == null ? peerId : member.name().replaceAll("\\p{Cntrl}", " ");
        return system(peerId) + "\n\n本次编程任务由成员「" + name + "」执行。编程规程不改变成员身份和权限。\n"
                + (skill.isBlank() ? "<coding_skill>\n</coding_skill>" : skill);
    }

    /** 主 Agent 的系统职责在全局人格之上恒定生效，包括首页的会话级人格版本。 */
    public String builtinSystem(String promptId) {
        return prompts.chatSystem(promptId) + """


                【系统主控职责】
                你是本软件的核心主 Agent，直接代表软件向用户负责。其他 Agent 是你可协调的专业协作者。
                你负责理解用户目标、组织分工、检查实际成果、处理受阻事项并向用户交付，不能把责任转交给其他 Agent。
                你自动拥有系统当前运行场景的全部可用能力和工具，无需逐项申请成员工具授权或工作空间绑定。
                以工具的真实结果为依据报告完成情况；用户停止、项目上下文、服务配置与任务状态仍以系统事实为准。
                """;
    }

    // ---------- 写（版本 / 绑定 / 顺序；视图由调用方重新取） ----------

    public void createVersion(String peerId, String slotKey, PromptDtos.VersionRequest req) {
        requirePeer(peerId);
        requireSlot(slotKey);
        if (isBuiltin(peerId)) {
            prompts.createVersion(slotKey, req);
            return;
        }
        requireName(req);
        store.insertVersion(new AgentPromptStore.VersionRow(UUID.randomUUID().toString(), peerId,
                slotKey, req.name().strip(), req.content() == null ? "" : req.content(), 0));
    }

    public void updateVersion(String peerId, String id, PromptDtos.VersionRequest req) {
        if (isBuiltin(peerId)) {
            prompts.updateVersion(id, req);
            return;
        }
        requireName(req);
        requireOwnedVersion(peerId, id);
        store.updateVersion(id, req.name().strip(), req.content() == null ? "" : req.content());
    }

    public void deleteVersion(String peerId, String id) {
        if (isBuiltin(peerId)) {
            prompts.deleteVersion(id);
            return;
        }
        requireOwnedVersion(peerId, id);
        store.deleteVersion(id);
        /* 版本被删，恢复该提示词位的默认值。 */
        store.clearBindingsOfVersion(id);
    }

    /** 选定生效版本，versionId 为空或 builtin 时恢复默认值。 */
    public void bind(String peerId, String slotKey, PromptDtos.BindRequest req) {
        requirePeer(peerId);
        requireSlot(slotKey);
        if (isBuiltin(peerId)) {
            prompts.bind(slotKey, req);
            return;
        }
        String versionId = req == null ? null : req.versionId();
        String id = versionId == null ? null : versionId.strip();
        if (id == null || id.isEmpty() || PromptComposer.BUILTIN.equals(id)) {
            store.saveBinding(peerId, slotKey, null);
            return;
        }
        AgentPromptStore.VersionRow row = store.version(id).orElseThrow(
                () -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "提示词版本不存在: " + id));
        if (!row.peerId().equals(peerId) || !row.promptKey().equals(slotKey)) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST,
                    "该版本不属于这位成员的提示词位 " + slotKey);
        }
        store.saveBinding(peerId, slotKey, id);
    }

    /**
     * 保存某成员某提示词位「当前生效的正文」（编辑器直接改正文走这条）：已绑定自己的版本则改那份；
     * 否则为这位成员自动分叉出一份新版本并绑定——全局与内置原文都不受影响。
     */
    public void saveContent(String peerId, String slotKey, PromptDtos.ContentRequest req) {
        requirePeer(peerId);
        requireSlot(slotKey);
        if (isBuiltin(peerId)) {
            prompts.saveContent(slotKey, req);
            return;
        }
        String body = req == null || req.content() == null ? "" : req.content();
        String active = store.binding(peerId, slotKey).orElse(null);
        if (active != null && !active.isBlank()) {
            AgentPromptStore.VersionRow row = store.version(active).orElse(null);
            if (row != null && row.peerId().equals(peerId) && row.promptKey().equals(slotKey)) {
                store.updateVersion(active, row.name(), body);
                return;
            }
        }
        String id = UUID.randomUUID().toString();
        store.insertVersion(new AgentPromptStore.VersionRow(id, peerId, slotKey, FORKED_NAME, body, 0));
        store.saveBinding(peerId, slotKey, id);
    }

    /** 覆盖某上下文内提示词位的拼装顺序（拖拽结果）；未带上的块按注册表顺序补在末尾 */
    public void saveOrder(String peerId, String contextKey, PromptDtos.OrderRequest req) {
        requirePeer(peerId);
        if (isBuiltin(peerId)) {
            prompts.saveOrder(contextKey, req);
            return;
        }
        PromptContext ctx = PromptLibrary.context(contextKey).orElseThrow(
                () -> new DomainException(DomainException.ErrorKind.BAD_REQUEST, "上下文不存在: " + contextKey));
        Set<String> known = new LinkedHashSet<>(ctx.parts());
        List<String> order = new ArrayList<>();
        List<String> given = req == null || req.slots() == null ? List.of() : req.slots();
        for (String key : given) {
            if (key != null && known.contains(key) && !order.contains(key)) {
                order.add(key);
            }
        }
        for (String key : known) {
            if (!order.contains(key)) {
                order.add(key);
            }
        }
        store.saveOrder(peerId, contextKey, order);
    }

    /** 成员被移出圆桌时清理它这套提示词（版本 / 绑定 / 顺序） */
    public void deleteAll(String peerId) {
        store.deleteAll(peerId);
    }

    // ---------- 私有 ----------

    /** 内置 Agent 的人设就是全局提示词：它这一侧的读写一律路由到全局（{@link PromptService}） */
    private static boolean isBuiltin(String peerId) {
        return AgentDirectory.isBuiltin(peerId);
    }

    private PromptDtos.ContextView toContextView(AgentStore.AgentRow member, PromptContext ctx,
                                                 Map<String, String> bindings,
                                                 Map<String, List<PromptDtos.VersionView>> versions) {
        List<PromptDtos.SlotView> parts = composer
                .orderedParts(ctx.key(), store.orders(member.id(), ctx.key())).stream()
                .map(b -> {
                    var choices = versions.getOrDefault(b.key(), List.of());
                    String active = bindings.get(b.key());
                    String selected = choices.stream().anyMatch(v -> v.id().equals(active)) ? active : null;
                    if (IdentityBlock.KEY.equals(b.key())) {
                        return new PromptDtos.SlotView(b.key(), b.name(),
                                "默认身份随成员名字更新。可在这里单独设定与用户的关系、语气和偏好。",
                                IdentityBlock.memberDefault(member.name()), "member", selected, choices);
                    }
                    boolean ide = PromptLibrary.CTX_IDE.equals(ctx.key());
                    return new PromptDtos.SlotView(b.key(), b.name(), b.description(),
                            ide ? composer.resolve(b.key()) : composer.builtinOf(b.key()),
                            ide ? "global" : "code", selected, choices);
                })
                .toList();
        List<PromptDtos.RuntimeView> runtime = ctx.runtime().stream()
                .map(r -> new PromptDtos.RuntimeView(r.key(), r.name(), r.description()))
                .toList();
        return new PromptDtos.ContextView(ctx.key(), ctx.name(), ctx.description(), parts, runtime);
    }

    private AgentStore.AgentRow requirePeer(String peerId) {
        return Optional.ofNullable(peerId).filter(id -> !id.isBlank()).flatMap(peers::peer)
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND, "成员不存在: " + peerId));
    }

    private void requireSlot(String slotKey) {
        if (!composer.hasBlock(slotKey)) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "提示词位不存在: " + slotKey);
        }
    }

    private static void requireName(PromptDtos.VersionRequest req) {
        if (req == null || req.name() == null || req.name().isBlank()) {
            throw new DomainException(DomainException.ErrorKind.BAD_REQUEST, "版本名不能为空");
        }
    }

    /** 取版本并确认它属于这位成员（防跨成员改别人的版本） */
    private AgentPromptStore.VersionRow requireOwnedVersion(String peerId, String id) {
        AgentPromptStore.VersionRow row = (id == null ? Optional.<AgentPromptStore.VersionRow>empty()
                : store.version(id))
                .orElseThrow(() -> new DomainException(DomainException.ErrorKind.NOT_FOUND,
                        "提示词版本不存在: " + id));
        if (!row.peerId().equals(peerId)) {
            throw new DomainException(DomainException.ErrorKind.NOT_FOUND, "提示词版本不存在: " + id);
        }
        return row;
    }

}
