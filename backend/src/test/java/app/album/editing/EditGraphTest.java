package app.album.editing;

import static org.assertj.core.api.Assertions.assertThat;

import app.album.identity.OtpSender;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipInputStream;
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
        "app.ai.runner-enabled=false", "app.curation.runner-enabled=false",
        "app.storage.local-dir=target/test-blobs"
    })
class EditGraphTest {
    static final List<String[]> SENT = new ArrayList<>();

    @TestConfiguration
    static class Capture {
        @Bean @Primary OtpSender capturing() { return (p, c) -> SENT.add(new String[] {p, c}); }
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    String owner, albumId, assetId, base;
    byte[] jpg;

    @BeforeEach
    void setUp() throws Exception {
        SENT.clear();
        jdbc.execute("TRUNCATE curation_overrides, curation_drafts, asset_analysis, edit_heads, edit_versions, derivatives, assets, share_links, albums, sessions, otp_challenges, consents, events, users CASCADE");
        jpg = Files.readAllBytes(Path.of("src/test/resources/fixtures/sample.jpg"));
        owner = login("9876543210");
        albumId = (String) http.exchange("/api/v1/albums", HttpMethod.POST,
            new HttpEntity<>(Map.of("title", "T", "eventType", "family"), bearer(owner)), Map.class).getBody().get("id");
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new ByteArrayResource(jpg) { @Override public String getFilename() { return "a.jpg"; } });
        HttpHeaders h = bearer(owner);
        h.setContentType(MediaType.MULTIPART_FORM_DATA);
        assetId = (String) http.exchange("/api/v1/albums/" + albumId + "/assets", HttpMethod.POST, new HttpEntity<>(body, h), Map.class)
            .getBody().get("id");
        base = "/api/v1/albums/" + albumId + "/assets/" + assetId + "/edits";
    }

    String login(String phone) {
        http.postForEntity("/api/v1/auth/otp/request", Map.of("phone", phone, "attestAdult", true), Map.class);
        return (String) http.postForEntity("/api/v1/auth/otp/verify",
            Map.of("phone", phone, "code", SENT.get(SENT.size() - 1)[1]), Map.class).getBody().get("token");
    }

    HttpHeaders bearer(String t) { HttpHeaders h = new HttpHeaders(); h.setBearerAuth(t); return h; }

    ResponseEntity<Map> call(String path, Object body) {
        return http.exchange(path, body == null ? HttpMethod.GET : HttpMethod.POST, new HttpEntity<>(body, bearer(owner)), Map.class);
    }

    ResponseEntity<Map> save(Object baseHead, List<Map<String, Object>> ops) {
        var b = new java.util.HashMap<String, Object>();
        b.put("baseHeadId", baseHead);
        b.put("ops", ops);
        return call(base, b);
    }

    static Map<String, Object> filter(String id, double s) { return Map.of("type", "filter", "id", id, "strength", s); }

    @Test
    void saveUndoRedoAndBranching() {
        Map s0 = call(base, null).getBody();
        assertThat(s0.get("headId")).isNull();
        assertThat((List<?>) s0.get("ops")).isEmpty();
        assertThat(s0.get("canUndo")).isEqualTo(false);

        Map s1 = save(null, List.of(filter("haldi", 0.8))).getBody();
        Map s2 = save(s1.get("headId"), List.of(filter("haldi", 0.8), Map.of("type", "adjust", "params", Map.of("exposure", 0.2)))).getBody();
        assertThat((List<?>) s2.get("ops")).hasSize(2);
        assertThat(s2.get("versionCount")).isEqualTo(2);

        Map u = call(base + "/undo", Map.of()).getBody();
        assertThat(u.get("headId")).isEqualTo(s1.get("headId"));
        assertThat(u.get("canRedo")).isEqualTo(true);

        Map r = call(base + "/redo", Map.of()).getBody();
        assertThat(r.get("headId")).isEqualTo(s2.get("headId"));

        // Branch: undo, then a new edit. Redo now follows the newest branch; old versions are kept.
        call(base + "/undo", Map.of());
        Map b = save(s1.get("headId"), List.of(filter("monsoon", 0.5))).getBody();
        assertThat(b.get("versionCount")).isEqualTo(3);
        call(base + "/undo", Map.of());
        assertThat(call(base + "/redo", Map.of()).getBody().get("headId")).isEqualTo(b.get("headId"));

        // Revert to original, then redo brings the edit back (nothing is ever lost).
        Map rv = call(base + "/revert", Map.of()).getBody();
        assertThat(rv.get("headId")).isNull();
        assertThat(rv.get("canRedo")).isEqualTo(true);
        assertThat(call(base + "/undo", Map.of()).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void staleBaseHeadIsRejected() {
        Map s1 = save(null, List.of(filter("haldi", 1))).getBody();
        save(s1.get("headId"), List.of(filter("chai", 1)));
        // Another tab still thinks s1 is the head.
        assertThat(save(s1.get("headId"), List.of(filter("noir", 1))).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(save(null, List.of(filter("noir", 1))).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void validationRejectsJunkAndAiNodes() {
        assertThat(save(null, List.of(Map.of("type", "ai", "model", "x"))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(Map.of("type", "ai", "task", "remove", "jobId", UUID.randomUUID().toString()))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(filter("not-a-preset", 1))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(filter("haldi", 5))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(Map.of("type", "adjust", "params", Map.of("evil", 1)))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(Map.of("type", "filter", "id", "haldi", "strength", 1, "script", "x"))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(Map.of("type", "crop", "aspect", "1:1", "zoom", 1, "x", 0, "y", 0, "rotate", 45, "straighten", 0, "flip", false))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(save(null, List.of(Map.of("type", "crop", "aspect", "4:5", "zoom", 1.5, "x", 0.2, "y", -0.1, "rotate", 90, "straighten", -3.5, "flip", true))).getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) tooMany.add(filter("haldi", 1));
        assertThat(save(call(base, null).getBody().get("headId"), tooMany).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void editsNeverTouchTheOriginalAndOthersCannotEdit() throws Exception {
        save(null, List.of(filter("noir", 1)));
        String other = login("9123456780");
        assertThat(http.exchange(base, HttpMethod.GET, new HttpEntity<>(bearer(other)), Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // Asset from another album through this album's path is also 404.
        assertThat(call("/api/v1/albums/" + albumId + "/assets/" + UUID.randomUUID() + "/edits", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Export: originals are byte-identical despite edits, and assets are marked edited.
        byte[] zip = http.exchange("/api/v1/albums/" + albumId + "/export", HttpMethod.GET, new HttpEntity<>(bearer(owner)), byte[].class).getBody();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            assertThat(z.getNextEntry().getName()).isEqualTo("IMG_0001.jpg");
            assertThat(z.readAllBytes()).isEqualTo(jpg);
        }
        List<Map<String, Object>> assets = http.exchange("/api/v1/albums/" + albumId + "/assets", HttpMethod.GET,
            new HttpEntity<>(bearer(owner)), List.class).getBody();
        assertThat(assets.get(0).get("edited")).isEqualTo(true);
        assertThat(http.exchange("/api/v1/albums/" + albumId + "/export", HttpMethod.GET, new HttpEntity<>(bearer(other)), String.class)
            .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
