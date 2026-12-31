package cc.ginpika.rukksh.web.config;

import cc.ginpika.rukksh.web.sso.MemoryAdminInterceptor;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final SsoInterceptor ssoInterceptor;
    private final MemoryAdminInterceptor memoryAdminInterceptor;

    public WebConfig(SsoInterceptor ssoInterceptor, ObjectProvider<MemoryAdminInterceptor> memoryAdminInterceptor) {
        this.ssoInterceptor = ssoInterceptor;
        this.memoryAdminInterceptor = memoryAdminInterceptor.getIfAvailable();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(ssoInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns(
                        // 公开展健康检查与实例站点公开元信息（manifest / icon 供浏览器安装与标签页读取）
                        "/api/health",
                        "/api/site",
                        "/api/site/manifest.webmanifest",
                        "/api/site/icon/**",
                        "/manifest.webmanifest",
                        // 静态资源（后端托管 dist 时；页面本身仍需登录）
                        "/assets/**", "/favicon.svg", "/vite.svg",
                        "/*.svg", "/*.png", "/*.ico", "/*.js", "/*.css",
                        // 桌面端在登录前需要知道 HostID 地址和 Cookie 名称
                        "/api/auth/sso",
                        // 只有一次性授权码和桌面端持有的 verifier 可以换取实例会话
                        "/api/auth/desktop/exchange",
                        // 登出需在未登录（或 token 已过期）时也可调用
                        "/api/auth/logout",
                        // Only a short-lived, single-use ticket or pairing token authorizes these sockets.
                        "/ws/coding/terminals/**",
                        "/ws/workspaces/terminals/**",
                        "/ws/computer/chrome/**",
                        // Spring 错误页
                        "/error");
        if (memoryAdminInterceptor != null) {
            registry.addInterceptor(memoryAdminInterceptor)
                    .addPathPatterns("/api/memory", "/api/memory/**");
        }
    }
}
