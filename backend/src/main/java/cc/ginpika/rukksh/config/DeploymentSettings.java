package cc.ginpika.rukksh.config;

import cc.ginpika.rukksh.shared.error.DomainException;
import java.net.URI;
import java.time.DateTimeException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeploymentSettings {
    private static final Map<String, DeploymentOption> OPTIONS = DeploymentOption.ALL.stream()
            .collect(Collectors.toUnmodifiableMap(DeploymentOption::key, Function.identity()));

    public record Field(String key, String group, String label, String hint, String type,
                        List<String> choices, Integer min, Integer max, String active, String saved, String fallback,
                        String source, boolean editable, boolean resettable, boolean pendingRestart) { }

    private final ConfigurableEnvironment environment;
    private final JdbcTemplate jdbc;

    public DeploymentSettings(ConfigurableEnvironment environment, JdbcTemplate jdbc) {
        this.environment = environment;
        this.jdbc = jdbc;
    }

    public List<Field> view(boolean hostAccess, String detectedHostPort) {
        Map<String, String> saved = jdbc.query("SELECT option_key, option_value FROM deployment_setting", rs -> {
            Map<String, String> result = new LinkedHashMap<>();
            while (rs.next()) result.put(rs.getString(1), rs.getString(2));
            return result;
        });
        var startup = environment.getPropertySources().get(DeploymentSettingsBootstrap.SOURCE);
        var fallbackSources = new MutablePropertySources(environment.getPropertySources());
        fallbackSources.remove(DeploymentSettingsBootstrap.SOURCE);
        fallbackSources.remove("configurationProperties");
        var fallbackConfig = new PropertySourcesPropertyResolver(fallbackSources);
        return DeploymentOption.ALL.stream().map(option -> {
            boolean external = DeploymentSettingsBootstrap.external(environment, option);
            String active = environment.getProperty(option.property());
            String fallback = fallbackConfig.getProperty(option.property());
            if ("RUKKSH_PORT".equals(option.key()) && "0".equals(active)) active = environment.getProperty("local.server.port", active);
            if ("RUKKSH_HOST_PORT".equals(option.key()) && active == null) active = detectedHostPort;
            if ("RUKKSH_DB_PATH".equals(option.key()) && active != null) active = active.replaceFirst("^jdbc:sqlite:", "").replaceFirst("\\?.*$", "");
            if (active != null && (option.kind() == DeploymentOption.Kind.URL || option.kind() == DeploymentOption.Kind.PROXY)) {
                active = safeUrl(active);
                if (fallback != null) fallback = safeUrl(fallback);
            }
            String stored = saved.get(option.key());
            Object applied = startup == null ? null : startup.getProperty(option.property());
            String source = option.launcher() ? "launcher" : external ? "external" : applied != null ? "saved" : "default";
            return new Field(option.key(), option.group(), option.label(), option.hint(),
                    option.kind().name().toLowerCase(Locale.ROOT), option.choices(), option.min(), option.max(),
                    active, stored, fallback, source, editable(option, external, hostAccess),
                    stored != null && editable(option, false, hostAccess),
                    !option.launcher() && !external && !Objects.equals(applied, stored));
        }).toList();
    }

    @Transactional
    public List<Field> update(Map<String, String> changes, boolean hostAccess, String detectedHostPort) {
        if (changes == null || changes.isEmpty() || changes.size() > OPTIONS.size()) {
            throw bad("请选择要修改的部署参数");
        }
        Map<String, String> valid = new LinkedHashMap<>();
        changes.forEach((key, value) -> {
            DeploymentOption option = OPTIONS.get(key);
            if (option == null) throw bad("未知部署参数");
            boolean lockedByEnvironment = value != null && DeploymentSettingsBootstrap.external(environment, option);
            if (!editable(option, lockedByEnvironment, hostAccess)) {
                throw new DomainException(DomainException.ErrorKind.FORBIDDEN, option.label() + "当前不可修改");
            }
            try {
                valid.put(key, option.validate(value));
            } catch (NumberFormatException | DateTimeException invalid) {
                throw bad(option.label() + "的数值或格式无效");
            } catch (IllegalArgumentException invalid) {
                throw bad(option.label() + "：" + invalid.getMessage());
            }
        });
        valid.forEach((key, value) -> {
            if (value == null) {
                jdbc.update("DELETE FROM deployment_setting WHERE option_key=?", key);
            } else {
                jdbc.update("""
                        INSERT INTO deployment_setting(option_key, option_value) VALUES(?, ?)
                        ON CONFLICT(option_key) DO UPDATE SET option_value=excluded.option_value
                        """, key, value);
            }
        });
        return view(hostAccess, detectedHostPort);
    }

    private static boolean editable(DeploymentOption option, boolean external, boolean hostAccess) {
        return !option.launcher() && !external && (!option.hostAccess() || hostAccess);
    }

    private static String safeUrl(String value) {
        try {
            URI uri = URI.create(value);
            return uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && !value.contains("@") ? value : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static DomainException bad(String message) {
        return new DomainException(DomainException.ErrorKind.BAD_REQUEST, message);
    }
}
