package cc.ginpika.rukksh.config;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.sqlite.SQLiteConfig;

/** Applies saved application settings after config files and .env have loaded, before logging and bean binding. */
public final class DeploymentSettingsBootstrap implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {
    static final String SOURCE = "rukkshDeploymentSettings";
    private static final String SQLITE = "jdbc:sqlite:";

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 15;
    }

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        load(event.getEnvironment());
    }

    static void load(ConfigurableEnvironment environment) {
        String url = environment.getProperty("spring.datasource.url", "");
        if (!url.startsWith(SQLITE)) return;
        String path = url.substring(SQLITE.length());
        if (path.isBlank() || path.equals(":memory:") || path.contains("mode=memory")) return;
        if (Files.notExists(databaseFile(path))) return;

        Map<String, String> saved = savedOptions(url);
        Map<String, Object> effective = new LinkedHashMap<>();
        for (DeploymentOption option : DeploymentOption.ALL) {
            String value = saved.get(option.key());
            if (value != null && !option.launcher() && !external(environment, option)) {
                effective.put(option.property(), option.validate(value));
            }
        }
        environment.getPropertySources().addFirst(new MapPropertySource(SOURCE, effective));
    }

    private static Path databaseFile(String path) {
        int query = path.indexOf('?');
        String clean = query < 0 ? path : path.substring(0, query);
        if (!clean.startsWith("file:")) return Path.of(clean);
        URI file = URI.create(clean);
        return Path.of(file.isOpaque() ? file.getSchemeSpecificPart() : file.getPath());
    }

    private static Map<String, String> savedOptions(String url) {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        try (var connection = DriverManager.getConnection(url, config.toProperties());
             var query = connection.createStatement()) {
            try (var result = query.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='deployment_setting'")) {
                if (!result.next()) return Map.of();
            }
            Map<String, String> values = new LinkedHashMap<>();
            try (var result = query.executeQuery("SELECT option_key, option_value FROM deployment_setting")) {
                while (result.next()) values.put(result.getString(1), result.getString(2));
            }
            return values;
        } catch (SQLException error) {
            throw new IllegalStateException("无法从当前 SQLite 数据库加载部署设置", error);
        }
    }

    static boolean external(ConfigurableEnvironment environment, DeploymentOption option) {
        for (var source : environment.getPropertySources()) {
            String name = source.getName();
            if (name.equals(SOURCE) || name.equals("configurationProperties") || name.equals("defaultProperties")) continue;
            if (source.containsProperty(option.key())) return true;
            if (!name.contains("class path resource [application.yaml]") && source.containsProperty(option.property())) return true;
        }
        return false;
    }
}
