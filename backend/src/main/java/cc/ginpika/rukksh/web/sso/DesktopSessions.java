package cc.ginpika.rukksh.web.sso;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** HostID 原始凭据只留在实例内存中。确认表单和回环授权码各消费一次。 */
public final class DesktopSessions {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    public static final long TTL_SECONDS = 7 * 86400L;
    private final Clock clock;
    // 同一主机不同端口共享 Cookie 存储，按服务进程区分。
    private final String cookieName = "rukksh_desktop_" + random();
    private final Map<String, Grant> grants = new HashMap<>();
    private final Map<String, Session> sessions = new HashMap<>();

    private record Grant(String token, String challenge, String state, int port, boolean confirmed, long expires) {}
    private record Session(String token, long expires) {}

    DesktopSessions(Clock clock) {
        this.clock = clock;
    }

    public String cookieName() {
        return cookieName;
    }

    public synchronized String begin(String token, String challenge, String state, int port) {
        if (!valid(challenge) || !valid(state) || port < 1024 || port > 65535 || token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        long now = clock.millis();
        grants.values().removeIf(g -> g.expires <= now);
        if (grants.size() >= 1024) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        String nonce = random();
        grants.put(nonce, new Grant(token, challenge, state, port, false, now + 300_000));
        return nonce;
    }

    public synchronized String approve(String nonce, String token) {
        Grant g = grants.get(nonce);
        if (g == null || g.confirmed || g.expires <= clock.millis() || !g.token.equals(token)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        grants.remove(nonce);
        String code = random();
        grants.put(code, new Grant(token, g.challenge, g.state, g.port, true, clock.millis() + 60_000));
        return "http://127.0.0.1:" + g.port + "/callback?state=" + g.state + "&code=" + code;
    }

    public synchronized String exchange(String code, String verifier) {
        Grant g = grants.get(code);
        long now = clock.millis();
        if (g == null || !g.confirmed || g.expires <= now || !valid(verifier) || !g.challenge.equals(digest(verifier))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        grants.remove(code);
        purgeExpired();
        if (sessions.size() >= 4096) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        String id = random();
        sessions.put(digest(id), new Session(g.token, now + TTL_SECONDS * 1000));
        return id;
    }

    public synchronized String resolve(String id) {
        if (!valid(id)) return null;
        String key = digest(id);
        Session session = sessions.get(key);
        if (session == null) return null;
        if (session.expires > clock.millis()) return session.token;
        sessions.remove(key);
        return null;
    }

    public synchronized void logout(String id) {
        if (valid(id)) sessions.remove(digest(id));
    }

    synchronized void revoke(String token) {
        sessions.values().removeIf(s -> s.token.equals(token));
        grants.values().removeIf(g -> g.token.equals(token));
    }

    synchronized void purgeExpired() {
        long now = clock.millis();
        grants.values().removeIf(g -> g.expires <= now);
        sessions.values().removeIf(s -> s.expires <= now);
    }

    public static String cookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) if (name.equals(c.getName())) return c.getValue();
        }
        return null;
    }

    private static boolean valid(String value) {
        return value != null && value.length() == 43 && value.matches("[A-Za-z0-9_-]{43}");
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    private static String digest(String text) {
        try {
            return BASE64.encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
