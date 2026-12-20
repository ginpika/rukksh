package cc.ginpika.rukksh.agent.chat;

import cc.ginpika.rukksh.ai.core.tool.chat.ConversationTools;

import cc.ginpika.rukksh.agent.peer.AgentMessageService;
import cc.ginpika.rukksh.ai.core.tool.ToolDomain;
import cc.ginpika.rukksh.ai.core.tool.memory.ManageProjectTool;
import cc.ginpika.rukksh.ai.core.tool.heartbeat.CreatePlanTool;
import cc.ginpika.rukksh.ai.core.tool.heartbeat.DelegatePlanTool;
import cc.ginpika.rukksh.ai.core.tool.subagent.DelegateSubagentTool;
import cc.ginpika.rukksh.ai.core.tool.heartbeat.DeletePlanTool;
import cc.ginpika.rukksh.ai.core.tool.subagent.ReadSubagentRunTool;
import cc.ginpika.rukksh.ai.core.tool.heartbeat.UpdatePlanTool;
import java.util.Set;

/** Temporary sessions cannot share memory or delegate their context. */
public final class ChatToolPolicy {
    private ChatToolPolicy() {}
    static final Set<String> PLAN_TOOLS = Set.of(
            DelegatePlanTool.NAME, CreatePlanTool.NAME, UpdatePlanTool.NAME, DeletePlanTool.NAME);

    /** 由子代理模块执行的工具：派一个匿名子代理 + 按 id 翻任意一次执行的过程 */
    static final Set<String> SUBAGENT_TOOLS = Set.of(
            DelegateSubagentTool.NAME, ReadSubagentRunTool.NAME);

    public static boolean requiresMemory(String name) {
        return ConversationTools.handles(name) || PersonalTodoTools.handles(name) || cc.ginpika.rukksh.ai.memory.MemoryToolExecutor.handles(name)
                || ManageProjectTool.NAME.equals(name) || AgentMessageService.handles(name)
                || PLAN_TOOLS.contains(name) || SUBAGENT_TOOLS.contains(name)
                || cc.ginpika.rukksh.coding.integration.CodingTaskTool.NAME.equals(name);
    }

    public static boolean requiresMemory(cc.ginpika.rukksh.ai.core.tool.AiTool tool) {
        return requiresMemory(tool.name()) || tool.domain() == ToolDomain.GRAPH || tool.domain() == ToolDomain.MEMORY;
    }
}
