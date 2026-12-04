package cc.ginpika.rukksh.config;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cc.ginpika.rukksh.persistence.migration.GraphDatabaseInitialization;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.sqlite.SQLiteConfig.TransactionMode;
import org.sqlite.SQLiteConnection;

class SqliteDataSourceTest {
    @Test
    void appliesPragmasToEachPhysicalConnectionWhenOpeningAnExistingDatabase(@TempDir Path directory)
            throws SQLException {
        Path database = directory.resolve("existing.db");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE deployment_setting (option_key TEXT PRIMARY KEY, option_value TEXT NOT NULL)");
            assertEquals("delete", pragma(connection, "journal_mode"));
        }

        try (var context = new SpringApplicationBuilder(SqliteConfiguration.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .run("--spring.config.location=classpath:/application.yaml", "--RUKKSH_DB_PATH=" + database,
                        "--logging.file.name=", "--logging.file.path=")) {
            assertTrue(context.getEnvironment().getPropertySources().contains(DeploymentSettingsBootstrap.SOURCE));
            var pool = context.getBean(HikariDataSource.class);
            assertEquals(4, pool.getMaximumPoolSize());
            try (var first = pool.getConnection();
                    var second = pool.getConnection();
                    var third = pool.getConnection();
                    var fourth = pool.getConnection()) {
                assertPragmas(first);
                assertPragmas(second);
                assertPragmas(third);
                assertPragmas(fourth);

                var evicted = first.unwrap(SQLiteConnection.class);
                pool.evictConnection(first);
                try (var replacement = pool.getConnection()) {
                    assertNotSame(evicted, replacement.unwrap(SQLiteConnection.class));
                    assertPragmas(replacement);
                }
            }
        }
    }

    private static void assertPragmas(Connection connection) {
        assertAll(
                () -> assertEquals("wal", pragma(connection, "journal_mode"), "journal_mode"),
                () -> assertEquals("1", pragma(connection, "synchronous"), "synchronous"),
                () -> assertEquals("15000", pragma(connection, "busy_timeout"), "busy_timeout"),
                () -> assertEquals("1", pragma(connection, "foreign_keys"), "foreign_keys"),
                () -> assertEquals("2", pragma(connection, "temp_store"), "temp_store"),
                () -> assertEquals("-32000", pragma(connection, "cache_size"), "cache_size"),
                () -> assertEquals(TransactionMode.IMMEDIATE,
                        connection.unwrap(SQLiteConnection.class).getConnectionConfig().getTransactionMode()));
    }

    private static String pragma(Connection connection, String name) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery("PRAGMA " + name)) {
            assertTrue(result.next(), name);
            return result.getString(1);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, SqlInitializationAutoConfiguration.class})
    @Import(GraphDatabaseInitialization.class)
    static class SqliteConfiguration {}
}
