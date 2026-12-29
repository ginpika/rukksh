package cc.ginpika.rukksh.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * 实例运行环境检测：区分 {@code service} 与 {@code desktop} 并读取实例所在宿主机系统及版本。
 */
@Component
public class InstanceEnvironment {

    public record InstanceInfo(String mode, String os, String osVersion, String label) {
    }

    private final DesktopProps desktop;
    private volatile OsSpec cachedOs;

    record OsSpec(String os, String version) {
    }

    public InstanceEnvironment(DesktopProps desktop) {
        this.desktop = desktop;
    }

    public InstanceInfo current() {
        String mode = desktop.isEnabled() ? "desktop" : "service";
        OsSpec spec = cachedOs;
        if (spec == null) {
            spec = detectHostOs();
            cachedOs = spec;
        }
        return format(mode, spec.os(), spec.version());
    }

    static InstanceInfo format(String mode, String os, String osVersion) {
        String cleanMode = "desktop".equals(mode) ? "desktop" : "service";
        String modeLabel = "desktop".equals(cleanMode) ? "Desktop" : "Service";
        String cleanOs = os == null || os.isBlank() ? "Unknown" : os.trim();
        String cleanVersion = osVersion == null ? "" : osVersion.trim();
        String label = cleanVersion.isEmpty()
                ? modeLabel + " · " + cleanOs
                : modeLabel + " · " + cleanOs + " " + cleanVersion;
        return new InstanceInfo(cleanMode, cleanOs, cleanVersion, label);
    }

    static OsSpec parseOsRelease(String content) {
        if (content == null || content.isBlank()) {
            return new OsSpec("Linux", "");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = unquote(trimmed.substring(eq + 1).trim());
            values.put(key, value);
        }
        String name = values.getOrDefault("NAME", "").trim();
        String id = values.getOrDefault("ID", "").trim();
        String versionId = values.getOrDefault("VERSION_ID", "").trim();
        String pretty = values.getOrDefault("PRETTY_NAME", "").trim();

        // 优先输出简洁发行版名 + 主版本（如 Debian 12 / Ubuntu 24.04）。
        String shortName = simplifyDistroName(name, id);
        if (!shortName.isEmpty()) {
            return new OsSpec(shortName, versionId);
        }
        if (!pretty.isEmpty()) {
            String stripped = pretty.replaceAll("\\s*\\([^)]*\\)\\s*$", "").trim();
            return new OsSpec(stripped.isEmpty() ? pretty : stripped, "");
        }
        return new OsSpec("Linux", versionId);
    }

    private static String simplifyDistroName(String name, String id) {
        if (id.equalsIgnoreCase("debian") || name.startsWith("Debian")) {
            return "Debian";
        }
        if (id.equalsIgnoreCase("ubuntu") || name.startsWith("Ubuntu")) {
            return "Ubuntu";
        }
        if (id.equalsIgnoreCase("alpine") || name.startsWith("Alpine")) {
            return "Alpine";
        }
        if (id.equalsIgnoreCase("fedora") || name.startsWith("Fedora")) {
            return "Fedora";
        }
        if (id.equalsIgnoreCase("rocky") || name.startsWith("Rocky")) {
            return "Rocky Linux";
        }
        if (id.equalsIgnoreCase("centos") || name.startsWith("CentOS")) {
            return "CentOS";
        }
        if (id.equalsIgnoreCase("arch") || name.startsWith("Arch")) {
            return "Arch Linux";
        }
        return name.replace(" GNU/Linux", "").trim();
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    static OsSpec parseJavaOs(String osName, String osVersion) {
        String name = osName == null ? "" : osName.trim();
        String version = osVersion == null ? "" : osVersion.trim();
        if (name.startsWith("Mac")) {
            return new OsSpec("macOS", version);
        }
        if (name.startsWith("Windows")) {
            String rest = name.substring("Windows".length()).trim();
            return new OsSpec("Windows", rest.isEmpty() ? version : rest);
        }
        if (name.isEmpty()) {
            return new OsSpec("Unknown", "");
        }
        return new OsSpec(name, version);
    }

    private static OsSpec detectHostOs() {
        String osName = System.getProperty("os.name", "");
        if (osName.startsWith("Mac")) {
            String version = readSwVers();
            return new OsSpec("macOS", version.isBlank() ? System.getProperty("os.version", "") : version);
        }
        if (osName.equalsIgnoreCase("Linux")) {
            for (String candidate : new String[]{"/etc/os-release", "/usr/lib/os-release"}) {
                try {
                    Path path = Path.of(candidate);
                    if (Files.isReadable(path)) {
                        return parseOsRelease(Files.readString(path, StandardCharsets.UTF_8));
                    }
                } catch (IOException ignored) {
                    /* try next candidate */
                }
            }
            return new OsSpec("Linux", System.getProperty("os.version", ""));
        }
        return parseJavaOs(osName, System.getProperty("os.version", ""));
    }

    private static String readSwVers() {
        try {
            Process process = new ProcessBuilder("/usr/bin/sw_vers", "-productVersion")
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "";
            }
            if (process.exitValue() != 0) {
                return "";
            }
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException | InterruptedException error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return "";
        }
    }
}
