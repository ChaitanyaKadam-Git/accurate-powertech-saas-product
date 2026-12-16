package com.saas.quote;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class LoginThrottleTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final LoginThrottle t = new LoginThrottle(now::get);

    private void fail(String email, String ip, int times) { for (int i = 0; i < times; i++) { t.beforeLogin(email, ip); t.loginFailed(email, ip); } }

    @Test
    void blocksAnEmailAfterTooManyFailuresAndOpensAgainAfterTheWindow() {
        fail("a@x.in", "1.1.1.1", LoginThrottle.MAX_FAILS_PER_EMAIL);
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> t.beforeLogin("A@x.in ", "2.2.2.2"));   // same email, other IP
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, e.getStatusCode());
        assertTrue(e.getReason().contains("15 minutes"), e.getReason());
        assertDoesNotThrow(() -> t.beforeLogin("b@x.in", "2.2.2.2"));   // other accounts are not affected

        now.addAndGet(LoginThrottle.LOGIN_WINDOW_MS);
        assertDoesNotThrow(() -> t.beforeLogin("a@x.in", "1.1.1.1"));
    }

    @Test
    void aCorrectPasswordClearsTheEmailCount() {
        fail("a@x.in", "1.1.1.1", LoginThrottle.MAX_FAILS_PER_EMAIL - 1);
        t.loginSucceeded("a@x.in");
        fail("a@x.in", "1.1.1.1", LoginThrottle.MAX_FAILS_PER_EMAIL - 1);
        assertDoesNotThrow(() -> t.beforeLogin("a@x.in", "1.1.1.1"));
    }

    @Test
    void blocksAnIpThatTriesManyDifferentEmails() {
        for (int i = 0; i < LoginThrottle.MAX_FAILS_PER_IP; i++) fail("user" + i + "@x.in", "9.9.9.9", 1);
        assertThrows(ResponseStatusException.class, () -> t.beforeLogin("fresh@x.in", "9.9.9.9"));
        assertDoesNotThrow(() -> t.beforeLogin("fresh@x.in", "8.8.8.8"));
    }

    @Test
    void limitsRegistrationsPerIp() {
        for (int i = 0; i < LoginThrottle.MAX_REGISTRATIONS_PER_IP; i++) t.beforeRegister("7.7.7.7");
        assertThrows(ResponseStatusException.class, () -> t.beforeRegister("7.7.7.7"));
        now.addAndGet(LoginThrottle.REGISTER_WINDOW_MS);
        assertDoesNotThrow(() -> t.beforeRegister("7.7.7.7"));
    }
}
