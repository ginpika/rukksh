package cc.ginpika.rukksh.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** hostid cookie 域 SSO（prefix: rukksh.sso） */
@ConfigurationProperties(prefix = "rukksh.sso")
public class SsoProps {

    /** hostid 地址（生产 URL 由使用者填入，§9-3 拍板：M0 直连生产 hostid） */
    private String serverUrl = "";

    /** hostid 会话 cookie 名（同主域 .example.com 共享） */
    private String cookieName = "sso_token";

    /** 服务端校验结果缓存 TTL */
    private Duration tokenTtl = Duration.ofMinutes(5);

    /** 管理端点（/api/admin/**）授权用户名白名单；role=admin 始终放行，空表则仅 dev 直通可用 */
    private List<String> adminUsernames = List.of();

    /** 单人本地优先伙伴模式：开启 SSO 时仅允许 Owner/管理员进入（SSO 仅作登录门禁，不做多租户） */
    private boolean singleOwnerOnly = true;

    /** 可选 Owner 用户名白名单；空时回退 adminUsernames */
    private List<String> ownerUsernames = List.of();

    public List<String> getAdminUsernames() {
        return adminUsernames;
    }

    public void setAdminUsernames(List<String> adminUsernames) {
        this.adminUsernames = adminUsernames == null ? List.of() : adminUsernames;
    }

    public boolean isSingleOwnerOnly() {
        return singleOwnerOnly;
    }

    public void setSingleOwnerOnly(boolean singleOwnerOnly) {
        this.singleOwnerOnly = singleOwnerOnly;
    }

    public List<String> getOwnerUsernames() {
        return ownerUsernames;
    }

    public void setOwnerUsernames(List<String> ownerUsernames) {
        this.ownerUsernames = ownerUsernames == null ? List.of() : ownerUsernames;
    }

    public boolean isAdminUser(String username, String role) {
        if (role != null && "admin".equalsIgnoreCase(role.strip())) {
            return true;
        }
        if (username == null || username.isBlank()) {
            return false;
        }
        return adminUsernames.stream().anyMatch(a -> a != null && a.equalsIgnoreCase(username.strip()));
    }

    public boolean isAllowedOwner(String username, String role) {
        if (!singleOwnerOnly) {
            return true;
        }
        if (role != null && "admin".equalsIgnoreCase(role.strip())) {
            return true;
        }
        List<String> allow = !ownerUsernames.isEmpty() ? ownerUsernames : adminUsernames;
        if (allow.isEmpty()) {
            return true;
        }
        if (username == null || username.isBlank()) {
            return false;
        }
        return allow.stream().anyMatch(a -> a != null && a.equalsIgnoreCase(username.strip()));
    }

    public String getServerUrl() {
        return serverUrl;
    }

    public void setServerUrl(String serverUrl) {
        this.serverUrl = serverUrl;
    }

    public String getCookieName() {
        return cookieName;
    }

    public void setCookieName(String cookieName) {
        this.cookieName = cookieName;
    }

    public Duration getTokenTtl() {
        return tokenTtl;
    }

    public void setTokenTtl(Duration tokenTtl) {
        this.tokenTtl = tokenTtl;
    }

    public boolean isEnabled() {
        return serverUrl != null && !serverUrl.isBlank();
    }
}
