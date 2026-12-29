package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.config.DesktopProps;
import cc.ginpika.rukksh.config.InstanceEnvironment;
import cc.ginpika.rukksh.config.SiteSettingsService;
import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * 实例站点设置与 PWA 清单/图标控制器。
 *
 * <ul>
 *   <li>公开只读端点（{@code GET /api/site}、{@code /api/site/manifest.webmanifest}、{@code /manifest.webmanifest}、
 *       {@code /api/site/icon/{size}}）：供浏览器标签、favicon 与 PWA 安装流程读取站点品牌元数据；</li>
 *   <li>管理写入端点（{@code /api/settings/site/**}）：受 SSO / 桌面本机令牌保护，SSO 开启时仅管理员可写。</li>
 * </ul>
 */
@RestController
public class SiteSettingsController {

    private static final MediaType MANIFEST_MEDIA_TYPE = MediaType.parseMediaType("application/manifest+json;charset=UTF-8");

    private final SiteSettingsService service;
    private final SsoProps sso;
    private final InstanceEnvironment instanceEnvironment;

    public SiteSettingsController(SiteSettingsService service, SsoProps sso) {
        this(service, sso, new InstanceEnvironment(new DesktopProps()));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SiteSettingsController(SiteSettingsService service, SsoProps sso,
                                  InstanceEnvironment instanceEnvironment) {
        this.service = service;
        this.sso = sso;
        this.instanceEnvironment = instanceEnvironment;
    }

    public record UpdateSiteRequest(String name) {
    }

    @GetMapping("/api/site")
    public ResponseEntity<SiteSettingsService.SiteView> getSite() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .body(service.view());
    }

    @GetMapping({"/api/site/manifest.webmanifest", "/manifest.webmanifest"})
    public ResponseEntity<Map<String, Object>> getManifest() {
        return ResponseEntity.ok()
                .contentType(MANIFEST_MEDIA_TYPE)
                .cacheControl(CacheControl.noCache())
                .body(service.manifest());
    }

    @GetMapping("/api/site/icon/{size}")
    public ResponseEntity<byte[]> getIcon(@PathVariable int size,
                                          @RequestParam(value = "v", required = false) String version) {
        return iconResponse(service.icon(size), size, version, "", service.defaultStaticIconPath(size));
    }

    @GetMapping("/api/site/icon/maskable/{size}")
    public ResponseEntity<byte[]> getMaskableIcon(@PathVariable int size,
                                                  @RequestParam(value = "v", required = false) String version) {
        return iconResponse(service.maskableIcon(size), size, version, "maskable-",
                service.defaultStaticMaskableIconPath(size));
    }

    private ResponseEntity<byte[]> iconResponse(Optional<SiteSettingsService.SiteIcon> icon,
                                                int size,
                                                String version,
                                                String etagPrefix,
                                                String fallbackPath) {
        if (icon.isEmpty()) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(fallbackPath))
                    .cacheControl(CacheControl.noCache())
                    .build();
        }
        SiteSettingsService.SiteIcon resolved = icon.get();
        boolean immutable = version != null && version.equals(resolved.version());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        headers.set("X-Content-Type-Options", "nosniff");
        headers.setETag("\"" + etagPrefix + resolved.version() + "-" + size + "\"");
        headers.setCacheControl(immutable
                ? "public, max-age=31536000, immutable"
                : "no-cache");
        return new ResponseEntity<>(resolved.bytes(), headers, HttpStatus.OK);
    }

    @GetMapping("/api/settings/site/instance")
    public ResponseEntity<InstanceEnvironment.InstanceInfo> getInstanceInfo() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(instanceEnvironment.current());
    }

    @PutMapping("/api/settings/site")
    public ResponseEntity<SiteSettingsService.SiteView> updateSite(
            @RequestBody(required = false) UpdateSiteRequest request,
            HttpServletRequest http) {
        requireAdmin(http);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.saveName(request == null ? null : request.name()));
    }

    @PostMapping(value = "/api/settings/site/icon", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<SiteSettingsService.SiteView> uploadIcon(
            @RequestPart("file") MultipartFile file,
            HttpServletRequest http) throws IOException {
        requireAdmin(http);
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请上传有效的图标文件");
        }
        if (file.getSize() > SiteSettingsService.MAX_ICON_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "图标文件不能超过 4MB");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.saveIcon(file.getBytes()));
    }

    @DeleteMapping("/api/settings/site/icon")
    public ResponseEntity<SiteSettingsService.SiteView> resetIcon(HttpServletRequest http) {
        requireAdmin(http);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.resetIcon());
    }

    private void requireAdmin(HttpServletRequest request) {
        if (!sso.isEnabled()) {
            return;
        }
        if (request.getAttribute(SsoInterceptor.ATTR) instanceof SsoUser user
                && ("admin".equalsIgnoreCase(user.getRole())
                || sso.getAdminUsernames().contains(user.getUsername()))) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
    }
}
