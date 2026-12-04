package cc.ginpika.rukksh.ai.computer.browser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChromeBrowserTest {
    @Test
    void bundledChromiumWorksWithoutSystemChromeAndExplicitExecutableTakesPriority(@TempDir Path dir) throws Exception {
        Path bundled = Files.createFile(dir.resolve("chromium"));
        var discovered = new ChromeBrowser(new ObjectMapper(), "", false);
        var explicitPath = dir.resolve("browser-override");
        var configured = new ChromeBrowser(new ObjectMapper(), explicitPath.toString(), false);
        try {
            var bundledOptions = discovered.launchOptions(bundled);
            assertEquals("chromium", bundledOptions.channel);
            assertTrue(bundledOptions.headless);
            assertTrue(bundledOptions.chromiumSandbox);
            assertEquals("chrome", discovered.launchOptions(dir.resolve("missing")).channel);
            var configuredOptions = configured.launchOptions(bundled);
            assertEquals(explicitPath, configuredOptions.executablePath);
            assertNull(configuredOptions.channel);
        } finally {
            discovered.close();
            configured.close();
        }
    }
}
