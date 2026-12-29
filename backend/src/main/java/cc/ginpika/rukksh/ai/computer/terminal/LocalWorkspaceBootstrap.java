package cc.ginpika.rukksh.ai.computer.terminal;

import cc.ginpika.rukksh.ai.computer.terminal.exec.LocalExecTarget;
import cc.ginpika.rukksh.ai.computer.terminal.exec.LocalSandbox;
import cc.ginpika.rukksh.ai.computer.terminal.store.TerminalStore;
import cc.ginpika.rukksh.config.DesktopProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * macOS 桌面端首次初始化本地工作空间：{@code local} → {@code ~/Documents/Rukksh}。
 *
 * <p>仅在桌面本机模式且 macOS 沙箱可用时执行；已有同名 {@code local} 或已指向该目录的本机工作空间一律保留，
 * 目录内既有文件原样保留。若系统拒绝文稿目录访问，只记录告警并提示前往系统设置授权，不阻断应用启动。
 */
@Component
public class LocalWorkspaceBootstrap {

    public static final String DEFAULT_NAME = "local";
    private static final String DEFAULT_NOTE = "桌面端默认本地工作空间（文稿/Rukksh）";
    private static final Logger log = LoggerFactory.getLogger(LocalWorkspaceBootstrap.class);

    public enum Outcome {
        CREATED,
        ALREADY_EXISTS,
        SKIPPED_NOT_DESKTOP,
        SKIPPED_NOT_MAC,
        SKIPPED_UNAVAILABLE,
        ACCESS_DENIED,
        VALIDATION_FAILED
    }

    private final DesktopProps desktop;
    private final TerminalStore store;
    private final LocalExecTarget localTarget;
    private final ObjectMapper json;

    public LocalWorkspaceBootstrap(DesktopProps desktop, TerminalStore store,
                                   LocalExecTarget localTarget, ObjectMapper json) {
        this.desktop = desktop;
        this.store = store;
        this.localTarget = localTarget;
        this.json = json;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        String home = System.getProperty("user.home", "");
        boolean isMac = System.getProperty("os.name", "").startsWith("Mac");
        if (home.isBlank()) {
            return;
        }
        bootstrap(Path.of(home, "Documents", "Rukksh"), isMac);
    }

    Outcome bootstrap(Path targetDir, boolean isMac) {
        if (!desktop.isEnabled()) {
            return Outcome.SKIPPED_NOT_DESKTOP;
        }
        if (!isMac) {
            return Outcome.SKIPPED_NOT_MAC;
        }
        if (!localTarget.available()) {
            log.warn("跳过默认本地工作空间初始化：{}", localTarget.unavailableReason());
            return Outcome.SKIPPED_UNAVAILABLE;
        }
        if (hasExistingLocalWorkspace(targetDir)) {
            return Outcome.ALREADY_EXISTS;
        }

        Path real;
        try {
            Files.createDirectories(targetDir);
            real = LocalSandbox.resolveDirectory(targetDir.toString());
            if (hasExistingTargetAt(real.toString())) {
                return Outcome.ALREADY_EXISTS;
            }
            verifyReadWrite(real);
        } catch (IOException | SecurityException | IllegalArgumentException error) {
            log.warn("无法读写默认本地工作空间 {}（请前往「系统设置 → 隐私与安全性 → 文件与文件夹」授权 Rukksh 后重启）：{}",
                    targetDir, error.getMessage());
            return Outcome.ACCESS_DENIED;
        }

        List<String> writes;
        try {
            writes = LocalSandbox.validateWritePaths(List.of(real.toString()));
            localTarget.validateConfiguration(real, writes);
        } catch (IllegalArgumentException | IllegalStateException error) {
            log.warn("默认本地工作空间 {} 未通过沙箱校验：{}", real, error.getMessage());
            return Outcome.VALIDATION_FAILED;
        }

        String writePathsJson;
        try {
            writePathsJson = json.writeValueAsString(writes);
        } catch (IOException error) {
            log.warn("无法序列化默认本地工作空间写入白名单：{}", error.getMessage());
            return Outcome.VALIDATION_FAILED;
        }

        store.save(new TerminalStore.TargetRow(
                null,
                DEFAULT_NAME,
                LocalExecTarget.KIND,
                true,
                real.toString(),
                null,
                null,
                "[]",
                "[]",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                DEFAULT_NOTE,
                null,
                writePathsJson,
                0L,
                0L));
        log.info("已自动初始化本地工作空间 {}：{}", DEFAULT_NAME, real);
        return Outcome.CREATED;
    }

    private boolean hasExistingLocalWorkspace(Path targetDir) {
        if (store.targetByName(DEFAULT_NAME).isPresent()) {
            return true;
        }
        return hasExistingTargetAt(targetDir.toString());
    }

    private boolean hasExistingTargetAt(String workdir) {
        return store.targets().stream()
                .anyMatch(row -> LocalExecTarget.KIND.equals(row.kind()) && workdir.equals(row.workdir()));
    }

    private static void verifyReadWrite(Path dir) throws IOException {
        try (var entries = Files.list(dir)) {
            entries.findFirst();
        }
        Path probe = dir.resolve(".rukksh-access-probe-" + UUID.randomUUID());
        try {
            Files.writeString(probe, "ok", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } finally {
            Files.deleteIfExists(probe);
        }
    }
}
