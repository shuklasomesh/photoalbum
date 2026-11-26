package app.album.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.album.common.ApiException;
import app.album.identity.OtpSender;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/albums_test}",
        "spring.datasource.username=${TEST_DB_USER:postgres}",
        "spring.datasource.password=${TEST_DB_PASSWORD:}",
        "app.storage.local-dir=target/test-blobs",
        "app.ai.route.remove=stub", "app.ai.route.cutout=stub",
        "app.ai.backoff-base-ms=20", "app.curation.runner-enabled=false", "app.ai.poll-ms=50", "app.ai.free-credits=10"
    })
class AiJobTest {
    static final List<String[]> SENT = new ArrayList<>();
    /** OK | FACE | FLAKY (fails once, transient) | DOWN (always transient). */
    static volatile String MODE = "OK";
    static final AtomicInteger CALLS = new AtomicInteger();

    @TestConfiguration
    static class Config {
        @Bean @Primary OtpSender capturing() { return (p, c) -> SENT.add(new String[] {p, c}); }

        @Bean EditProvider stub() {
            return new EditProvider() {
                public String name() { return "stub"; }
                public boolean supports(String task) { return true; }
                public Result poll(String ref) { throw new UnsupportedOperationException(); }
                public long costMicros(String task, long ms) { return 1234; }
                public Result submit(Request r) throws ProviderException {
                    int n = CALLS.incrementAndGet();
                    switch (MODE) {
                        case "FACE" -> throw new ProviderException("face_protected", "The brush touches a face.", true);
                        case "DOWN" -> throw new ProviderException("worker_unreachable", "down", false);
                        case "FLAKY" -> { if (n == 1) throw new ProviderException("worker_unreachable", "blip", false); }
                        default -> { }
                    }
                    try {
                        var img = ImageIO.read(new ByteArrayInputStream(r.image()));
                        var out = new ByteArrayOutputStream();
                        ImageIO.write(img, "png", out);
                        return Result.done(out.toByteArray(), "image/png", "stub-model", 42, 0);
                    } catch (Exception e) { throw new ProviderException("bad_input", e.getMessage(), true); }
                }
            };
        }
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    String token, albumId, assetId, userId;
    byte[] png1x1;

    @BeforeEach
    void setUp() throws Exception {
        SENT.clear(); MODE = "OK"; CALLS.set(0);
        jdbc.execute("TRUNCATE curation_overrides, curation_drafts, asset_analysis, credit_ledger, ai_jobs, edit_heads, edit_versions, derivatives, assets, share_links, albums, sessions, otp_challenges, consents, events, users CASCADE");
        http.postForEntity("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", true), Map.class);
        token = (String) http.postForEntity("/api/v1/auth/otp/verify", Map.of("phone", "9876543210", "code", SENT.get(0)[1]), Map.class).getBody().get("token");
        userId = (String) get("/api/v1/me").getBody().get("userId");
        albumId = (String) http.exchange("/api/v1/albums", HttpMethod.POST, new HttpEntity<>(Map.of("title", "T", "eventType", "family"), bearer()), Map.class).getBody().get("id");
        var body = new LinkedMultiValueMap<String, Object>();
        byte[] jpg = Files.readAllBytes(Path.of("src/test/resources/fixtures/sample.jpg"));
        body.add("file", new ByteArrayResource(jpg) { @Override public String getFilename() { return "a.jpg"; } });
        HttpHeaders h = bearer(); h.setContentType(MediaType.MULTIPART_FORM_DATA);
        assetId = (String) http.exchange("/api/v1/albums/" + albumId + "/assets", HttpMethod.POST, new HttpEntity<>(body, h), Map.class).getBody().get("id");
        var bi = new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        var o = new ByteArrayOutputStream(); ImageIO.write(bi, "png", o); png1x1 = o.toByteArray();
    }

    HttpHeaders bearer() { HttpHeaders h = new HttpHeaders(); h.setBearerAuth(token); return h; }
    ResponseEntity<Map> get(String p) { return http.exchange(p, HttpMethod.GET, new HttpEntity<>(bearer()), Map.class); }

    ResponseEntity<Map> submit(String task, String key, boolean withMask) {
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("task", task);
        if (withMask) body.add("mask", new ByteArrayResource(png1x1) { @Override public String getFilename() { return "m.png"; } });
        HttpHeaders h = bearer(); h.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (key != null) h.set("Idempotency-Key", key);
        return http.exchange("/api/v1/albums/" + albumId + "/assets/" + assetId + "/ai", HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
    }

    Map await(String jobId) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Map v = get("/api/v1/albums/" + albumId + "/assets/" + assetId + "/ai/" + jobId).getBody();
            String s = (String) v.get("status");
            if (s.equals("succeeded") || s.equals("failed") || s.equals("dead")) return v;
            Thread.sleep(50);
        }
        throw new AssertionError("job did not finish");
    }

    int balance() { return (Integer) get("/api/v1/me/credits").getBody().get("balance"); }

    String key() { return "k" + UUID.randomUUID().toString().replace("-", ""); }

    @Test
    void happyPathChargesOnceFreezesOutputAndJoinsTheEditGraph() throws Exception {
        assertThat(balance()).isEqualTo(10);
        ResponseEntity<Map> r = submit("remove", key(), true);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        Map done = await((String) r.getBody().get("id"));
        assertThat(done.get("status")).isEqualTo("succeeded");
        assertThat(done.get("label")).isEqualTo("Object removed with AI");
        assertThat(balance()).isEqualTo(9);
        assertThat(jdbc.queryForList("select kind, amount from credit_ledger order by id").stream().map(m -> m.get("kind") + ":" + m.get("amount")).toList())
            .containsExactly("grant:10", "reserve:-1", "commit:0");
        assertThat(jdbc.queryForObject("select cost_micros from ai_jobs", Long.class)).isEqualTo(1234L);
        assertThat(jdbc.queryForObject("select provider || '/' || model from ai_jobs", String.class)).isEqualTo("stub/stub-model");

        ResponseEntity<byte[]> view = http.getForEntity((String) done.get("viewUrl"), byte[].class);
        assertThat(view.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(http.getForEntity((String) done.get("fullUrl"), byte[].class).getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);

        String edits = "/api/v1/albums/" + albumId + "/assets/" + assetId + "/edits";
        var save = new HashMap<String, Object>();
        save.put("baseHeadId", null);
        save.put("ops", List.of(Map.of("type", "ai", "task", "remove", "jobId", done.get("id")), Map.of("type", "filter", "id", "haldi", "strength", 1)));
        Map st = http.exchange(edits, HttpMethod.POST, new HttpEntity<>(save, bearer()), Map.class).getBody();
        assertThat(((List<?>) st.get("ai"))).hasSize(1);
        assertThat(st.get("baseViewUrl")).isNotNull();
        // One-tap revert of the AI edit is just undo; it is logged.
        http.exchange(edits + "/revert", HttpMethod.POST, new HttpEntity<>(Map.of(), bearer()), Map.class);
        var again = new HashMap<String, Object>(); again.put("baseHeadId", null); again.put("ops", List.of());
        http.exchange(edits, HttpMethod.POST, new HttpEntity<>(again, bearer()), Map.class);
        assertThat(jdbc.queryForObject("select count(*) from events where name = 'ai_edit_kept'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from events where name = 'ai_edit_requested'", Integer.class)).isEqualTo(1);
    }

    @Test
    void secondAiEditChainsOnTheFirstOutputAndForgeriesAreRejected() throws Exception {
        Map a = await((String) submit("remove", key(), true).getBody().get("id"));
        String edits = "/api/v1/albums/" + albumId + "/assets/" + assetId + "/edits";
        var s1 = new HashMap<String, Object>(); s1.put("baseHeadId", null);
        s1.put("ops", List.of(Map.of("type", "ai", "task", "remove", "jobId", a.get("id"))));
        Map st = http.exchange(edits, HttpMethod.POST, new HttpEntity<>(s1, bearer()), Map.class).getBody();
        // Next job takes the frozen output as input, not the original.
        Map b = await((String) submit("cutout", key(), false).getBody().get("id"));
        String inB = jdbc.queryForObject("select input_sha from ai_jobs where id = ?::uuid", String.class, b.get("id"));
        String outA = jdbc.queryForObject("select output_sha from ai_jobs where id = ?::uuid", String.class, a.get("id"));
        assertThat(inB).isEqualTo(outA);

        var bad = new HashMap<String, Object>(); bad.put("baseHeadId", st.get("headId"));
        bad.put("ops", List.of(Map.of("type", "ai", "task", "cutout", "jobId", b.get("id")), Map.of("type", "ai", "task", "remove", "jobId", a.get("id"))));
        assertThat(http.exchange(edits, HttpMethod.POST, new HttpEntity<>(bad, bearer()), Map.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        bad.put("ops", List.of(Map.of("type", "ai", "task", "remove", "jobId", UUID.randomUUID().toString())));
        assertThat(http.exchange(edits, HttpMethod.POST, new HttpEntity<>(bad, bearer()), Map.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        bad.put("ops", List.of(Map.of("type", "filter", "id", "haldi", "strength", 1), Map.of("type", "ai", "task", "remove", "jobId", a.get("id"))));
        assertThat(http.exchange(edits, HttpMethod.POST, new HttpEntity<>(bad, bearer()), Map.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var good = new HashMap<String, Object>(); good.put("baseHeadId", st.get("headId"));
        good.put("ops", List.of(Map.of("type", "ai", "task", "remove", "jobId", a.get("id")), Map.of("type", "ai", "task", "cutout", "jobId", b.get("id"))));
        Map ok = http.exchange(edits, HttpMethod.POST, new HttpEntity<>(good, bearer()), Map.class).getBody();
        assertThat(((List<?>) ok.get("ai"))).hasSize(2);
    }

    @Test
    void idempotencyKeyMeansOneJobAndOneCharge() throws Exception {
        String k = key();
        String id1 = (String) submit("cutout", k, false).getBody().get("id");
        String id2 = (String) submit("cutout", k, false).getBody().get("id");
        assertThat(id1).isEqualTo(id2);
        await(id1);
        assertThat(jdbc.queryForObject("select count(*) from credit_ledger where kind = 'reserve'", Integer.class)).isEqualTo(1);
        assertThat(submit("cutout", null, false).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(submit("remove", key(), false).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST); // remove needs a mask
    }

    @Test
    void faceGuardRefusalIsFinalAndRefunded() throws Exception {
        MODE = "FACE";
        Map v = await((String) submit("remove", key(), true).getBody().get("id"));
        assertThat(v.get("status")).isEqualTo("failed");
        assertThat(v.get("errorCode")).isEqualTo("face_protected");
        assertThat(CALLS.get()).isEqualTo(1);           // permanent errors are not retried
        assertThat(balance()).isEqualTo(10);             // refunded
    }

    @Test
    void transientFailuresRetryThenDeadLetterWithRefund() throws Exception {
        MODE = "FLAKY";
        assertThat(await((String) submit("cutout", key(), false).getBody().get("id")).get("status")).isEqualTo("succeeded");
        assertThat(CALLS.get()).isEqualTo(2);
        MODE = "DOWN"; CALLS.set(0);
        Map dead = await((String) submit("cutout", key(), false).getBody().get("id"));
        assertThat(dead.get("status")).isEqualTo("dead");
        assertThat(CALLS.get()).isEqualTo(3);
        assertThat(balance()).isEqualTo(9);              // first job charged, dead job refunded
    }

    @Test
    void creditsRunOutAndLedgerIsAppendOnly() {
        for (int i = 0; i < 10; i++) assertThat(submit("cutout", key(), false).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(submit("cutout", key(), false).getStatusCode()).isEqualTo(HttpStatus.PAYMENT_REQUIRED);
        assertThatThrownBy(() -> jdbc.update("update credit_ledger set amount = 1000")).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from credit_ledger")).hasMessageContaining("append-only");
    }

    @Test
    void killSwitchRefusesNewJobs() {
        var off = new ProviderRouter(List.of(), false, List.of("local"), List.of("local"));
        assertThatThrownBy(() -> off.pick("remove")).isInstanceOf(ApiException.class).hasMessageContaining("paused");
    }
}
