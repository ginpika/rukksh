package cc.ginpika.rukksh.ai.core;

import cc.ginpika.rukksh.config.MemoryProps;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Shared decision for memory tools, derived records and recall traces, including delegated work. */
@Component
public class MemoryAccess {
    private final JdbcTemplate jdbc;
    private final MemoryProps props;

    public MemoryAccess(JdbcTemplate jdbc, MemoryProps props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public boolean enabled() { return props.isEnabled(); }

    public boolean allowed(MemoryExec scope) {
        if (!enabled() || scope == null) return false;
        if (scope.taskId() != null && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM memory_retracted_source WHERE ref=?)",
                Boolean.class, "task:" + scope.taskId()))) return false;
        if (scope.sessionId() == null) return true;
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM hub_session WHERE id=? AND COALESCE(memory_off,0)=0)",
                Boolean.class, scope.sessionId()));
    }

    public boolean traceAllowed() {
        MemoryExec scope = MemoryScopeCtx.get();
        return scope == null ? enabled() : allowed(scope);
    }
}
