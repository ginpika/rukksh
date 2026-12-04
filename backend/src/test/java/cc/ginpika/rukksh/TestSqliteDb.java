package cc.ginpika.rukksh;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/** Shared in-memory SQLite fixture initialized from production schema.sql. */
public final class TestSqliteDb {
    private TestSqliteDb() {}

    public static SingleConnectionDataSource dataSource() {
        SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        try {
            ScriptUtils.executeSqlScript(ds.getConnection(), new ClassPathResource("schema.sql"));
        } catch (Exception e) {
            throw new IllegalStateException("初始化测试 schema.sql 失败", e);
        }
        return ds;
    }

    public static JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource());
    }
}
