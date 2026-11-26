package app.album.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/albums_test}",
        "spring.datasource.username=${TEST_DB_USER:postgres}",
        "spring.datasource.password=${TEST_DB_PASSWORD:}",
        "app.ai.runner-enabled=false", "app.curation.runner-enabled=false"
    })
class AuthFlowTest {

    static final List<String[]> SENT = new ArrayList<>();

    @TestConfiguration
    static class Capture {
        @Bean @Primary
        OtpSender capturing() { return (phone, code) -> SENT.add(new String[] {phone, code}); }
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        SENT.clear();
        jdbc.execute("TRUNCATE sessions, otp_challenges, consents, events, users CASCADE");
    }

    private ResponseEntity<Map> post(String path, Map<String, Object> body) {
        return http.postForEntity(path, body, Map.class);
    }

    private String loginToken(String phone) {
        post("/api/v1/auth/otp/request", Map.of("phone", phone, "attestAdult", true));
        String code = SENT.get(SENT.size() - 1)[1];
        ResponseEntity<Map> r = post("/api/v1/auth/otp/verify", Map.of("phone", phone, "code", code));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (String) r.getBody().get("token");
    }

    private ResponseEntity<Map> get(String path, String token) {
        HttpHeaders h = new HttpHeaders();
        if (token != null) h.setBearerAuth(token);
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(h), Map.class);
    }

    @Test
    void happyPathLoginMeLogout() {
        String token = loginToken("9876543210");
        assertThat(get("/api/v1/me", token).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(SENT.get(0)[0]).isEqualTo("+919876543210");

        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        http.exchange("/api/v1/auth/logout", HttpMethod.POST, new HttpEntity<>(h), Void.class);
        assertThat(get("/api/v1/me", token).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void sameUserOnSecondLoginAndConsentLoggedOnce() {
        String t1 = loginToken("9876543210");
        String t2 = loginToken("+91 98765 43210");
        assertThat(get("/api/v1/me", t1).getBody().get("userId")).isEqualTo(get("/api/v1/me", t2).getBody().get("userId"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consents WHERE kind='adult_attestation'", Integer.class)).isEqualTo(1);
    }

    @Test
    void phoneNeverStoredInPlaintext() {
        loginToken("9876543210");
        Integer hits = jdbc.queryForObject(
            "SELECT count(*) FROM users WHERE phone_hash LIKE '%9876543210%'", Integer.class);
        assertThat(hits).isZero();
    }

    @Test
    void rejectsWithoutAdultAttestation() {
        ResponseEntity<Map> r = post("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", false));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(SENT).isEmpty();
    }

    @Test
    void rejectsInvalidPhone() {
        ResponseEntity<Map> r = post("/api/v1/auth/otp/request", Map.of("phone", "12345", "attestAdult", true));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void wrongCodeLocksAfterMaxAttempts() {
        post("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", true));
        String real = SENT.get(0)[1];
        String wrong = real.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThat(post("/api/v1/auth/otp/verify", Map.of("phone", "9876543210", "code", wrong)).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        // Even the correct code is refused after the attempt limit.
        assertThat(post("/api/v1/auth/otp/verify", Map.of("phone", "9876543210", "code", real)).getStatusCode())
            .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void codeCannotBeReused() {
        post("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", true));
        String code = SENT.get(0)[1];
        assertThat(post("/api/v1/auth/otp/verify", Map.of("phone", "9876543210", "code", code)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post("/api/v1/auth/otp/verify", Map.of("phone", "9876543210", "code", code)).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void rateLimitsOtpRequests() {
        for (int i = 0; i < 3; i++) {
            assertThat(post("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", true)).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        }
        assertThat(post("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", true)).getStatusCode())
            .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void meRequiresAuth() {
        assertThat(get("/api/v1/me", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/v1/me", "garbage").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void healthProbesAndOpenApiAreUp() {
        assertThat(http.getForEntity("/actuator/health/liveness", Map.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(http.getForEntity("/actuator/health/readiness", Map.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<String> docs = http.getForEntity("/v3/api-docs", String.class);
        assertThat(docs.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(docs.getBody()).contains("/api/v1/auth/otp/request");
    }
}
