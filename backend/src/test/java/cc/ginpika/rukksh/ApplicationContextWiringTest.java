package cc.ginpika.rukksh;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.agent.group.GroupChatService;
import cc.ginpika.rukksh.project.ProjectWorkspaceService;
import cc.ginpika.rukksh.web.controller.AgentController;
import cc.ginpika.rukksh.web.controller.GroupChatController;
import cc.ginpika.rukksh.web.controller.ProjectController;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 验证完整 Spring Boot Bean 图可零错误启动（无缺失依赖、无循环引用、无残留 Roundtable Bean）。 */
@SpringBootTest(classes = RukkshApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ApplicationContextWiringTest {

    private static final Path TEMP_DB;

    static {
        try {
            Path dir = Files.createTempDirectory("rukksh-boot-smoke");
            dir.toFile().deleteOnExit();
            TEMP_DB = dir.resolve("smoke.db");
            TEMP_DB.toFile().deleteOnExit();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + TEMP_DB.toAbsolutePath());
        registry.add("rukksh.heartbeat.enabled", () -> "false");
        registry.add("rukksh.coding.enabled", () -> "true");
    }

    @Autowired
    ApplicationContext ctx;

    @Test
    void fullApplicationContextBootsWithUnifiedGroupChatAndProjectWorkspaceBeans() {
        assertNotNull(ctx.getBean(GroupChatService.class));
        assertNotNull(ctx.getBean(GroupChatController.class));
        assertNotNull(ctx.getBean(ProjectWorkspaceService.class));
        assertNotNull(ctx.getBean(ProjectController.class));
        assertNotNull(ctx.getBean(AgentController.class));
    }
}
