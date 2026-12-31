package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.config.SsoProps;
import cc.ginpika.rukksh.web.sso.DesktopSessions;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoService;
import cc.ginpika.rukksh.web.sso.SsoUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final SsoService ssoService;
    private final SsoProps ssoProps;

    public AuthController(SsoService ssoService, SsoProps ssoProps) {
        this.ssoService = ssoService;
        this.ssoProps = ssoProps;
    }

    /** 当前登录用户（拦截器已注入 / 401 处理）；未接入 hostid 时返回 dev 用户 */
    @GetMapping("/me")
    public SsoUser me(HttpServletRequest request) {
        return (SsoUser) request.getAttribute(SsoInterceptor.ATTR);
    }

    /** 保留旧客户端的元数据，桌面端通过 desktopLogin 探测浏览器授权协议。 */
    @GetMapping("/sso")
    public Map<String, Object> sso(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (!ssoService.isEnabled()) {
            return Map.of("enabled", false);
        }
        return Map.of("enabled", true, "serverUrl", ssoProps.getServerUrl(),
                "cookieName", ssoProps.getCookieName(), "desktopLogin", 1,
                "desktopCookie", ssoService.desktop().cookieName());
    }

    /** 退出桌面实例时保留系统浏览器的 HostID 登录态。 */
    @PostMapping("/logout")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        var desktop = ssoService.desktop();
        String id = DesktopSessions.cookie(request, desktop.cookieName());
        if (id != null) {
            desktop.logout(id);
        } else {
            ssoService.revoke(DesktopSessions.cookie(request, ssoProps.getCookieName()));
        }
        return Map.of("success", true);
    }
}
