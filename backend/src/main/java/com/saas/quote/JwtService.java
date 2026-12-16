package com.saas.quote;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Service
public class JwtService {
    private final SecretKey key;
    private final long ttlMs;

    public record Parsed(Long userId, Long sessionId) {}

    public JwtService(@Value("${app.jwt.secret}") String secret, @Value("${app.jwt.ttl-minutes}") long ttlMinutes) {
        this.key = Keys.hmacShaKeyFor(checked(secret).getBytes(StandardCharsets.UTF_8));
        this.ttlMs = ttlMinutes * 60_000;
    }

    /**
     * A missing, short or published secret lets anyone sign their own tokens, so the application refuses to start with one.
     * The placeholders are the values that have appeared in this repository (application.yml, .env.example).
     */
    static String checked(String secret) {
        String s = secret == null ? "" : secret.trim();
        if (s.isEmpty())
            throw new IllegalStateException("JWT_SECRET is not set. Generate one with: openssl rand -hex 48");
        if (s.getBytes(StandardCharsets.UTF_8).length < 32)
            throw new IllegalStateException("JWT_SECRET must be at least 32 characters. Generate one with: openssl rand -hex 48");
        String l = s.toLowerCase();
        if (l.startsWith("change-me") || l.startsWith("change-this") || l.startsWith("use-a-random-string"))
            throw new IllegalStateException("JWT_SECRET is still a placeholder. Generate one with: openssl rand -hex 48");
        return s;
    }

    /** sid links the token to a LoginSession row, so signing out (or deactivating the user) revokes it. */
    public String create(Long userId, Long sessionId, String portal) {
        return Jwts.builder().subject(String.valueOf(userId)).claim("sid", String.valueOf(sessionId)).claim("portal", portal)
                .issuedAt(new Date()).expiration(new Date(System.currentTimeMillis() + ttlMs))
                .signWith(key).compact();
    }

    public Parsed parse(String token) {
        Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        return new Parsed(Long.valueOf(c.getSubject()), Long.valueOf(String.valueOf(c.get("sid"))));
    }
}
