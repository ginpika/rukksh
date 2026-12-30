package cc.ginpika.rukksh.config;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.config.store.SiteSettingsStore;
import cc.ginpika.rukksh.shared.error.DomainException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class SiteSettingsTest {

    private SingleConnectionDataSource dataSource;
    private SiteSettingsService service;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE site_setting (
                  id INTEGER PRIMARY KEY CHECK (id = 1),
                  site_name TEXT,
                  icon_192 BLOB,
                  icon_512 BLOB,
                  icon_version TEXT,
                  updated_at INTEGER NOT NULL
                )
                """);
        service = new SiteSettingsService(new Branding(), new SiteSettingsStore(jdbc));
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    @Test
    void defaultsFallBackToBrandingAndStaticIcons() {
        SiteSettingsService.SiteView view = service.view();
        assertEquals("Rukksh", view.name());
        assertNull(view.customName());
        assertEquals("Rukksh", view.defaultName());
        assertFalse(view.customIcon());
        assertNull(view.iconVersion());
        assertEquals("/icon-192x192.png", view.iconUrl());
        assertEquals("/icon-512x512.png", view.icon512Url());

        Map<String, Object> manifest = service.manifest();
        assertEquals("Rukksh", manifest.get("name"));
        assertEquals("Rukksh", manifest.get("description"));
        assertEquals("/", manifest.get("start_url"));
        assertEquals("/", manifest.get("scope"));
        assertEquals("standalone", manifest.get("display"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> icons = (List<Map<String, Object>>) manifest.get("icons");
        assertEquals(4, icons.size());
        assertEquals("/icon-192x192.png", icons.get(0).get("src"));
        assertEquals("192x192", icons.get(0).get("sizes"));
        assertEquals("any", icons.get(0).get("purpose"));
        assertEquals("/icon-512x512.png", icons.get(1).get("src"));
        assertEquals("512x512", icons.get(1).get("sizes"));
        assertEquals("any", icons.get(1).get("purpose"));
        assertEquals("/icon-maskable-192x192.png", icons.get(2).get("src"));
        assertEquals("maskable", icons.get(2).get("purpose"));
        assertEquals("/icon-maskable-512x512.png", icons.get(3).get("src"));
        assertEquals("maskable", icons.get(3).get("purpose"));
    }

    @Test
    void saveAndResetSiteNameSanitizesAndValidatesLength() {
        SiteSettingsService.SiteView updated = service.saveName("  我的\n星港\t实例  ");
        assertEquals("我的星港实例", updated.name());
        assertEquals("我的星港实例", updated.customName());
        assertEquals("我的星港实例", service.manifest().get("name"));
        assertEquals("我的星港实例", service.manifest().get("description"));

        SiteSettingsService.SiteView cleared = service.saveName("   ");
        assertEquals("Rukksh", cleared.name());
        assertNull(cleared.customName());

        String tooLong = "a".repeat(SiteSettingsService.MAX_NAME_LENGTH + 1);
        assertThrows(DomainException.class, () -> service.saveName(tooLong));
    }

    @Test
    void uploadIconNormalizesToSquarePngSizesAndUpdatesManifest() throws Exception {
        byte[] sample = createSamplePng(320, 200, new Color(34, 139, 230, 200));
        SiteSettingsService.SiteView saved = service.saveIcon(sample);

        assertTrue(saved.customIcon());
        assertNotNull(saved.iconVersion());
        assertEquals(12, saved.iconVersion().length());
        assertEquals("/api/site/icon/192?v=" + saved.iconVersion(), saved.iconUrl());
        assertEquals("/api/site/icon/512?v=" + saved.iconVersion(), saved.icon512Url());

        SiteSettingsService.SiteIcon icon192 = service.icon(192).orElseThrow();
        BufferedImage img192 = ImageIO.read(new ByteArrayInputStream(icon192.bytes()));
        assertEquals(192, img192.getWidth());
        assertEquals(192, img192.getHeight());
        assertTrue(img192.getColorModel().hasAlpha());

        SiteSettingsService.SiteIcon icon512 = service.icon(512).orElseThrow();
        BufferedImage img512 = ImageIO.read(new ByteArrayInputStream(icon512.bytes()));
        assertEquals(512, img512.getWidth());
        assertEquals(512, img512.getHeight());

        SiteSettingsService.SiteIcon icon180 = service.icon(180).orElseThrow();
        BufferedImage img180 = ImageIO.read(new ByteArrayInputStream(icon180.bytes()));
        assertEquals(180, img180.getWidth());
        assertEquals(180, img180.getHeight());

        SiteSettingsService.SiteIcon maskable192 = service.maskableIcon(192).orElseThrow();
        BufferedImage imgMaskable = ImageIO.read(new ByteArrayInputStream(maskable192.bytes()));
        assertEquals(192, imgMaskable.getWidth());
        assertEquals(192, imgMaskable.getHeight());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> icons = (List<Map<String, Object>>) service.manifest().get("icons");
        assertEquals(4, icons.size());
        assertEquals("/api/site/icon/192?v=" + saved.iconVersion(), icons.get(0).get("src"));
        assertEquals("/api/site/icon/512?v=" + saved.iconVersion(), icons.get(1).get("src"));
        assertEquals("/api/site/icon/maskable/192?v=" + saved.iconVersion(), icons.get(2).get("src"));
        assertEquals("/api/site/icon/maskable/512?v=" + saved.iconVersion(), icons.get(3).get("src"));

        SiteSettingsService.SiteView reset = service.resetIcon();
        assertFalse(reset.customIcon());
        assertNull(reset.iconVersion());
        assertTrue(service.icon(192).isEmpty());
    }

    @Test
    void rejectsInvalidIconPayloadAndUnsupportedSizes() {
        assertThrows(DomainException.class, () -> service.saveIcon(new byte[0]));
        assertThrows(DomainException.class, () -> service.saveIcon("not-an-image".getBytes()));
        assertThrows(DomainException.class, () -> service.icon(999));
    }

    static byte[] createSamplePng(int width, int height, Color fill) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(fill);
            g.fillOval(width / 8, height / 8, width * 3 / 4, height * 3 / 4);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
