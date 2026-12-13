package com.saas.quote;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Slows down password guessing: after too many failed sign-ins for one email, or from one IP address, further attempts
 * get a 429 until the window has passed. Counters live in memory, which fits the single backend container this runs as;
 * with several instances they would have to move to the database or Redis.
 */
@Component
public class LoginThrottle {
    static final int MAX_FAILS_PER_EMAIL = 10, MAX_FAILS_PER_IP = 30, MAX_REGISTRATIONS_PER_IP = 5;
    static final long LOGIN_WINDOW_MS = 15 * 60_000L, REGISTER_WINDOW_MS = 60 * 60_000L;
    private static final int MAX_KEYS = 20_000;

    /** count events since `start`; the window is fixed, it does not slide. */
    private record Window(long start, int count, long lengthMs) {
        boolean over(long now) { return now - start >= lengthMs; }
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final LongSupplier clock;

    public LoginThrottle() { this(System::currentTimeMillis); }
    LoginThrottle(LongSupplier clock) { this.clock = clock; }

    /** Call before checking the password. Throws 429 while the email or the IP address is blocked. */
    public void beforeLogin(String email, String ip) {
        refuseIfFull(emailKey(email), MAX_FAILS_PER_EMAIL);
        refuseIfFull(ipKey(ip), MAX_FAILS_PER_IP);
    }

    public void loginFailed(String email, String ip) {
        add(emailKey(email), LOGIN_WINDOW_MS);
        add(ipKey(ip), LOGIN_WINDOW_MS);
    }

    /** A correct password clears the count for that email; the IP count stays, so one known account does not reset it. */
    public void loginSucceeded(String email) { windows.remove(emailKey(email)); }

    /** Every attempt to create a company counts, successful or not. */
    public void beforeRegister(String ip) {
        String key = "reg:" + (ip == null ? "?" : ip);
        refuseIfFull(key, MAX_REGISTRATIONS_PER_IP);
        add(key, REGISTER_WINDOW_MS);
    }

    private static String emailKey(String email) { return "email:" + (email == null ? "" : email.trim().toLowerCase()); }
    private static String ipKey(String ip) { return "ip:" + (ip == null ? "?" : ip); }

    private void refuseIfFull(String key, int max) {
        Window w = windows.get(key);
        if (w == null) return;
        long now = clock.getAsLong();
        if (w.over(now)) { windows.remove(key, w); return; }
        if (w.count() >= max) {
            long minutes = Math.max(1, (w.lengthMs() - (now - w.start()) + 59_999) / 60_000);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many attempts. Try again in " + minutes + " minute" + (minutes == 1 ? "" : "s") + ".");
        }
    }

    private void add(String key, long lengthMs) {
        long now = clock.getAsLong();
        if (windows.size() >= MAX_KEYS) {            // bounded memory even when someone sprays random emails
            windows.values().removeIf(w -> w.over(now));
            if (windows.size() >= MAX_KEYS) windows.keySet().removeIf(k -> k.startsWith("email:"));
        }
        windows.merge(key, new Window(now, 1, lengthMs), (old, one) -> old.over(now) ? one : new Window(old.start(), old.count() + 1, old.lengthMs()));
    }
}
