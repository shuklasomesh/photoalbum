package app.album.identity;

import app.album.common.ApiException;
import app.album.common.Hasher;
import app.album.events.EventLogger;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {
    public record Session(String token, Instant expiresAt) {}

    private final JdbcClient jdbc;
    private final Hasher hasher;
    private final OtpSender sender;
    private final EventLogger events;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();
    private final int otpLength, maxAttempts, maxRequests;
    private final Duration otpTtl, window, sessionTtl;
    private final String adultTextVersion;

    public AuthService(JdbcClient jdbc, Hasher hasher, OtpSender sender, EventLogger events, TransactionTemplate tx,
                       @Value("${app.otp.length}") int otpLength,
                       @Value("${app.otp.ttl-seconds}") long ttl,
                       @Value("${app.otp.max-attempts}") int maxAttempts,
                       @Value("${app.otp.max-requests-per-window}") int maxRequests,
                       @Value("${app.otp.window-seconds}") long window,
                       @Value("${app.session.ttl-days}") long sessionDays,
                       @Value("${app.consent.adult-text-version}") String adultTextVersion) {
        this.jdbc = jdbc; this.hasher = hasher; this.sender = sender; this.events = events; this.tx = tx;
        this.otpLength = otpLength; this.maxAttempts = maxAttempts; this.maxRequests = maxRequests;
        this.otpTtl = Duration.ofSeconds(ttl); this.window = Duration.ofSeconds(window);
        this.sessionTtl = Duration.ofDays(sessionDays); this.adultTextVersion = adultTextVersion;
    }

    /** Always requires adult attestation (even for existing users) so responses never reveal who is registered. */
    public void requestOtp(String rawPhone, boolean attestAdult) {
        String phone = PhoneNumbers.normalize(rawPhone);
        if (phone == null) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_phone", "Enter a valid Indian mobile number");
        if (!attestAdult) throw new ApiException(HttpStatus.BAD_REQUEST, "adult_attestation_required", "You must confirm you are 18 or older");
        String phoneHash = hasher.hmac("phone", phone);

        int recent = jdbc.sql("SELECT count(*) FROM otp_challenges WHERE phone_hash = ? AND created_at > ?")
            .params(phoneHash, java.sql.Timestamp.from(Instant.now().minus(window)))
            .query(Integer.class).single();
        if (recent >= maxRequests) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "otp_rate_limited", "Too many requests. Try again later");

        String code = randomDigits(otpLength);
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO otp_challenges (id, phone_hash, code_hash, expires_at) VALUES (?, ?, ?, ?)")
            .params(id, phoneHash, hasher.hmac("otp:" + id, code), java.sql.Timestamp.from(Instant.now().plus(otpTtl)))
            .update();
        sender.send(phone, code);
        events.log("otp_requested", null, null, "{}");
    }

    // Deliberately NOT @Transactional: a rollback on a wrong code would also roll back the attempt counter.
    public Session verifyOtp(String rawPhone, String code, String ip) {
        String phone = PhoneNumbers.normalize(rawPhone);
        if (phone == null || code == null) throw invalidCode();
        String phoneHash = hasher.hmac("phone", phone);

        Optional<UUID> challenge = jdbc.sql("""
                SELECT id FROM otp_challenges
                WHERE phone_hash = ? AND consumed_at IS NULL AND expires_at > now() AND attempts < ?
                ORDER BY created_at DESC LIMIT 1""")
            .params(phoneHash, maxAttempts).query(UUID.class).optional();
        if (challenge.isEmpty()) throw invalidCode();
        UUID id = challenge.get();

        // Atomic attempt counter so parallel guesses cannot exceed the limit.
        Optional<String> stored = jdbc.sql("""
                UPDATE otp_challenges SET attempts = attempts + 1
                WHERE id = ? AND consumed_at IS NULL AND attempts < ? RETURNING code_hash""")
            .params(id, maxAttempts).query(String.class).optional();
        if (stored.isEmpty() || !hasher.constantTimeEquals(stored.get(), hasher.hmac("otp:" + id, code))) {
            throw invalidCode();
        }
        int consumed = jdbc.sql("UPDATE otp_challenges SET consumed_at = now() WHERE id = ? AND consumed_at IS NULL")
            .params(id).update();
        if (consumed != 1) throw invalidCode();

        Instant expires = Instant.now().plus(sessionTtl);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
        UUID userId = tx.execute(status -> {
            UUID uid = upsertUser(phoneHash, ip);
            jdbc.sql("INSERT INTO sessions (id, user_id, token_hash, expires_at) VALUES (?, ?, ?, ?)")
                .params(UUID.randomUUID(), uid, hasher.hmac("session", token), java.sql.Timestamp.from(expires)).update();
            return uid;
        });
        events.log("login", null, userId.toString(), "{}");
        return new Session(token, expires);
    }

    public Optional<UUID> userForToken(String token) {
        return jdbc.sql("""
                SELECT s.user_id FROM sessions s JOIN users u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.revoked_at IS NULL AND s.expires_at > now() AND u.deleted_at IS NULL""")
            .param(hasher.hmac("session", token)).query(UUID.class).optional();
    }

    public void logout(String token) {
        jdbc.sql("UPDATE sessions SET revoked_at = now() WHERE token_hash = ? AND revoked_at IS NULL")
            .param(hasher.hmac("session", token)).update();
    }

    /** Race-safe: concurrent first logins for one phone converge on a single user row. */
    private UUID upsertUser(String phoneHash, String ip) {
        UUID id = UUID.randomUUID();
        int inserted = jdbc.sql("""
                INSERT INTO users (id, phone_hash, adult_attested_at) VALUES (?, ?, now())
                ON CONFLICT (phone_hash) DO NOTHING""").params(id, phoneHash).update();
        if (inserted == 1) {
            jdbc.sql("INSERT INTO consents (id, subject_ref, kind, text_version, ip_hash) VALUES (?, ?, 'adult_attestation', ?, ?)")
                .params(UUID.randomUUID(), id.toString(), adultTextVersion, ip == null ? null : hasher.hmac("ip", ip)).update();
            return id;
        }
        return jdbc.sql("SELECT id FROM users WHERE phone_hash = ? AND deleted_at IS NULL")
            .param(phoneHash).query(UUID.class).optional()
            .orElseThrow(() -> invalidCode());
    }

    private ApiException invalidCode() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "invalid_code", "Invalid or expired code");
    }

    private String randomDigits(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(random.nextInt(10));
        return sb.toString();
    }

    private byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }
}
