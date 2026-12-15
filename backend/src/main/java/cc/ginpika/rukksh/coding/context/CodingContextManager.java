package cc.ginpika.rukksh.coding.context;

import cc.ginpika.rukksh.ai.runtime.CalibratedTokenEstimator;
import cc.ginpika.rukksh.ai.runtime.ContextWindowManager;
import cc.ginpika.rukksh.coding.dto.CodingDtos.ContextView;
import cc.ginpika.rukksh.coding.dto.CodingDtos.Run;
import cc.ginpika.rukksh.coding.dto.CodingDtos.Session;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.config.SettingsService;
import cc.ginpika.rukksh.shared.error.DomainException;
import cc.ginpika.rukksh.stats.TokenUsageService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 当前主任务的可续接检查点与全会话计量分开计算。接口不返回消息、工具输出或端点。 */
@Component
public class CodingContextManager {
    private static final Set<String> IDLE = Set.of("REVIEWABLE","COMPLETED","PAUSED","FAILED","CANCELLED","INTERRUPTED");
    private final CodingStore store;
    private final ObjectMapper json;
    private final TokenUsageService usage;
    private final SettingsService settings;

    public CodingContextManager(CodingStore store, ObjectMapper json, TokenUsageService usage, SettingsService settings) {
        this.store = store;
        this.json = json;
        this.usage = usage;
        this.settings = settings;
    }

    public ContextView inspect(Run run, boolean active) {
        return plan(run, active).view();
    }

    public void compact(Run run, boolean active, long revision) {
        if (run.updatedAt() != revision) throw conflict("会话已更新，请刷新后重新确认");
        var plan = plan(run, active);
        if (plan.view().readOnlyReason() != null) throw conflict(plan.view().readOnlyReason());
        store.compactCheckpoint(run, plan.session(), plan.original(), plan.messages(), plan.view().reclaimableTokens());
    }

    private record Plan(ContextView view, String session, String original, ArrayNode messages) {}
    private record Parts(long system, long dialogue, long results) {
        long total() { return system + dialogue + results; }
    }

    private static Parts estimate(ArrayNode messages, double ratio) {
        long system = 0, dialogue = 0, results = 0;
        for (var item : messages) {
            long raw = CalibratedTokenEstimator.estimateRaw(item);
            switch (item.path("role").asText()) {
                case "system", "developer" -> system += raw;
                case "tool" -> results += raw;
                default -> dialogue += raw;
            }
        }
        return new Parts(Math.round(system * ratio), Math.round(dialogue * ratio), Math.round(results * ratio));
    }

    private Plan plan(Run run, boolean active) {
        Session session = store.sessionOf(run);
        String original = store.messages(run.id());
        ArrayNode messages = json.createArrayNode();
        if (original != null && !original.isBlank()) {
            try { messages = json.readValue(original, ArrayNode.class); }
            catch (java.io.IOException e) { throw conflict("无法读取当前上下文"); }
        }
        var info = store.selectedModel(run.id());
        var resolved = SettingsService.ResolvedModel.resolve(settings, run.modelId());
        var target = resolved.target();
        String model = info.path("model").asText(target.model());
        int window = info.path("contextWindow").asInt(resolved.contextWindow());
        double ratio = model != null && model.equals(target.model())
                ? CalibratedTokenEstimator.ratio(TokenUsageService.providerOf(target.baseUrl()), model) : 1;
        var parts = estimate(messages, ratio);
        long tools = Math.round(info.path("toolTokens").asLong() * ratio);
        int count = messages.size();
        String reason = null;
        long saved = 0;
        if (!run.id().equals(session.lastRunId())) reason = "历史轮次只读，请回到最新轮次管理。";
        else if (store.projectManaged(run.id())) reason = "项目委托的上下文由看板管理。";
        else if (active || !IDLE.contains(run.status())) reason = "任务运行中，结束后可压缩。";
        else if (count < 5 || !"system".equals(messages.path(0).path("role").asText())) reason = "可整理的历史消息不足。";
        else {
            // 只改内存中的副本。保持最近的对话和调用组，真实写入前再次核对任务与会话版本。
            var body = json.createObjectNode();
            body.set("messages", messages);
            var result = ContextWindowManager.compactLocally(json, body, window, Math.min(4, count - 3));
            if (result.compacted()) {
                saved = Math.max(0, parts.total() - estimate(messages, ratio).total());
            }
            if (saved == 0) reason = "目前没有可压缩的早期内容。";
        }
        var view = new ContextView(run.id(), run.updatedAt(), model, window, info.path("inputBudget").asInt(),
                parts.total() + tools, parts.system(), parts.dialogue(), parts.results(), tools, info.has("toolTokens"), count, saved, reason,
                usage.codingUsage(run.ownerId(), session.id()));
        return new Plan(view, session.id(), original, messages);
    }

    private static DomainException conflict(String message) {
        return new DomainException(DomainException.ErrorKind.CONFLICT, message);
    }
}
