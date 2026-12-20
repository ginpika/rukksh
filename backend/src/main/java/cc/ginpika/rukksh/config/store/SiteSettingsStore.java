package cc.ginpika.rukksh.config.store;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 实例站点设置持久化（单行 id=1）：自定义站点命名与归一化 PNG 图标。
 */
@Repository
@org.springframework.context.annotation.DependsOn("schemaColumnPatches")
public class SiteSettingsStore {

    public record SiteMetaRow(String siteName, String iconVersion, long updatedAt) {
    }

    public record SiteIconRow(byte[] icon192, byte[] icon512, String iconVersion) {
    }

    private final JdbcTemplate jdbc;

    public SiteSettingsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SiteMetaRow> meta() {
        return jdbc.query(
                        "SELECT site_name, icon_version, updated_at FROM site_setting WHERE id = 1",
                        (rs, n) -> new SiteMetaRow(
                                rs.getString("site_name"),
                                rs.getString("icon_version"),
                                rs.getLong("updated_at")))
                .stream()
                .findFirst();
    }

    public Optional<SiteIconRow> icon() {
        return jdbc.query(
                        "SELECT icon_192, icon_512, icon_version FROM site_setting WHERE id = 1",
                        (rs, n) -> new SiteIconRow(
                                rs.getBytes("icon_192"),
                                rs.getBytes("icon_512"),
                                rs.getString("icon_version")))
                .stream()
                .findFirst();
    }

    public void saveName(String siteName) {
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO site_setting(id, site_name, updated_at) VALUES(1, ?, ?) "
                        + "ON CONFLICT(id) DO UPDATE SET site_name = excluded.site_name, "
                        + "updated_at = excluded.updated_at",
                siteName, now);
    }

    public void saveIcon(byte[] icon192, byte[] icon512, String iconVersion) {
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO site_setting(id, icon_192, icon_512, icon_version, updated_at) "
                        + "VALUES(1, ?, ?, ?, ?) "
                        + "ON CONFLICT(id) DO UPDATE SET icon_192 = excluded.icon_192, "
                        + "icon_512 = excluded.icon_512, icon_version = excluded.icon_version, "
                        + "updated_at = excluded.updated_at",
                icon192, icon512, iconVersion, now);
    }

    public void clearIcon() {
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO site_setting(id, icon_192, icon_512, icon_version, updated_at) "
                        + "VALUES(1, NULL, NULL, NULL, ?) "
                        + "ON CONFLICT(id) DO UPDATE SET icon_192 = NULL, icon_512 = NULL, "
                        + "icon_version = NULL, updated_at = excluded.updated_at",
                now);
    }
}
