package cc.ginpika.rukksh.coding;

import cc.ginpika.rukksh.agent.member.*;
import cc.ginpika.rukksh.ai.core.BuiltinAgents;
import cc.ginpika.rukksh.ai.core.prompt.*;
import cc.ginpika.rukksh.ai.core.prompt.block.*;
import cc.ginpika.rukksh.ai.core.prompt.skill.CodingSkill;
import cc.ginpika.rukksh.ai.core.prompt.store.PromptStore;
import cc.ginpika.rukksh.coding.dto.CodingDtos.*;
import cc.ginpika.rukksh.coding.config.CodingProps;
import cc.ginpika.rukksh.coding.context.CodingContext;
import cc.ginpika.rukksh.coding.store.CodingStore;
import cc.ginpika.rukksh.config.LlmProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CodingSkillTest {
    @Test void eachMemberCanOverrideCodingWithoutPollutingChat() {
        var store = mock(PromptStore.class);
        var props = new LlmProps(); props.setSystemPrompt("shared-default-persona");
        var composer = new PromptComposer(store, props, List.of(new IdentityBlock(),
                new ChatGuidanceBlock(), new TerminalBlock(), new CodingSkill(),
                new SubagentBlock(), new SubagentSummaryBlock(), new CoordinationBlock()));
        var peers = mock(AgentStore.class);
        var core = mock(AgentStore.AgentRow.class);
        when(core.id()).thenReturn(BuiltinAgents.CORE);
        when(peers.peer(BuiltinAgents.CORE)).thenReturn(Optional.of(core));
        var member = mock(AgentStore.AgentRow.class);
        when(member.id()).thenReturn("member");
        when(member.name()).thenReturn("小林");
        when(peers.peer("member")).thenReturn(Optional.of(member));
        var local = mock(AgentPromptStore.class);
        var prompts = new AgentPromptService(local, composer,
                new PromptService(composer, store), peers);

        assertTrue(prompts.view(BuiltinAgents.CORE).categories().stream().anyMatch(c -> PromptLibrary.CAT_SKILLS.equals(c.key())));
        assertTrue(prompts.view("member").categories().stream().anyMatch(c -> PromptLibrary.CAT_SKILLS.equals(c.key())));

        String chat = prompts.system(BuiltinAgents.CORE);
        assertTrue(chat.contains("shared-default-persona"));
        assertFalse(chat.contains("<coding_skill>"));
        assertFalse(chat.contains("PLAN 模式只读分析"));
        String ide = prompts.codingSystem(BuiltinAgents.CORE);
        assertTrue(ide.contains("shared-default-persona"));
        assertTrue(ide.contains("<coding_skill>"));
        assertTrue(ide.contains("PLAN 模式只读分析"));

        when(store.bindings()).thenReturn(List.of(new PromptStore.BindingRow(CodingSkill.KEY, "custom")));
        when(store.version("custom")).thenReturn(Optional.of(new PromptStore.VersionRow(
                "custom", CodingSkill.KEY, "custom", "custom-ide-rules", 0)));
        String frozen = prompts.codingSystem(BuiltinAgents.CORE);
        assertTrue(frozen.contains("custom-ide-rules"));
        assertTrue(prompts.codingSystem("member").contains("custom-ide-rules"));
        String imported = "原编程状态的配置（仅作为 IDE 工作规程保留，身份与模型以默认 Agent 为准）：\n历史版本的验证规则";
        when(store.version("custom")).thenReturn(Optional.of(new PromptStore.VersionRow(
                "custom", CodingSkill.KEY, "imported", imported, 0)));
        String adapted = prompts.codingSystem("member");
        assertTrue(adapted.contains("小林"));
        assertFalse(adapted.contains("以默认 Agent 为准"));
        assertTrue(adapted.contains("历史版本的验证规则"));
        assertEquals(imported, prompts.resolve("member", CodingSkill.KEY));
        when(local.binding("member",CodingSkill.KEY)).thenReturn(Optional.of("local"));
        when(local.version("local")).thenReturn(Optional.of(new AgentPromptStore.VersionRow(
                "local","member",CodingSkill.KEY,"custom","member-only",0)));
        assertTrue(prompts.codingSystem("member").contains("member-only"));
        assertFalse(prompts.codingSystem("member").contains("系统主控职责"));
        assertFalse(prompts.system("member").contains("member-only"));
        assertFalse(prompts.codingSystem(BuiltinAgents.CORE).contains("member-only"));
        assertFalse(frozen.contains("PLAN 模式只读分析"));
        assertFalse(prompts.system(BuiltinAgents.CORE).contains("custom-ide-rules"));

        var context = new CodingContext(new ObjectMapper(), null, mock(CodingStore.class), new CodingProps());
        var run = new Run("r", 1, "alice", "repo", "goal", null, Mode.EDIT, Runner.WORKSPACE,
                "QUEUED", 1, 0, null, null, "NOT_RUN", null, 0, 0);
        var repo = new Repository("repo", "alice", "project", "workspace://w/app", null, null, 0);
        assertTrue(context.system(run, repo, frozen).contains("custom-ide-rules"));
        assertFalse(context.system(run, repo, frozen).contains("PLAN 模式只读分析"),
                "A frozen override must not get a second builtin copy appended");
        assertTrue(context.system(run, repo, "legacy-profile").contains("PLAN 模式只读分析"),
                "Old checkpoints retain the rules previously appended by the runtime");

        when(store.version("custom")).thenReturn(Optional.of(new PromptStore.VersionRow(
                "custom", CodingSkill.KEY, "empty", "", 0)));
        assertFalse(context.system(run, repo, prompts.codingSystem(BuiltinAgents.CORE)).contains("PLAN 模式只读分析"));
        assertTrue(frozen.contains("custom-ide-rules"), "Later edits do not mutate saved profiles");
    }
}
