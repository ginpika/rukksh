package cc.ginpika.rukksh.web.sso;

import cc.ginpika.rukksh.config.DesktopProps;
import cc.ginpika.rukksh.config.SsoProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * SSO 认证拦截器。
 *
 * <ul>
 *   <li>未接入 hostid（server-url 空）→ 直通并注入本地用户（壳配过就用它，否则 dev）；</li>
 *   <li>页面/非 /api：未登录 302 → hostid /sso/login?redirect=当前地址；</li>
 *   <li>/api/**：未登录 401 + {error, loginUrl}（前端据此跳登录）。</li>
 *   <li>HostID 校验暂不可用：返回 503。</li>
 * </ul>
 */
@Component
public class SsoInterceptor implements HandlerInterceptor {

    public static final String ATTR = "ssoUser";
    public static final String DESKTOP_LOGIN_TOKEN = SsoInterceptor.class.getName() + ".browserToken";

    private static final Logger log = LoggerFactory.getLogger(SsoInterceptor.class);

    private final SsoProps props;
    private final DesktopProps desktopProps;
    private final SsoService ssoService;
    private final ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Value("${rukksh.public-base:}")
    private String publicBase = "";

    public SsoInterceptor(SsoProps props, DesktopProps desktopProps, SsoService ssoService,
                          ObjectMapper objectMapper) {
        this.props = props;
        this.desktopProps = desktopProps;
        this.ssoService = ssoService;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!ssoService.isEnabled()) {
            request.setAttribute(ATTR, localUser());
            return true;
        }

        var desktop = ssoService.desktop();
        String id = DesktopSessions.cookie(request, desktop.cookieName());
        // 授权页只接受浏览器的 HostID 登录，禁止桌面会话再签发新会话。
        String token = id == null || isDesktopLogin(request)
                ? DesktopSessions.cookie(request, props.getCookieName()) : desktop.resolve(id);
        if (token == null || token.isBlank()) {
            return unauthorized(request, response);
        }
        Optional<SsoUser> user;
        try {
            user = ssoService.session(token);
        } catch (IOException e) {
            log.warn("HostID session check unavailable ({})", e.getClass().getSimpleName());
            if (isDesktopLogin(request)) {
                return loginError(response, 503, "暂时无法验证 HostID 登录，请稍后从桌面端重试。");
            }
            return jsonError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    Map.of("error", "sso_unavailable"));
        }
        if (user.isEmpty()) {
            return unauthorized(request, response);
        }
        if (!props.isAllowedOwner(user.get().getUsername(), user.get().getRole())) {
            log.warn("SSO single-owner gate rejected non-owner user: {}", user.get().getUsername());
            if (isDesktopLogin(request)) {
                return loginError(response, 403, "当前账号无权访问此实例。请在浏览器切换到所有者账号后重新连接。");
            }
            return jsonError(response, HttpServletResponse.SC_FORBIDDEN,
                    Map.of("error", "owner_only", "message", "当前实例为单人私有部署，仅限所有者登录"));
        }
        if (isDesktopLogin(request)) request.setAttribute(DESKTOP_LOGIN_TOKEN, token);
        request.setAttribute(ATTR, user.get());
        return true;
    }

    /** 未接入 hostid 时注入的用户：壳配过用户名或头像就用它，否则回退 dev */
    private SsoUser localUser() {
        String name = desktopProps.getLocalUserName();
        String avatar = desktopProps.getLocalUserAvatar();
        boolean hasName = name != null && !name.isBlank();
        boolean hasAvatar = avatar != null && !avatar.isBlank();
        if (!hasName && !hasAvatar) {
            return SsoUser.dev();
        }
        return SsoUser.local(name, avatar);
    }

    private boolean unauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String target = redirectTarget(request);
        if (isDesktopLogin(request) && isHtmlRequest(request)) {
            if (!"GET".equals(request.getMethod()) || request.getParameter("returned") != null) {
                return loginError(response, 401, "实例未收到有效的 HostID 登录凭据。请检查共享 Cookie 域和实例公开地址后重新连接。");
            }
            target += (target.contains("?") ? "&" : "?") + "returned=1";
        }
        String loginUrl = ssoService.loginUrl(target);
        String uri = request.getRequestURI().substring(request.getContextPath().length());
        if (uri.startsWith("/api/") && !isDesktopLogin(request)) {
            return jsonError(response, HttpServletResponse.SC_UNAUTHORIZED,
                    Map.of("error", "unauthorized", "loginUrl", loginUrl));
        }
        if (isHtmlRequest(request)) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Referrer-Policy", "no-referrer");
            response.sendRedirect(loginUrl);
            return false;
        }
        return jsonError(response, HttpServletResponse.SC_UNAUTHORIZED,
                Map.of("error", "unauthorized", "loginUrl", loginUrl));
    }

    private static boolean loginError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setContentType("text/plain;charset=UTF-8");
        response.getWriter().write(message);
        return false;
    }

    private boolean jsonError(HttpServletResponse response, int status, Map<String, String> body)
            throws IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        objectMapper.writeValue(response.getWriter(), body);
        return false;
    }

    /**
     * 登录成功后的回跳目标：页面=当前 URL；API=来路页（Referer）或应用根。
     * 避免登录后落在某个 API 端点看到 JSON。
     */
    private String redirectTarget(HttpServletRequest request) {
        String qs = request.getQueryString();
        if (!publicBase.isBlank()) {
            String base = publicBase.strip().replaceFirst("/+$", "");
            return isHtmlRequest(request) ? base + request.getRequestURI() + (qs == null ? "" : "?" + qs) : base + "/";
        }
        if (isHtmlRequest(request)) {
            String url = request.getRequestURL().toString();
            return qs == null ? url : url + "?" + qs;
        }
        String fallbackOrigin = request.getScheme() + "://" + request.getServerName()
                + (request.getServerPort() == 80 || request.getServerPort() == 443
                        ? "" : ":" + request.getServerPort());
        String referer = request.getHeader("Referer");
        if (referer != null && !referer.isBlank() && isSameOrigin(referer, fallbackOrigin)) {
            return referer;
        }
        return fallbackOrigin + "/";
    }

    private static boolean isSameOrigin(String url, String origin) {
        try {
            java.net.URI r = java.net.URI.create(url.strip());
            java.net.URI o = java.net.URI.create(origin);
            return r.getScheme() != null && r.getScheme().equalsIgnoreCase(o.getScheme())
                    && r.getHost() != null && r.getHost().equalsIgnoreCase(o.getHost())
                    && effectivePort(r) == effectivePort(o);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static int effectivePort(java.net.URI uri) {
        if (uri.getPort() > 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private boolean isHtmlRequest(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("text/html");
    }

    private static boolean isDesktopLogin(HttpServletRequest request) {
        return request.getRequestURI().equals(request.getContextPath() + "/api/auth/desktop/login");
    }
}
