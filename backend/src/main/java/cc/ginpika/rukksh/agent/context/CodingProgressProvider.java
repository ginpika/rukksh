package cc.ginpika.rukksh.agent.context;

import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.ai.core.UserScope;
import cc.ginpika.rukksh.coding.config.CodingProps;
import cc.ginpika.rukksh.coding.store.CodingStore;
import org.springframework.stereotype.Component;

/** Keep the chat model aware of IDE-side changes without replaying repository content or tool logs. */
@Component
public record CodingProgressProvider(CodingStore store, CodingProps props) implements ContextProvider {
    @Override public boolean dynamicTail() { return true; }

    @Override public String systemSuffix(ContextRequest req) {
        if (!props.isEnabled() || req.memoryOff() || req.surface()!=ContextRequest.Surface.CHAT) return "";
        String member = req.agentId()==null || req.agentId().isBlank() ? BuiltinAgents.CORE : req.agentId();
        var items = store.progress(UserScope.get(),member,req.sessionId());
        if (items.isEmpty()) return "";
        var text = new StringBuilder("本对话关联的编程会话。用 coding_task read 核对最新结果，避免重复开工。");
        for (var item : items) {
            text.append("\nrunId=").append(item.id()).append(" sessionId=").append(item.sessionId())
                    .append(" repositoryId=").append(item.repositoryId()).append(" ").append(item.mode())
                    .append(" ").append(item.status()).append(" 验证=").append(item.validationStatus());
        }
        return text.toString();
    }
}
