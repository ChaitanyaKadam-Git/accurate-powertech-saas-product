package com.saas.quote;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {
    private static final String GOOD = "3f9c1e7a5b2d4c6e8f0a1b3c5d7e9f1a2b4c6d8e";

    @Test
    void refusesMissingShortAndPlaceholderSecrets() {
        for (String bad : new String[]{null, "", "   ", "short", "change-me-change-me-change-me-change-me-32chars",
                "use-a-random-string-of-at-least-32-characters", "CHANGE-THIS-change-this-change-this-change-this"})
            assertThrows(IllegalStateException.class, () -> new JwtService(bad, 480), String.valueOf(bad));
    }

    @Test
    void signsAndReadsBackWithARealSecret() {
        JwtService jwt = new JwtService(GOOD, 480);
        JwtService.Parsed p = jwt.parse(jwt.create(7L, 42L, "ADMIN"));
        assertEquals(7L, p.userId());
        assertEquals(42L, p.sessionId());
        assertThrows(Exception.class, () -> new JwtService(GOOD.replace('3', '4'), 480).parse(jwt.create(7L, 42L, "ADMIN")));
    }
}
