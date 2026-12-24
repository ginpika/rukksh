package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryAccess;
import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.ai.memory.store.MemoryRetractionStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryWorkStore;
import cc.ginpika.rukksh.config.MemoryProps;
import java.time.Duration;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Fast path for human turns. No model output, tool output or conversation history is a preference vote. */
@Service
public class ConversationMemory {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private final MemoryWorkStore work;
    private final MemoryRetractionStore retractions;
    private final MemoryProps props;
    private final MemoryAccess access;

    public ConversationMemory(MemoryWorkStore work, MemoryRetractionStore retractions, MemoryProps props, MemoryAccess access) {
        this.work = work;
        this.retractions = retractions;
        this.props = props;
        this.access = access;
    }

    @Transactional
    /** 返回是否为经过来源核验、可参与个人画像提炼的普通单聊。 */
    public boolean capture(MemoryExec exec, String input, String refs) {
        if (!props.isEnabled() || exec.human() || exec.surface() != MemorySurface.CHAT
                || exec.sessionId() == null || exec.sessionId().isBlank()
                || exec.identityOrInferred() != MemoryIdentity.REAL) return false;
        String quote = MemoryEvidence.userQuote(refs, input);
        var sources = MemoryEvidence.references(quote);
        if (sources.size() != 1 || !retractions.current(refs)) return false;
        String ref = sources.iterator().next();
        if (!ref.matches("chat_message:[1-9][0-9]*")) return false;
        long message = Long.parseLong(ref.substring("chat_message:".length()));
        long now = System.currentTimeMillis();
        long observed = MemoryEvidence.latestObservation(quote);
        if (observed <= 0 || observed > now) return false;
        String mode = access.inputMode(exec, message, input, observed);
        if (mode == null) return false;
        long ttl = props.getWork().getTtlMs();
        long expiry = observed + (ttl > 0 ? Math.min(DAY, ttl) : DAY);
        if (expiry <= now) return false;
        work.rememberInput(exec, message, input, expiry);
        return "ai".equals(mode) && exec.projectId() == null;
    }
}
