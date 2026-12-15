package cc.ginpika.rukksh.coding.integration;

import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.agent.member.AgentPromptService;
import cc.ginpika.rukksh.agent.member.AgentStore;
import cc.ginpika.rukksh.coding.dto.CodingDtos.Agent;
import cc.ginpika.rukksh.shared.error.DomainException;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/** Resolve the selected member at submission. Resumes use the saved snapshot. */
@Component
@DependsOn({"schemaMigrations", "agentSeeder"})
public class CodingAgent {
    private final AgentStore agents;
    private final AgentPromptService prompts;
    public CodingAgent(AgentStore agents, AgentPromptService prompts) {
        this.agents = agents;
        this.prompts = prompts;
    }
    public Agent profile() { return profile(BuiltinAgents.CORE); }
    public Agent profile(String agentId) {
        var row = agents.peer(agentId).orElseThrow(() ->
                new DomainException(
                        DomainException.ErrorKind.BAD_REQUEST, "编程成员不存在或已移除"));
        return new Agent(row.id(), row.name(), row.modelId(), row.avatar());
    }
    /** Avatar data URLs belong in the UI, never in the model's tool result. */
    public Agent toolProfile(String agentId) {
        Agent member = profile(agentId);
        return new Agent(member.id(), member.name(), member.modelId());
    }
    public String instructions(String agentId) { return prompts.codingSystem(agentId); }
    public String modelId(String agentId, String requested) {
        Agent member = profile(agentId);
        return requested == null || requested.isBlank() ? member.modelId() : requested;
    }
}
