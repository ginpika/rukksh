package cc.ginpika.rukksh.agent.work;

import cc.ginpika.rukksh.agent.chat.ChatSessionService;
import cc.ginpika.rukksh.agent.context.ContextProvider;
import cc.ginpika.rukksh.agent.context.ContextRequest;
import cc.ginpika.rukksh.ai.core.UserScope;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** The last visible card is untrusted, dynamic context for follow-up questions in its own thread. */
@Component
@Order(21)
class WorkChatContext implements ContextProvider {
    private final WorkChat chat;

    WorkChatContext(WorkChat chat) { this.chat=chat; }

    @Override public boolean dynamicTail() { return true; }

    @Override public String systemSuffix(ContextRequest req) {
        String owner=UserScope.get();
        if (owner==null || req.surface()!=ContextRequest.Surface.CHAT || req.memoryOff() || req.preview()
                || req.sessionId()==null || req.projectId()==null) return "";
        return chat.latest(owner,req.sessionId(),req.projectId(),ChatSessionService.ownerOf(req.agentId()));
    }
}
