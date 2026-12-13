package com.saas.quote;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

@RestController @RequestMapping("/api/auth") @RequiredArgsConstructor
public class AuthController {
    private final UserRepo users;
    private final SectionRepo sections;
    private final SessionRepo sessions;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final AccessService access;
    private final AuditService audit;
    private final LoginThrottle throttle;

    /** Off unless REGISTRATION_ENABLED=true: on a single-company installation the first Admin comes from SEED_ADMIN_*. */
    @Value("${app.registration-enabled:false}") private boolean registrationEnabled;
    /** Compared against when the email is unknown, so that answer takes as long as a wrong password does. */
    private volatile String dummyHash;

    record Register(@Email @NotBlank String email, @NotBlank @Size(min = 8) String password, @NotBlank String companyName, String name) {}
    record Login(String email, String password, String portal) {}
    record Signed(String token, String companyName, String name, String portal, boolean mustChangePassword, Set<String> permissions) {}

    /** What the sign-in page needs before anyone is signed in. */
    @GetMapping("/config")
    public Map<String, Boolean> config() { return Map.of("registrationEnabled", registrationEnabled); }

    /** Creates a new company and its first administrator. */
    @PostMapping("/register") @Transactional
    public Signed register(@Valid @RequestBody Register r) {
        if (!registrationEnabled)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Creating new company accounts is turned off. Ask your administrator for an account.");
        throttle.beforeRegister(ClientIp.current());
        if (users.existsByEmail(r.email().toLowerCase())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered");
        AppUser u = new AppUser();
        u.setEmail(r.email().toLowerCase());
        u.setPassword(encoder.encode(r.password()));
        u.setCompanyName(r.companyName());
        u.setName(r.name() == null || r.name().isBlank() ? r.companyName() : r.name().trim());
        u.setActive(true); u.setMustChangePassword(false); u.setCreatedAt(Instant.now());
        users.save(u);
        u.setTenantId(u.getId());
        u.setRole(access.seedRoles(u.getId()));
        sections.saveAll(DefaultSections.forOwner(u.getId()));   // every new company starts with the standard text
        return sign(u, "ADMIN");
    }

    /** One login form for everyone: the account's role decides whether it opens the admin console or the employee workspace. */
    @PostMapping("/login") @Transactional
    public Signed login(@RequestBody Login l) {
        String email = l.email() == null ? "" : l.email().trim().toLowerCase();
        String ip = ClientIp.current();
        throttle.beforeLogin(email, ip);
        AppUser u = users.findByEmail(email).orElse(null);
        String password = l.password() == null ? "" : l.password();
        boolean ok = encoder.matches(password, u != null ? u.getPassword() : dummyHash()) && u != null && l.password() != null;
        if (!ok) {
            throttle.loginFailed(email, ip);
            if (u != null) audit.logAuth(u.getTenantId(), u.getId(), u.displayName(), "LOGIN_FAILED", "wrong password");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        throttle.loginSucceeded(email);
        if (!u.enabled()) {
            audit.logAuth(u.getTenantId(), u.getId(), u.displayName(), "LOGIN_FAILED", "account deactivated");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your account is deactivated. Please contact your administrator.");
        }
        return sign(u, u.isAdminUser() ? "ADMIN" : "EMPLOYEE");
    }

    @PostMapping("/logout") @Transactional
    public void logout(@AuthenticationPrincipal AuthUser me) {
        sessions.findById(me.sessionId()).ifPresent(s -> { if (s.getSignedOutAt() == null) { s.setSignedOutAt(Instant.now()); s.setSignOutReason("SIGN_OUT"); } });
    }

    private String dummyHash() {
        String h = dummyHash;
        if (h == null) dummyHash = h = encoder.encode("no-such-account");
        return h;
    }

    private Signed sign(AppUser u, String portal) {
        u.setLastLoginAt(Instant.now());
        users.save(u);
        LoginSession s = new LoginSession();
        s.setTenantId(u.getTenantId()); s.setUserId(u.getId()); s.setUserName(u.displayName()); s.setUserEmail(u.getEmail());
        s.setPortal(portal); s.setSignedInAt(Instant.now()); s.setIp(ClientIp.current()); s.setUserAgent(ClientIp.agent());
        sessions.save(s);
        AuthUser me = access.principal(u, s.getId());
        String company = users.findById(me.tenantId()).map(AppUser::getCompanyName).orElse("");
        return new Signed(jwt.create(u.getId(), s.getId(), portal), company, u.displayName(), portal, me.mustChangePassword(), me.perms());
    }
}
