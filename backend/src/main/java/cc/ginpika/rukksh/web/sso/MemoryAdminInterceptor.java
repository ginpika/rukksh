package cc.ginpika.rukksh.web.sso;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.core.MemorySurface;
import cc.ginpika.rukksh.config.SsoProps;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 记忆管理面（{@code /api/memory/**}）鉴权与人工作用域绑定拦截器：
 * <ul>
 *   <li>开启 SSO 时，仅管理员（role=admin 或白名单用户名）可访问全局记忆管理、审计与清理端点，防止非管理员越权清空/读取全局记忆；</li>
 *   <li>未开启 SSO 时（个人工作台 / 桌面端本机模式）自动放行；</li>
 *   <li>每次请求自动把真实操作者身份以 {@code human=true} 绑定到 {@link MemoryScopeCtx}，使写入审计（{@code memory_revision}）如实记录 {@code USER/<id>} 而非 {@code SYSTEM/null}。</li>
 * </ul>
 */
@Component
public class MemoryAdminInterceptor implements HandlerInterceptor {

    private static final String ATTR_PREVIOUS_SCOPE = "rukksh.memory.prevScope";

    private final SsoProps ssoProps;
    private final ObjectMapper om;

    public MemoryAdminInterceptor(SsoProps ssoProps, ObjectMapper om) {
        this.ssoProps = ssoProps;
        this.om = om;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        SsoUser user = request.getAttribute(SsoInterceptor.ATTR) instanceof SsoUser u ? u : null;
        if (ssoProps.isEnabled()) {
            boolean admin = user != null && ("admin".equalsIgnoreCase(user.getRole())
                    || (user.getUsername() != null && ssoProps.getAdminUsernames().contains(user.getUsername())));
            if (!admin) {
                response.setHeader("Cache-Control", "no-store");
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                om.writeValue(response.getWriter(), Map.of("error", "需要管理员权限访问记忆管理接口"));
                return false;
            }
        }
        String actor = user == null ? "local"
                : (user.getUsername() != null && !user.getUsername().isBlank() ? user.getUsername() : user.getId());
        request.setAttribute(ATTR_PREVIOUS_SCOPE, MemoryScopeCtx.get());
        MemoryScopeCtx.set(new MemoryExec(actor, null, null, null, null,
                MemorySurface.SYSTEM, true, null, MemoryIdentity.REAL));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        Object prev = request.getAttribute(ATTR_PREVIOUS_SCOPE);
        if (prev instanceof MemoryExec exec) {
            MemoryScopeCtx.set(exec);
        } else {
            MemoryScopeCtx.clear();
        }
    }
}
