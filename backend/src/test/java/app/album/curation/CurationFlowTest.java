package app.album.curation;

import static org.assertj.core.api.Assertions.assertThat;

import app.album.identity.OtpSender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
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
        "app.ai.runner-enabled=false", "app.curation.runner-enabled=true", "app.curation.poll-ms=100"
    })
class CurationFlowTest {
    static final List<String[]> SENT = new ArrayList<>();
    static final ObjectMapper M = new ObjectMapper();
    /** Deterministic fake analysis: embedding direction derived from the image bytes. */
    static final Map<String, float[]> EMB = new HashMap<>();

    static float[] embFor(byte[] img) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(img);
            float[] e = new float[768];
            e[(h[0] & 0xFF) % 768] = 1f;
            e[(h[1] & 0xFF) % 768 + 0] += 0.2f;
            return e;
        } catch (Exception ex) { throw new IllegalStateException(ex); }
    }

    @TestConfiguration
    static class Config {
        @Bean @Primary OtpSender capturing() { return (p, c) -> SENT.add(new String[] {p, c}); }

        @Bean @Primary PhotoAnalyzer stub() {
            return new PhotoAnalyzer() {
                public JsonNode analyze(byte[] image) {
                    float[] e = embFor(image);
                    synchronized (EMB) { EMB.put(Arrays.toString(e), e); }
                    ObjectNode n = M.createObjectNode();
                    var arr = n.putArray("embedding"); for (float f : e) arr.add(f);
                    n.put("phash", String.format("%016x", new Random(image.length).nextLong()));
                    n.put("sharpness", 2.6); n.putNull("face_sharpness"); n.put("brightness", 0.5);
                    n.put("clipped_dark", 0.01); n.put("clipped_bright", 0.01); n.put("faces", 1); n.put("eyes_checked", 1); n.put("eyes_closed", 0);
                    n.put("aesthetic", 0.003); n.put("model", "stub");
                    n.putArray("moments").addObject().put("id", "cake").put("score", 0.1);
                    n.putArray("palette").addObject().put("hex", "#c92a2a").put("weight", 1.0);
                    return n;
                }
                public float[] embedText(String text) {
                    synchronized (EMB) { return EMB.values().iterator().next(); }  // "matches" one analysed photo exactly
                }
            };
        }
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    String token, albumId;
    List<String> assetIds = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        SENT.clear(); EMB.clear(); assetIds.clear();
        jdbc.execute("TRUNCATE curation_overrides, curation_drafts, asset_analysis, credit_ledger, ai_jobs, edit_heads, edit_versions, derivatives, assets, share_links, albums, sessions, otp_challenges, consents, events, users CASCADE");
        token = login("9876543210");
        albumId = (String) http.exchange("/api/v1/albums", HttpMethod.POST, new HttpEntity<>(Map.of("title", "T", "eventType", "birthday"), bearer(token)), Map.class).getBody().get("id");
    }

    String login(String phone) {
        http.postForEntity("/api/v1/auth/otp/request", Map.of("phone", phone, "attestAdult", true), Map.class);
        return (String) http.postForEntity("/api/v1/auth/otp/verify", Map.of("phone", phone, "code", SENT.get(SENT.size() - 1)[1]), Map.class).getBody().get("token");
    }

    HttpHeaders bearer(String t) { HttpHeaders h = new HttpHeaders(); h.setBearerAuth(t); return h; }

    void upload(String fixture) throws Exception {
        var body = new LinkedMultiValueMap<String, Object>();
        byte[] b = Files.readAllBytes(Path.of("src/test/resources/fixtures/" + fixture));
        body.add("file", new ByteArrayResource(b) { @Override public String getFilename() { return fixture; } });
        HttpHeaders h = bearer(token); h.setContentType(MediaType.MULTIPART_FORM_DATA);
        assetIds.add((String) http.exchange("/api/v1/albums/" + albumId + "/assets", HttpMethod.POST, new HttpEntity<>(body, h), Map.class).getBody().get("id"));
    }

    ResponseEntity<Map> call(HttpMethod m, String path, Object body) {
        return http.exchange("/api/v1/albums/" + albumId + path, m, new HttpEntity<>(body, bearer(token)), Map.class);
    }

    void awaitAnalysed(int n) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Map p = (Map) call(HttpMethod.GET, "/draft", null).getBody().get("progress");
            if ((Integer) p.get("analyzed") == n) return;
            Thread.sleep(100);
        }
        throw new AssertionError("analysis did not finish: " + jdbc.queryForList("select status, error from asset_analysis"));
    }

    @Test
    void draftLifecycleOverridesAcceptAndSearch() throws Exception {
        for (String f : List.of("sample.jpg", "sample.png", "sample.heic")) upload(f);
        // Asking too early is answered honestly with progress, not a half-made album.
        ResponseEntity<Map> early = call(HttpMethod.POST, "/draft", Map.of());
        assertThat(early.getStatusCode().value()).isIn(202, 200);

        awaitAnalysed(3);
        assertThat(jdbc.queryForObject("select count(*) from asset_analysis where embedding is not null", Integer.class)).isEqualTo(3);
        Map s = call(HttpMethod.POST, "/draft", Map.of()).getBody();
        assertThat(s.get("status")).isEqualTo("draft");
        Map draft = (Map) s.get("draft");
        assertThat(((Map) draft.get("stats")).get("total")).isEqualTo(3);
        // Regression: face_sharpness NULL (no face) must not be read as 0.0 => "blurry".
        assertThat(((Map) draft.get("stats")).get("blurry")).isEqualTo(0);
        assertThat(draft.get("algorithm")).isEqualTo("curate-v1");
        List<Map> chapters = (List<Map>) draft.get("chapters");
        assertThat(chapters.get(0).get("title")).isEqualTo("Cake time");
        assertThat((List<?>) draft.get("pages")).isNotEmpty();

        // Family story: nothing until the host accepts.
        String rt = (String) ((List<Map>) http.exchange("/api/v1/albums/" + albumId + "/links", HttpMethod.GET, new HttpEntity<>(bearer(token)), List.class).getBody())
            .stream().filter(l -> l.get("kind").equals("receive")).findFirst().get().get("token");
        assertThat(http.getForObject("/api/v1/receive/" + rt, Map.class).get("story")).isNull();

        // Host removes a photo, then accepts. Both are recorded for instrumentation/evaluation.
        String victim = assetIds.get(0);
        Map after = call(HttpMethod.POST, "/draft/overrides", Map.of("assetId", victim, "action", "exclude")).getBody();
        assertThat((Integer) after.get("version")).isEqualTo(2);
        List<Map> aside = (List<Map>) ((Map) after.get("draft")).get("setAside");
        assertThat(aside).anySatisfy(a -> { assertThat(a.get("assetId")).isEqualTo(victim); assertThat(a.get("reason")).isEqualTo("removed_by_you"); });
        Map acc = call(HttpMethod.POST, "/draft/accept", Map.of()).getBody();
        assertThat(acc.get("status")).isEqualTo("accepted");
        assertThat(jdbc.queryForObject("select count(*) from events where name = 'curation_changed'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select props->>'host_changes' from events where name = 'curation_accepted'", String.class)).isEqualTo("1");
        Map story = (Map) http.getForObject("/api/v1/receive/" + rt, Map.class).get("story");
        assertThat(story).isNotNull();
        List<String> storyIds = ((List<Map>) story.get("chapters")).stream().flatMap(c -> ((List<String>) c.get("photos")).stream()).toList();
        assertThat(storyIds).doesNotContain(victim).isNotEmpty();      // the photo the host removed is not in the family story
        assertThat(story.get("picked")).isEqualTo(storyIds.size());

        // Media URLs for the draft are signed and work.
        Map<String, Map<String, String>> media = call(HttpMethod.GET, "/draft/media", null).getBody();
        assertThat(media).hasSize(3);
        assertThat(http.getForEntity(media.values().iterator().next().get("thumb"), byte[].class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Search: pgvector cosine ordering; the exact-match photo comes first with score ~1.
        List<Map> hits = http.exchange("/api/v1/albums/" + albumId + "/search?q=cake", HttpMethod.GET, new HttpEntity<>(bearer(token)), List.class).getBody();
        assertThat(hits).hasSize(3);
        assertThat((Double) hits.get(0).get("score")).isGreaterThan(0.99);
        assertThat((Double) hits.get(0).get("score")).isGreaterThanOrEqualTo((Double) hits.get(1).get("score"));
    }

    @Test
    void othersCannotSeeOrSearch() throws Exception {
        upload("sample.jpg");
        String other = login("9123456780");
        assertThat(http.exchange("/api/v1/albums/" + albumId + "/draft", HttpMethod.GET, new HttpEntity<>(bearer(other)), Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange("/api/v1/albums/" + albumId + "/search?q=x", HttpMethod.GET, new HttpEntity<>(bearer(other)), Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange("/api/v1/albums/" + albumId + "/draft", HttpMethod.POST, new HttpEntity<>(Map.of()), Map.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
