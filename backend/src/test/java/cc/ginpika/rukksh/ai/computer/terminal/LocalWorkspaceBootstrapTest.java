package cc.ginpika.rukksh.ai.computer.terminal;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.ai.computer.terminal.exec.LocalExecTarget;
import cc.ginpika.rukksh.ai.computer.terminal.store.TerminalStore;
import cc.ginpika.rukksh.config.DesktopProps;
import cc.ginpika.rukksh.config.SsoProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.env.MockEnvironment;

class LocalWorkspaceBootstrapTest {

    @TempDir
    Path tempDir;

    private SingleConnectionDataSource dataSource;
    private TerminalStore store;
    private DesktopProps desktop;
    private LocalExecTarget localTarget;
    private LocalWorkspaceBootstrap bootstrap;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE term_target (
                  id TEXT PRIMARY KEY,
                  name TEXT NOT NULL UNIQUE,
                  kind TEXT NOT NULL,
                  enabled INTEGER NOT NULL,
                  workdir TEXT,
                  timeout_ms INTEGER,
                  max_output INTEGER,
                  allow_patterns TEXT,
                  deny_patterns TEXT,
                  docker_host TEXT,
                  image TEXT,
                  container TEXT,
                  ssh_host TEXT,
                  ssh_port INTEGER,
                  ssh_user TEXT,
                  ssh_auth TEXT,
                  ssh_password TEXT,
                  ssh_private_key TEXT,
                  ssh_passphrase TEXT,
                  host_key_check TEXT,
                  note TEXT,
                  host_workdir TEXT,
                  write_paths TEXT,
                  created_at INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL
                )
                """);
        store = new TerminalStore(jdbc);
        desktop = new DesktopProps();
        desktop.setEnabled(true);
        desktop.setLocalToken("tok-123");

        Path dbPath = tempDir.resolve("app-data").resolve("rukksh.db");
        MockEnvironment env = new MockEnvironment()
                .withProperty("server.address", "127.0.0.1")
                .withProperty("spring.datasource.url", "jdbc:sqlite:" + dbPath);
        localTarget = new LocalExecTarget(desktop, new SsoProps(), env, new ObjectMapper());
        bootstrap = new LocalWorkspaceBootstrap(desktop, store, localTarget, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    @Test
    void skipsWhenNotDesktopOrNotMac() {
        Path docs = tempDir.resolve("Documents").resolve("Rukksh");
        desktop.setEnabled(false);
        assertEquals(LocalWorkspaceBootstrap.Outcome.SKIPPED_NOT_DESKTOP, bootstrap.bootstrap(docs, true));
        assertFalse(Files.exists(docs));

        desktop.setEnabled(true);
        assertEquals(LocalWorkspaceBootstrap.Outcome.SKIPPED_NOT_MAC, bootstrap.bootstrap(docs, false));
        assertFalse(Files.exists(docs));
        assertTrue(store.targets().isEmpty());
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void createsLocalWorkspacePreservesExistingFilesAndIsIdempotent() throws Exception {
        Path docs = tempDir.resolve("Documents").resolve("Rukksh");
        Files.createDirectories(docs);
        Path sentinel = docs.resolve("keep.txt");
        Files.writeString(sentinel, "hello");

        assertEquals(LocalWorkspaceBootstrap.Outcome.CREATED, bootstrap.bootstrap(docs, true));
        TerminalStore.TargetRow row = store.targetByName("local").orElseThrow();
        assertEquals(LocalExecTarget.KIND, row.kind());
        assertTrue(row.enabled());
        Path real = docs.toRealPath();
        assertEquals(real.toString(), row.workdir());
        assertEquals(List.of(real.toString()), new ObjectMapper().readValue(row.writePaths(), List.class));
        assertEquals("hello", Files.readString(sentinel));
        assertEquals(List.of(sentinel), Files.list(docs).toList(), "probe file must be cleaned up");

        // Second run must be a no-op.
        assertEquals(LocalWorkspaceBootstrap.Outcome.ALREADY_EXISTS, bootstrap.bootstrap(docs, true));
        assertEquals(1, store.targets().size());
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void neverOverwritesExistingNamedOrSamePathLocalWorkspace() throws Exception {
        Path customDir = tempDir.resolve("custom");
        Files.createDirectories(customDir);
        store.save(new TerminalStore.TargetRow(
                null, "local", LocalExecTarget.KIND, false, customDir.toRealPath().toString(),
                null, null, "[]", "[]", null, null, null, null, null, null, null, null, null,
                null, null, "user note", null, "[]", 0L, 0L));

        Path docs = tempDir.resolve("Documents").resolve("Rukksh");
        assertEquals(LocalWorkspaceBootstrap.Outcome.ALREADY_EXISTS, bootstrap.bootstrap(docs, true));
        TerminalStore.TargetRow kept = store.targetByName("local").orElseThrow();
        assertEquals("user note", kept.note());
        assertFalse(kept.enabled());
        assertFalse(Files.exists(docs));
    }
}
