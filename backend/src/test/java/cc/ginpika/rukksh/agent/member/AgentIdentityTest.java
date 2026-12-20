package cc.ginpika.rukksh.agent.member;

import static cc.ginpika.rukksh.agent.member.AgentDirectory.BUILTIN_ID;
import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.ai.core.prompt.PromptComposer;
import cc.ginpika.rukksh.ai.core.prompt.PromptService;
import cc.ginpika.rukksh.ai.core.prompt.block.*;
import cc.ginpika.rukksh.ai.core.prompt.dto.PromptDtos;
import cc.ginpika.rukksh.ai.core.prompt.skill.CodingSkill;
import cc.ginpika.rukksh.ai.core.prompt.store.PromptStore;
import cc.ginpika.rukksh.config.LlmProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class AgentIdentityTest {
    private final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(ds);
    private final AgentPromptStore bindings = new AgentPromptStore(jdbc);
    private AgentPromptService prompts;
    private AgentDirectory directory;

    @BeforeEach
    void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        var agents = new AgentStore(jdbc);
        new AgentSeeder(agents);
        var global = new PromptStore(jdbc);
        var props = new LlmProps();
        props.setSystemPrompt("主控体专属环境人格");
        var composer = new PromptComposer(global, props, List.of(new IdentityBlock(), new ChatGuidanceBlock(),
                new TerminalBlock(), new CodingSkill(), new SubagentBlock(), new SubagentSummaryBlock(),
                new CoordinationBlock()));
        prompts = new AgentPromptService(bindings, composer, new PromptService(composer, global), agents);
        directory = new AgentDirectory(agents, null, prompts, null, new ObjectMapper());
    }

    @AfterEach
    void close() {
        ds.destroy();
    }

    @Test
    void newMemberUsesOnlyItsOwnNameEvenWhenCoreHasAnActiveVersion() {
        assertEquals("env", identity(BUILTIN_ID).builtinSource());
        assertTrue(prompts.system(BUILTIN_ID).contains("主控体专属环境人格"));
        var id = directory.create("小林", null, null, null, null, null, null).id();
        assertMemberDefault(id, "小林");
        prompts.saveContent(BUILTIN_ID, "identity", new PromptDtos.ContentRequest("主控体专属自定义人格"));
        assertTrue(prompts.system(BUILTIN_ID).contains("主控体专属自定义人格"));
        assertMemberDefault(id, "小林");
        var second = directory.create("小雨", null, null, "私人备注", null, "展示角色", null).id();
        assertMemberDefault(second, "小雨");
        assertFalse(identity(second).builtin().contains("私人备注"));
        assertFalse(identity(second).builtin().contains("展示角色"));
    }

    @Test
    void memberVersionSurvivesRenameAndClearingOrLosingItRestoresMemberDefault() {
        var id = directory.create("小林", null, null, null, null, null, null).id();
        prompts.saveContent(id, "identity", new PromptDtos.ContentRequest("独立的人格"));
        var version = identity(id).activeVersionId();
        directory.update(id, "小雨", null, null, null, null, null, null, null);
        assertTrue(prompts.system(id).contains("独立的人格"));
        assertFalse(prompts.system(BUILTIN_ID).contains("独立的人格"));
        prompts.bind(id, "identity", new PromptDtos.BindRequest("builtin"));
        assertMemberDefault(id, "小雨");
        prompts.bind(id, "identity", new PromptDtos.BindRequest(version));
        prompts.deleteVersion(id, version);
        assertMemberDefault(id, "小雨");
        bindings.saveBinding(id, "identity", version);
        assertMemberDefault(id, "小雨");
    }

    private void assertMemberDefault(String id, String name) {
        var slot = identity(id);
        assertEquals("member", slot.builtinSource());
        assertFalse(slot.description().contains(".env"));
        assertNull(slot.activeVersionId());
        assertTrue(slot.builtin().contains(name));
        assertEquals(slot.builtin(), prompts.resolve(id, "identity"));
        for (String system : List.of(prompts.system(id), prompts.codingSystem(id))) {
            assertTrue(system.contains("<persona>\n" + slot.builtin() + "\n</persona>"));
            assertFalse(system.contains("主控体专属"));
            assertFalse(system.contains("系统主控职责"));
        }
    }

    private PromptDtos.SlotView identity(String id) {
        return prompts.view(id).categories().stream().flatMap(c -> c.contexts().stream())
                .flatMap(c -> c.parts().stream()).filter(s -> "identity".equals(s.key())).findFirst().orElseThrow();
    }
}
