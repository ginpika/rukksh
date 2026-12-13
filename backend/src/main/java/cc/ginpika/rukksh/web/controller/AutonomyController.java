package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.agent.runtime.ToolExecutionStore;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore;
import cc.ginpika.rukksh.ai.memory.evolution.CognitiveEvolutionStore.Policy;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Human-only controls covered by MemoryAdminInterceptor. */
@RestController
@RequestMapping("/api/memory/autonomy/{agent}")
public class AutonomyController {
    private final CognitiveEvolutionStore store;
    private final ToolExecutionStore tools;
    private final AgentStore agents;

    public AutonomyController(CognitiveEvolutionStore store, ToolExecutionStore tools, AgentStore agents) {
        this.store = store;
        this.tools = tools;
        this.agents = agents;
    }

    private void require(String agent) {
        if (agents.peer(agent).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "成员不存在");
    }

    @GetMapping
    public Map<String,Object> view(@PathVariable String agent) {
        require(agent);
        return Map.of("policy",store.policy(agent), "lessons",store.lessons(agent), "beats",store.beats(agent),
                "uncertain",tools.uncertain(agent), "excluded",store.excluded(agent),
                "available",store.withinBudget(agent));
    }

    @PutMapping
    public Policy update(@PathVariable String agent,@RequestBody Policy policy) {
        require(agent);
        try { store.configure(agent,policy); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,ex.getMessage()); }
        return store.policy(agent);
    }

    public record Decision(String action, long id, String note) {}

    @PostMapping
    public Map<String,Boolean> decide(@PathVariable String agent,@RequestBody Decision d) {
        require(agent);
        if (d.action()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        boolean ok = switch (d.action()) {
            case "completed","failed" -> tools.reconcile(agent,d.id(),"completed".equals(d.action()));
            case "enable","disable" -> {
                if (d.note()==null || d.note().isBlank()) yield false;
                store.toggle(agent,d.note(),"enable".equals(d.action()));
                yield true;
            }
            case "approve","core","retire","correct","publish" -> store.review(agent,d.id(),d.action(),d.note());
            default -> false;
        };
        if (!ok) throw new ResponseStatusException(HttpStatus.CONFLICT,"记录已变化或操作不适用，请刷新后重试");
        return Map.of("updated",true);
    }
}
