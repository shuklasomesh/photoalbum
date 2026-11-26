package app.album.camera;

import static org.assertj.core.api.Assertions.assertThat;

import app.album.identity.OtpSender;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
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
        "app.ai.runner-enabled=false", "app.curation.runner-enabled=false",
        "app.camera.shots-per-roll=3"
    })
class CameraTest {
    static final List<String[]> SENT = new ArrayList<>();

    @TestConfiguration
    static class Cfg { @Bean @Primary OtpSender capturing() { return (p, c) -> SENT.add(new String[] {p, c}); } }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    String owner, albumId, ct, rt;
    final String guest = UUID.randomUUID().toString();
    final Random rnd = new Random(1);

    @BeforeEach
    void setUp() {
        SENT.clear();
        jdbc.execute("TRUNCATE curation_overrides, curation_drafts, asset_analysis, credit_ledger, ai_jobs, edit_heads, edit_versions, derivatives, assets, share_links, albums, sessions, otp_challenges, consents, events, users CASCADE");
        http.postForEntity("/api/v1/auth/otp/request", Map.of("phone", "9876543210", "attestAdult", true), Map.class);
        owner = (String) http.postForEntity("/api/v1/auth/otp/verify", Map.of("phone", "9876543210", "code", SENT.get(0)[1]), Map.class).getBody().get("token");
        albumId = (String) http.exchange("/api/v1/albums", HttpMethod.POST, new HttpEntity<>(Map.of("title", "Sangeet", "eventType", "wedding"), bearer()), Map.class).getBody().get("id");
        List<Map> links = http.exchange("/api/v1/albums/" + albumId + "/links", HttpMethod.GET, new HttpEntity<>(bearer()), List.class).getBody();
        ct = (String) links.stream().filter(l -> l.get("kind").equals("contribute")).findFirst().get().get("token");
        rt = (String) links.stream().filter(l -> l.get("kind").equals("receive")).findFirst().get().get("token");
    }

    HttpHeaders bearer() { HttpHeaders h = new HttpHeaders(); h.setBearerAuth(owner); return h; }

    byte[] jpeg() throws Exception {
        BufferedImage im = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 64; x++) for (int y = 0; y < 48; y++) im.setRGB(x, y, rnd.nextInt());
        var o = new ByteArrayOutputStream(); ImageIO.write(im, "jpg", o); return o.toByteArray();
    }

    ResponseEntity<Map> shoot(String g) throws Exception {
        var body = new LinkedMultiValueMap<String, Object>();
        byte[] b = jpeg();
        body.add("file", new ByteArrayResource(b) { @Override public String getFilename() { return "shot.jpg"; } });
        HttpHeaders h = new HttpHeaders(); h.setContentType(MediaType.MULTIPART_FORM_DATA); h.set("X-Guest-Id", g);
        return http.exchange("/api/v1/contribute/" + ct + "/camera/shots", HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
    }

    Map roll(String g) {
        HttpHeaders h = new HttpHeaders(); h.set("X-Guest-Id", g);
        return http.exchange("/api/v1/contribute/" + ct + "/camera/roll", HttpMethod.GET, new HttpEntity<>(h), Map.class).getBody();
    }

    void attest(String g) { http.postForEntity("/api/v1/contribute/" + ct + "/attest", Map.of("guestId", g), Void.class); }

    @Test
    void rollIsLimitedHiddenUntilDevelopedThenRevealed() throws Exception {
        assertThat(shoot(guest).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);       // must tick consent first
        attest(guest);
        for (int i = 0; i < 3; i++) assertThat(shoot(guest).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ResponseEntity<Map> full = shoot(guest);
        assertThat(full.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(full.getBody().get("code")).isEqualTo("roll_full");

        Map r = roll(guest);
        assertThat(r.get("taken")).isEqualTo(3);
        assertThat(r.get("left")).isEqualTo(0);
        assertThat((List<?>) r.get("developed")).isEmpty();
        assertThat(r.get("waiting")).isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from assets where source = 'camera'", Integer.class)).isEqualTo(3);

        // Family cannot see undeveloped shots, not even by guessing the id.
        Map fam = http.getForObject("/api/v1/receive/" + rt, Map.class);
        assertThat(fam.get("count")).isEqualTo(0);
        String shotId = jdbc.queryForObject("select id::text from assets limit 1", String.class);
        assertThat(http.getForEntity("/api/v1/receive/" + rt + "/assets/" + shotId + "/thumb", Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.getForEntity("/api/v1/contribute/" + ct + "/camera/shots/" + shotId + "/thumb?g=" + guest, Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // The host always sees everything (needed to moderate).
        List<?> hostView = http.exchange("/api/v1/albums/" + albumId + "/assets", HttpMethod.GET, new HttpEntity<>(bearer()), List.class).getBody();
        assertThat(hostView).hasSize(3);

        // Host develops the rolls now.
        http.exchange("/api/v1/albums/" + albumId + "/camera/reveal", HttpMethod.POST, new HttpEntity<>(Map.of("at", "now"), bearer()), Map.class);
        Map after = roll(guest);
        assertThat((List<?>) after.get("developed")).hasSize(3);
        assertThat(after.get("waiting")).isEqualTo(0);
        assertThat(http.getForObject("/api/v1/receive/" + rt, Map.class).get("count")).isEqualTo(3);
        waitForProxies();
        String url = (String) ((Map) ((List<?>) after.get("developed")).get(0)).get("thumbUrl");
        assertThat(http.getForEntity(url, byte[].class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Another guest has an empty roll and cannot open my shots.
        String other = UUID.randomUUID().toString();
        assertThat(roll(other).get("taken")).isEqualTo(0);
        assertThat(http.getForEntity(url.replace(guest, other), Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(jdbc.queryForObject("select count(*) from events where name = 'camera_shot'", Integer.class)).isEqualTo(3);
    }

    void waitForProxies() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (jdbc.queryForObject("select count(*) from assets where proxy_status <> 'ready'", Integer.class) == 0) return;
            Thread.sleep(100);
        }
        throw new AssertionError("proxies not ready (would mean the after-commit hand-off is broken)");
    }

    @Test
    void developsAtNineTheMorningAfterIndiaTime() {
        String sql = "select to_char(camera_develops_at(?::timestamptz, null) at time zone 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI')";
        assertThat(jdbc.queryForObject(sql, String.class, "2026-11-22 23:00+05:30")).isEqualTo("2026-11-23 09:00"); // late night
        assertThat(jdbc.queryForObject(sql, String.class, "2026-11-23 02:30+05:30")).isEqualTo("2026-11-23 09:00"); // after midnight = same night
        assertThat(jdbc.queryForObject(sql, String.class, "2026-11-23 10:00+05:30")).isEqualTo("2026-11-24 09:00"); // daytime event
        assertThat(jdbc.queryForObject("select camera_develops_at(now(), '2030-01-01T00:00:00Z'::timestamptz) = '2030-01-01T00:00:00Z'::timestamptz", Boolean.class)).isTrue();
    }
}
