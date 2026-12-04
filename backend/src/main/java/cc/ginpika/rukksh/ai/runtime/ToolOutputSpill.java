package cc.ginpika.rukksh.ai.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 统一超长工具输出落盘保护（从 Coding 工具输出治理反哺到主线共享运行时）。
 *
 * <p>当工具单次返回超过字符上限时，避免直接把数 MB 文本塞进 {@code messages} 或 SQLite
 * {@code chat_message.tool_rounds}（引发上下文膨胀、SQLite 膨大与 OOM），而是：
 * <ol>
 *   <li>将完整原文异步/同步安全落盘至临时 spill 目录；</li>
 *   <li>保留清晰的首尾预览 + 原文长度 + 落盘文件路径指针，既不丢证据又严格封顶上下文体积。</li>
 * </ol>
 */
public final class ToolOutputSpill {

    private static final Logger log = LoggerFactory.getLogger(ToolOutputSpill.class);
    private static final Path DEFAULT_SPILL_DIR = Path.of(
            System.getProperty("java.io.tmpdir", "/tmp"), "rukksh-tool-spills");
    private static final long RETENTION_MS = 7L * 24 * 60 * 60 * 1000;
    private static volatile long lastCleanupMs;

    private ToolOutputSpill() {
    }

    /**
     * 若 {@code text} 长度超出 {@code maxChars}，将全文落盘并返回首尾预览 + 落盘指针；
     * 若未超出则原样返回。
     */
    public static String guard(String text, int maxChars, String toolName) {
        return guard(text, maxChars, toolName, DEFAULT_SPILL_DIR);
    }

    public static String guard(String text, int maxChars, String toolName, Path spillDir) {
        if (text == null || maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        Path spilled = spill(text, toolName, spillDir == null ? DEFAULT_SPILL_DIR : spillDir);
        int headChars = Math.max(256, (int) (maxChars * 0.65));
        int tailChars = Math.max(128, maxChars - headChars - 240);
        if (headChars + tailChars >= text.length()) {
            return ContextWindowManager.clipToolOutput(text, maxChars);
        }
        String head = text.substring(0, headChars);
        String tail = text.substring(text.length() - tailChars);
        int omitted = text.length() - headChars - tailChars;
        String location = spilled == null
                ? "（落盘失败，已仅保留首尾片段）"
                : "完整输出已落盘至：" + spilled.toAbsolutePath() + "（如需核对细节可按范围读取）";
        return head
                + "\n\n... [工具输出过长，共 " + text.length() + " 字符，已省略中间 " + omitted
                + " 字符；" + location + "] ...\n\n"
                + tail;
    }

    private static Path spill(String text, String toolName, Path dir) {
        try {
            Files.createDirectories(dir);
            maybeCleanup(dir);
            String safeName = (toolName == null || toolName.isBlank() ? "tool" : toolName)
                    .replaceAll("[^a-zA-Z0-9_-]", "_");
            String file = safeName + "-" + Instant.now().toEpochMilli() + "-"
                    + UUID.randomUUID().toString().substring(0, 8) + ".txt";
            Path path = dir.resolve(file);
            Files.writeString(path, text, StandardCharsets.UTF_8);
            return path;
        } catch (IOException e) {
            log.warn("工具超长输出落盘失败：tool={} chars={} err={}", toolName, text.length(), e.getMessage());
            return null;
        }
    }

    private static void maybeCleanup(Path dir) {
        long now = System.currentTimeMillis();
        if (now - lastCleanupMs < 60 * 60 * 1000L) {
            return;
        }
        lastCleanupMs = now;
        try (var stream = Files.list(dir)) {
            long cutoff = now - RETENTION_MS;
            stream.filter(Files::isRegularFile).forEach(p -> {
                try {
                    if (Files.getLastModifiedTime(p).toMillis() < cutoff) {
                        Files.deleteIfExists(p);
                    }
                } catch (IOException ignored) {
                    // best-effort cleanup
                }
            });
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }
}
