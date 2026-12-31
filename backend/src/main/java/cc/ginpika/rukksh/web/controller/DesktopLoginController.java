package cc.ginpika.rukksh.web.controller;

import cc.ginpika.rukksh.config.Branding;
import cc.ginpika.rukksh.web.sso.SsoInterceptor;
import cc.ginpika.rukksh.web.sso.SsoService;
import cc.ginpika.rukksh.web.sso.SsoUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

@RestController
@RequestMapping("/api/auth/desktop")
public class DesktopLoginController {
    private final SsoService sso;
    private final Branding branding;

    public DesktopLoginController(SsoService sso, Branding branding) {
        this.sso = sso;
        this.branding = branding;
    }

    private void prepare(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy",
                "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'");
        if (!sso.isEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @GetMapping(value = "/login", produces = "text/html;charset=UTF-8")
    public String login(@RequestParam int port, @RequestParam String state, @RequestParam String challenge,
                        HttpServletRequest request, HttpServletResponse response) {
        prepare(response);
        SsoUser user = (SsoUser) request.getAttribute(SsoInterceptor.ATTR);
        String nonce = sso.desktop().begin((String) request.getAttribute(SsoInterceptor.DESKTOP_LOGIN_TOKEN), challenge, state, port);
        String name = user.getNickname().isBlank() ? user.getUsername() : user.getNickname() + " (@" + user.getUsername() + ")";
        return """
                <!doctype html><html lang="zh-CN"><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>%1$s · 桌面端登录</title>
                <style>
                :root{color-scheme:light dark;font:15px/1.65 system-ui,sans-serif}
                body{margin:0;min-height:100dvh;display:grid;place-items:center;text-align:center}
                main{max-width:22rem;padding:24px;overflow-wrap:anywhere}
                h1{font-size:24px;letter-spacing:-.03em}p{opacity:.7}
                button{margin:12px 0;padding:11px 32px;border:none;border-radius:9px;cursor:pointer;
                  font:inherit;font-weight:550;background:CanvasText;color:Canvas}
                </style><main><h1>登录 %1$s 桌面端</h1>
                <p>将使用当前账号连接此实例</p><strong dir="auto">%2$s</strong>
                <form method="post" action="login">
                <input type="hidden" name="nonce" value="%3$s">
                <button type="submit">确认并返回桌面端</button></form>
                <p>如果你没有在本机发起连接，请关闭此页。</p></main></html>
                """.formatted(HtmlUtils.htmlEscape(branding.name()), HtmlUtils.htmlEscape(name), nonce);
    }

    @PostMapping(value = "/login", consumes = "application/x-www-form-urlencoded")
    public void confirm(@RequestParam String nonce, HttpServletRequest request, HttpServletResponse response) {
        prepare(response);
        String callback = sso.desktop().approve(nonce, (String) request.getAttribute(SsoInterceptor.DESKTOP_LOGIN_TOKEN));
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader("Location", callback);
    }

    public record Exchange(String code, String verifier) {}

    @PostMapping(value = "/exchange", consumes = "application/json")
    public Map<String, String> exchange(@RequestBody Exchange body, HttpServletResponse response) {
        prepare(response);
        return Map.of("session", sso.desktop().exchange(body.code(), body.verifier()));
    }
}
