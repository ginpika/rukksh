package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.config.DeploymentSettings;
import cc.ginpika.rukksh.config.DesktopProps;
import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/settings/deployment")
public class DeploymentSettingsController {
    private final DeploymentSettings settings;
    private final SsoProps sso;
    private final DesktopProps desktop;

    public DeploymentSettingsController(DeploymentSettings settings, SsoProps sso, DesktopProps desktop) {
        this.settings = settings;
        this.sso = sso;
        this.desktop = desktop;
    }

    @GetMapping
    public List<DeploymentSettings.Field> get(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return settings.view(hostAccess(request), Integer.toString(request.getServerPort()));
    }

    @PutMapping
    public List<DeploymentSettings.Field> save(@RequestBody Map<String, String> changes,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return settings.update(changes, hostAccess(request), Integer.toString(request.getServerPort()));
    }

    private boolean hostAccess(HttpServletRequest request) {
        if (sso.isEnabled()) {
            if (request.getAttribute(SsoInterceptor.ATTR) instanceof SsoUser user
                    && ("admin".equalsIgnoreCase(user.getRole()) || sso.getAdminUsernames().contains(user.getUsername()))) {
                return true;
            }
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        // Desktop API requests already passed the local token filter. Do not trust forwarded IP headers.
        if (desktop.isEnabled() && !desktop.getLocalToken().isBlank()) return true;
        try {
            return InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress();
        } catch (UnknownHostException invalid) {
            return false;
        }
    }
}
