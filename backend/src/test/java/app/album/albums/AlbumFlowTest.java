package app.album.albums;

import static org.assertj.core.api.Assertions.assertThat;

import app.album.identity.OtpSender;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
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
import org.springframework.util.MultiValueMap;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5433/albums_test}",
        "spring.datasource.username=${TEST_DB_USER:postgres}",
        "spring.datasource.password=${TEST_DB_PASSWORD:}",
        "app.ai.runner-enabled=false", "app.curation.runner-enabled=false",
        "app.storage.local-dir=target/test-blobs"
    })
class AlbumFlowTest {

    static final List<String[]> SENT = new ArrayList<>();

    @TestConfiguration
    static class Capture {
        @Bean @Primary
        OtpSender capturing() { return (phone, code) -> SENT.add(new String[] {phone, code}); }
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;

    byte[] jpg, png, heic;

    @BeforeEach
    void setUp() throws IOException {
        SENT.clear();
        jdbc.execute("TRUNCATE curation_overrides, curation_drafts, asset_analysis, derivatives, assets, share_links, albums, sessions, otp_challenges, consents, events, users CASCADE");
        Path f = Path.of("src/test/resources/fixtures");
        jpg = Files.readAllBytes(f.resolve("sample.jpg"));
        png = Files.readAllBytes(f.resolve("sample.png"));
        heic = Files.readAllBytes(f.resolve("sample.heic"));
    }

    // ---- helpers ----
    String login(String phone) {
        http.postForEntity("/api/v1/auth/otp/request", Map.of("phone", phone, "attestAdult", true), Map.class);
        String code = SENT.get(SENT.size() - 1)[1];
        return (String) http.postForEntity("/api/v1/auth/otp/verify", Map.of("phone", phone, "code", code), Map.class)
            .getBody().get("token");
    }

    HttpHeaders bearer(String token) { HttpHeaders h = new HttpHeaders(); h.setBearerAuth(token); return h; }

    @SuppressWarnings("unchecked")
    Map<String, Object> createAlbum(String token) {
        return http.exchange("/api/v1/albums", HttpMethod.POST,
            new HttpEntity<>(Map.of("title", "Riya's 5th Birthday", "eventType", "birthday"), bearer(token)), Map.class).getBody();
    }

    @SuppressWarnings("unchecked")
    String linkToken(String token, String albumId, String kind) {
        List<Map<String, Object>> links = http.exchange("/api/v1/albums/" + albumId + "/links", HttpMethod.GET,
            new HttpEntity<>(bearer(token)), List.class).getBody();
        return (String) links.stream().filter(l -> kind.equals(l.get("kind")) && !(Boolean) l.get("revoked"))
            .findFirst().orElseThrow().get("token");
    }

    ResponseEntity<Map> upload(String path, byte[] data, String guestId) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new ByteArrayResource(data) { @Override public String getFilename() { return "x.jpg"; } });
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (guestId != null) h.set("X-Guest-Id", guestId);
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
    }

    void attest(String ctoken, String guestId) {
        ResponseEntity<Void> r = http.postForEntity("/api/v1/contribute/" + ctoken + "/attest", Map.of("guestId", guestId), Void.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> awaitProxies(String token, String albumId, int expected) throws InterruptedException {
        for (int i = 0; i < 80; i++) {
            List<Map<String, Object>> assets = http.exchange("/api/v1/albums/" + albumId + "/assets", HttpMethod.GET,
                new HttpEntity<>(bearer(token)), List.class).getBody();
            if (assets.size() == expected && assets.stream().allMatch(a -> "ready".equals(a.get("proxyStatus")))) return assets;
            Thread.sleep(250);
        }
        throw new AssertionError("proxies not ready; statuses=" + jdbc.queryForList("select proxy_status from assets"));
    }

    String newGuest() { return UUID.randomUUID().toString(); }

    // ---- tests ----
    @Test
    void ownerCreatesAlbumWithTwoLinks() {
        String t = login("9876543210");
        Map<String, Object> album = createAlbum(t);
        assertThat(album.get("title")).isEqualTo("Riya's 5th Birthday");
        assertThat(linkToken(t, (String) album.get("id"), "contribute")).hasSize(65);
        assertThat(linkToken(t, (String) album.get("id"), "receive")).hasSize(65);
    }

    @Test
    void guestUploadsEveryFormatProxiesAreMadeAndOriginalsAreUntouched() throws Exception {
        String t = login("9876543210");
        String albumId = (String) createAlbum(t).get("id");
        String ct = linkToken(t, albumId, "contribute");
        String guest = newGuest();

        // Not allowed before attestation.
        assertThat(upload("/api/v1/contribute/" + ct + "/files", jpg, guest).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        attest(ct, guest);
        attest(ct, guest); // idempotent

        assertThat(upload("/api/v1/contribute/" + ct + "/files", jpg, guest).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ResponseEntity<Map> again = upload("/api/v1/contribute/" + ct + "/files", jpg, guest);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody().get("duplicate")).isEqualTo(true);
        assertThat(upload("/api/v1/contribute/" + ct + "/files", png, guest).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(upload("/api/v1/contribute/" + ct + "/files", heic, guest).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // A fake photo is rejected by content, not by name.
        byte[] fake = Files.readAllBytes(Path.of("src/test/resources/fixtures/not-an-image.jpg"));
        assertThat(upload("/api/v1/contribute/" + ct + "/files", fake, guest).getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);

        List<Map<String, Object>> assets = awaitProxies(t, albumId, 3);

        // The JPEG fixture is stored rotated 90deg via EXIF; the view proxy must be upright (900x1200).
        Map<String, Object> jpegAsset = assets.stream().filter(a -> "image/jpeg".equals(a.get("mime"))).findFirst().orElseThrow();
        byte[] view = http.getForObject((String) jpegAsset.get("viewUrl"), byte[].class);
        var img = ImageIO.read(new ByteArrayInputStream(view));
        assertThat(img.getWidth()).isEqualTo(900);
        assertThat(img.getHeight()).isEqualTo(1200);
        // Proxies are metadata-stripped (no EXIF APP1 segment).
        assertThat(new String(view, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("Exif");

        // Thumbnails exist for HEIC too (the iPhone case).
        for (Map<String, Object> a : assets) {
            ResponseEntity<byte[]> thumb = http.getForEntity((String) a.get("thumbUrl"), byte[].class);
            assertThat(thumb.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(thumb.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        }

        // EXIF capture time was extracted.
        assertThat(jdbc.queryForObject("select count(*) from assets where taken_at is not null", Integer.class)).isEqualTo(1);

        // Originals are byte-identical to what was uploaded (immutable).
        String rt = linkToken(t, albumId, "receive");
        Map<String, Object> list = http.getForObject("/api/v1/receive/" + rt, Map.class);
        List<Map<String, Object>> items = (List<Map<String, Object>>) list.get("assets");
        assertThat(items).hasSize(3);
        assertThat(items.get(0).get("name")).isEqualTo("IMG_0001.jpg");
        List<byte[]> originals = new ArrayList<>();
        for (Map<String, Object> it : items) {
            originals.add(http.getForObject("/api/v1/receive/" + rt + "/assets/" + it.get("id") + "/original?download=true", byte[].class));
        }
        assertThat(originals).anySatisfy(b -> assertThat(b).isEqualTo(jpg));
        assertThat(originals).anySatisfy(b -> assertThat(b).isEqualTo(png));
        assertThat(originals).anySatisfy(b -> assertThat(b).isEqualTo(heic));
    }

    @Test
    void receiveZipContainsAllOriginals() throws Exception {
        String t = login("9876543210");
        String albumId = (String) createAlbum(t).get("id");
        String ct = linkToken(t, albumId, "contribute");
        String g = newGuest();
        attest(ct, g);
        upload("/api/v1/contribute/" + ct + "/files", jpg, g);
        upload("/api/v1/contribute/" + ct + "/files", png, g);
        awaitProxies(t, albumId, 2);
        byte[] zip = http.getForObject("/api/v1/receive/" + linkToken(t, albumId, "receive") + "/zip", byte[].class);
        List<byte[]> files = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) files.add(z.readAllBytes());
        }
        assertThat(files).hasSize(2);
        assertThat(files).anySatisfy(b -> assertThat(b).isEqualTo(jpg));
        assertThat(files).anySatisfy(b -> assertThat(b).isEqualTo(png));
    }

    @Test
    void uniqueGuestsAndInstrumentation() throws Exception {
        String t = login("9876543210");
        Map<String, Object> album = createAlbum(t);
        String albumId = (String) album.get("id");
        String ct = linkToken(t, albumId, "contribute");
        String g1 = newGuest(), g2 = newGuest();
        attest(ct, g1); attest(ct, g2);
        upload("/api/v1/contribute/" + ct + "/files", jpg, g1);
        upload("/api/v1/contribute/" + ct + "/files", png, g2);
        awaitProxies(t, albumId, 2);

        Map<String, Object> summary = http.exchange("/api/v1/albums/" + albumId, HttpMethod.GET, new HttpEntity<>(bearer(t)), Map.class).getBody();
        assertThat(summary.get("guestCount")).isEqualTo(2);
        assertThat(summary.get("photoCount")).isEqualTo(2);

        String rt = linkToken(t, albumId, "receive");
        HttpHeaders ua = new HttpHeaders();
        ua.set("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Version/17.0 Mobile/15E148 Safari/604.1");
        for (Map<String, Object> ev : List.<Map<String, Object>>of(Map.of("name", "receive_opened"), Map.of("name", "receive_first_save", "ms", 4200, "method", "share_sheet"))) {
            assertThat(http.exchange("/api/v1/receive/" + rt + "/events", HttpMethod.POST, new HttpEntity<>(ev, ua), Void.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        }
        assertThat(http.postForEntity("/api/v1/receive/" + rt + "/events", Map.of("name", "drop table"), Map.class).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(jdbc.queryForObject("select count(*) from events where name='guest_upload'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(distinct actor_ref) from events where name='guest_upload'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from events where name='album_created'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select props->>'ua' from events where name='receive_first_save'", String.class)).isEqualTo("ios-safari");
        assertThat(jdbc.queryForObject("select (props->>'ms')::int from events where name='receive_first_save'", Integer.class)).isEqualTo(4200);
    }

    @Test
    void accessControl() throws Exception {
        String owner = login("9876543210");
        String other = login("9123456780");
        String albumId = (String) createAlbum(owner).get("id");
        String ct = linkToken(owner, albumId, "contribute");
        String rt = linkToken(owner, albumId, "receive");

        // Another user cannot see the album, links or photos (404, same as missing).
        assertThat(http.exchange("/api/v1/albums/" + albumId, HttpMethod.GET, new HttpEntity<>(bearer(other)), Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange("/api/v1/albums/" + albumId + "/links", HttpMethod.GET, new HttpEntity<>(bearer(other)), String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // No session, no owner API.
        assertThat(http.getForEntity("/api/v1/albums", Map.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // A token only works for its own kind.
        assertThat(http.getForEntity("/api/v1/receive/" + ct, Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.getForEntity("/api/v1/contribute/" + rt, Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // A tampered token is rejected.
        String tampered = ct.substring(0, ct.length() - 1) + (ct.endsWith("0") ? "1" : "0");
        assertThat(http.getForEntity("/api/v1/contribute/" + tampered, Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // Bad guest id format.
        assertThat(upload("/api/v1/contribute/" + ct + "/files", jpg, "../../etc/passwd").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        // Bad media signature.
        assertThat(http.getForEntity("/api/v1/media/" + UUID.randomUUID() + "/thumb?exp=9999999999&sig=abc", Map.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Revoking the link kills access immediately.
        UUID linkId = jdbc.queryForObject("select id from share_links where kind='contribute'", UUID.class);
        http.exchange("/api/v1/albums/" + albumId + "/links/" + linkId, HttpMethod.DELETE, new HttpEntity<>(bearer(owner)), Void.class);
        assertThat(http.getForEntity("/api/v1/contribute/" + ct, Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void expiredAlbumLinksStopWorking() {
        String t = login("9876543210");
        String albumId = (String) createAlbum(t).get("id");
        String ct = linkToken(t, albumId, "contribute");
        assertThat(http.getForEntity("/api/v1/contribute/" + ct, Map.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        jdbc.update("update albums set expires_at = now() - interval '1 day'");
        assertThat(http.getForEntity("/api/v1/contribute/" + ct, Map.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
