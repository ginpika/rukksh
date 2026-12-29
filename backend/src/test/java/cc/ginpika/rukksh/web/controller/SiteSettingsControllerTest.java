package cc.ginpika.rukksh.web.controller;

import static org.junit.jupiter.api.Assertions.*;

import cc.ginpika.rukksh.config.Branding;
import cc.ginpika.rukksh.config.DesktopProps;
import cc.ginpika.rukksh.config.SiteSettingsService;
import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.config.store.SiteSettingsStore;
import cc.ginpika.rukksh.web.desktop.DesktopTokenFilter;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

class SiteSettingsControllerTest {

    private SingleConnectionDataSource dataSource;
    private SiteSettingsService service;
    private SsoProps sso;
    private SiteSettingsController controller;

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
        sso = new SsoProps();
        controller = new SiteSettingsController(service, sso);
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    @Test
    void publicEndpointsServeManifestAndIconFallbackThenCustomPng() throws Exception {
        ResponseEntity<?> fallback = controller.getIcon(192, null);
        assertEquals(HttpStatus.FOUND, fallback.getStatusCode());
        assertEquals("/icon-192x192.png", fallback.getHeaders().getLocation().toString());

        MockHttpServletRequest req = new MockHttpServletRequest();
        SiteSettingsService.SiteView named = controller
                .updateSite(new SiteSettingsController.UpdateSiteRequest("星港工作台"), req)
                .getBody();
        assertNotNull(named);
        assertEquals("星港工作台", named.name());

        MockMultipartFile file = new MockMultipartFile("file", "logo.png", "image/png", samplePng());
        SiteSettingsService.SiteView withIcon = controller.uploadIcon(file, req).getBody();
        assertNotNull(withIcon);
        assertTrue(withIcon.customIcon());

        ResponseEntity<byte[]> png = controller.getIcon(192, withIcon.iconVersion());
        assertEquals(HttpStatus.OK, png.getStatusCode());
        assertEquals(MediaType.IMAGE_PNG, png.getHeaders().getContentType());
        assertTrue(png.getHeaders().getCacheControl().contains("immutable"));
        assertNotNull(png.getBody());
        assertTrue(png.getBody().length > 0);

        ResponseEntity<?> manifest = controller.getManifest();
        assertEquals(HttpStatus.OK, manifest.getStatusCode());
        assertEquals("application/manifest+json;charset=UTF-8",
                manifest.getHeaders().getContentType().toString());

        SiteSettingsService.SiteView reset = controller.resetIcon(req).getBody();
        assertNotNull(reset);
        assertFalse(reset.customIcon());

        var instance = controller.getInstanceInfo().getBody();
        assertNotNull(instance);
        assertEquals("service", instance.mode());
        assertTrue(instance.label().startsWith("Service · "));
    }

    @Test
    void ssoEnabledBlocksNonAdminFromMutatingSiteSettings() {
        sso.setServerUrl("https://sso.example.test");
        MockHttpServletRequest regular = new MockHttpServletRequest();
        regular.setAttribute(SsoInterceptor.ATTR, new SsoUser("u1", "guest", "Guest", "", "user", ""));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.updateSite(new SiteSettingsController.UpdateSiteRequest("Nope"), regular));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());

        MockHttpServletRequest admin = new MockHttpServletRequest();
        admin.setAttribute(SsoInterceptor.ATTR, new SsoUser("u0", "owner", "Owner", "", "admin", ""));
        SiteSettingsService.SiteView saved = controller
                .updateSite(new SiteSettingsController.UpdateSiteRequest("私有实例"), admin)
                .getBody();
        assertNotNull(saved);
        assertEquals("私有实例", saved.name());
    }

    @Test
    void desktopTokenFilterAllowsPublicSiteReadsOnlyAndBlocksWritesAndTraversal() throws Exception {
        DesktopProps desktop = new DesktopProps();
        desktop.setEnabled(true);
        desktop.setLocalToken("secret-local-token");
        DesktopTokenFilter filter = new DesktopTokenFilter(desktop);

        for (String allowed : new String[]{
                "/api/site",
                "/api/site/manifest.webmanifest",
                "/api/site/icon/192",
                "/api/site/icon/maskable/512"}) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", allowed);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(200, res.getStatus(), "Expected GET " + allowed + " to pass");
        }

        for (String[] blocked : new String[][]{
                {"PUT", "/api/settings/site"},
                {"POST", "/api/settings/site/icon"},
                {"DELETE", "/api/site"},
                {"GET", "/api/site/icon/../settings"},
                {"GET", "/api/site/icon/192;x=1"},
        }) {
            MockHttpServletRequest req = new MockHttpServletRequest(blocked[0], blocked[1]);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(401, res.getStatus(), "Expected " + blocked[0] + " " + blocked[1] + " to be blocked");
        }
    }

    private static byte[] samplePng() throws Exception {
        BufferedImage img = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(16, 185, 129));
            g.fillRect(16, 16, 96, 96);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
