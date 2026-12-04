package cc.ginpika.rukksh.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.shared.error.DomainException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.env.MockEnvironment;

class DeploymentSettingsTest {
    @TempDir Path directory;
    private String url;
    private JdbcTemplate jdbc;

    @BeforeEach
    void schema() {
        url = "jdbc:sqlite:" + directory.resolve("settings.db");
        var database = new DriverManagerDataSource(url);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(database);
        jdbc = new JdbcTemplate(database);
    }

    @Test
    void savesPartialChangesAndAppliesThemOnStartup() throws IOException {
        var first = new DeploymentSettings(environment(), jdbc);
        var saved = first.update(Map.of("RUKKSH_ARTICLE_DIR", directory.resolve("articles").toString(),
                "CONTEXT_DEFERRED_TOOLS", "false", "MEMORY_TOP_K", "8", "RUKKSH_CODING_RUNS", "3"), true, "18081");
        assertEquals("true", field(saved, "CONTEXT_DEFERRED_TOOLS").active());
        assertTrue(field(saved, "CONTEXT_DEFERRED_TOOLS").pendingRestart());

        var secondEnvironment = environment();
        DeploymentSettingsBootstrap.load(secondEnvironment);
        assertEquals("3", secondEnvironment.getProperty("rukksh.coding.max-concurrent-runs"));
        assertEquals("8", secondEnvironment.getProperty("rukksh.memory.top-k"));
        assertEquals(directory.resolve("articles").toString(), secondEnvironment.getProperty("rukksh.article-dir"));
        var second = new DeploymentSettings(secondEnvironment, jdbc);
        var applied = field(second.view(true, "18081"), "CONTEXT_DEFERRED_TOOLS");
        assertEquals("false", applied.active());
        assertEquals("true", applied.fallback());
        assertFalse(applied.pendingRestart());

        var reset = second.update(Collections.singletonMap("CONTEXT_DEFERRED_TOOLS", null), true, "18081");
        assertNull(field(reset, "CONTEXT_DEFERRED_TOOLS").saved());
        assertTrue(field(reset, "CONTEXT_DEFERRED_TOOLS").pendingRestart());
        var thirdEnvironment = environment();
        DeploymentSettingsBootstrap.load(thirdEnvironment);
        assertEquals("true", thirdEnvironment.getProperty("rukksh.context.deferred-tools"));
        assertEquals("8", thirdEnvironment.getProperty("rukksh.memory.top-k"));
    }

    @Test
    void externalOverrideWinsAndAllowsClearingSavedSsoSettings() throws IOException {
        new DeploymentSettings(environment(), jdbc).update(Map.of("SSO_SERVER_URL", "https://login.invalid"), true, "18081");
        var environment = environment();
        environment.getPropertySources().addFirst(new MapPropertySource("dotenv", Map.of("SSO_SERVER_URL", "")));
        DeploymentSettingsBootstrap.load(environment);
        var settings = new DeploymentSettings(environment, jdbc);
        var overridden = field(settings.view(false, "18081"), "SSO_SERVER_URL");
        assertEquals("", overridden.active());
        assertEquals("external", overridden.source());
        assertFalse(overridden.editable());
        assertTrue(overridden.resettable());
        assertFalse(overridden.pendingRestart());
        assertThrows(DomainException.class, () -> settings.update(Map.of("SSO_SERVER_URL", "https://other.invalid"), false, "18081"));
        settings.update(Collections.singletonMap("SSO_SERVER_URL", null), false, "18081");
        var restarted = environment();
        DeploymentSettingsBootstrap.load(restarted);
        assertEquals("", restarted.getProperty("rukksh.sso.server-url"));
    }

    @Test
    void validatesAllFieldsBeforeWritingAndRestrictsHostSettings() throws IOException {
        var settings = new DeploymentSettings(environment(), jdbc);
        assertFalse(field(settings.view(false, "3000"), "RUKKSH_CODING_LOCAL_EXECUTION").editable());
        assertEquals("3000", field(settings.view(false, "3000"), "RUKKSH_HOST_PORT").active());
        assertThrows(DomainException.class, () -> settings.update(Map.of("RUKKSH_DB_PATH", "/data/other.db"), true, "18081"));
        assertThrows(DomainException.class, () -> settings.update(Map.of("RUKKSH_CODING_LOCAL_EXECUTION", "true"), false, "18081"));
        assertThrows(DomainException.class, () -> settings.update(Map.of("RUKKSH_WEB_PROXY_SERVER", "http://user:password@proxy:80"), true, "18081"));
        assertThrows(DomainException.class, () -> settings.update(Map.of("RUKKSH_WEB_LOCALE", "${LLM_API_KEY}"), true, "18081"));
        Map<String, String> mixed = new LinkedHashMap<>();
        mixed.put("MEMORY_TOP_K", "8");
        mixed.put("CONTEXT_WORKING_WINDOW_SHARE_PERCENT", "101");
        assertThrows(DomainException.class, () -> settings.update(mixed, true, "18081"));
        assertNull(field(settings.view(true, "18081"), "MEMORY_TOP_K").saved());
    }

    @Test
    void leavesAFirstRunDatabaseUriForSpringToInitialize() throws IOException {
        Path fresh = directory.resolve("fresh instance.db");
        var environment = environment();
        environment.getPropertySources().addFirst(new MapPropertySource("commandLineArgs",
                Map.of("spring.datasource.url", "jdbc:sqlite:" + fresh.toUri() + "?mode=rwc")));
        DeploymentSettingsBootstrap.load(environment);
        assertFalse(java.nio.file.Files.exists(fresh));
    }

    private MockEnvironment environment() throws IOException {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("launch", Map.of("RUKKSH_DB_PATH", url.substring("jdbc:sqlite:".length()))));
        var application = new ClassPathResource("application.yaml");
        var sources = new YamlPropertySourceLoader().load("Config resource 'class path resource [application.yaml]'", application);
        sources.forEach(environment.getPropertySources()::addLast);
        return environment;
    }

    private static DeploymentSettings.Field field(List<DeploymentSettings.Field> fields, String key) {
        return fields.stream().filter(item -> item.key().equals(key)).findFirst().orElseThrow();
    }
}
