package app.album.contribute;

import app.album.albums.AlbumService;
import app.album.common.ApiException;
import app.album.common.Hasher;
import app.album.events.EventLogger;
import app.album.media.AssetService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Zero-account contributor upload. Access = possession of the contribute link token. */
@RestController
@RequestMapping("/api/v1/contribute/{token}")
public class ContributeController {
    private static final Pattern GUEST_ID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    public record Attest(@NotBlank String guestId) {}

    private final AlbumService albums;
    private final AssetService assets;
    private final JdbcClient jdbc;
    private final Hasher hasher;
    private final EventLogger events;
    private final String textVersion;
    @Value("${app.camera.shots-per-roll:27}") private int shotsPerRoll;

    public ContributeController(AlbumService albums, AssetService assets, JdbcClient jdbc, Hasher hasher,
                                EventLogger events, @Value("${app.upload.uploader-text-version}") String textVersion) {
        this.albums = albums; this.assets = assets; this.jdbc = jdbc; this.hasher = hasher;
        this.events = events; this.textVersion = textVersion;
    }

    private static String guest(String raw) {
        if (raw == null || !GUEST_ID.matcher(raw).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_guest", "Invalid guest id");
        }
        return raw;
    }

    @GetMapping
    public Map<String, Object> info(@PathVariable String token) {
        return Map.of("albumTitle", albums.resolve(token, "contribute").albumTitle(), "attestationVersion", textVersion, "cameraShots", shotsPerRoll);
    }

    /** Logs the uploader attestation once per guest per album (DPDP evidence). */
    @PostMapping("/attest")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void attest(@PathVariable String token, @Valid @RequestBody Attest body, HttpServletRequest req) {
        var link = albums.resolve(token, "contribute");
        String guestId = guest(body.guestId());
        int n = jdbc.sql("""
                INSERT INTO consents (id, subject_ref, album_id, kind, text_version, ip_hash)
                VALUES (?, ?, ?, 'uploader_attestation', ?, ?) ON CONFLICT DO NOTHING""")
            .params(UUID.randomUUID(), guestId, link.albumId(), textVersion, hasher.hmac("ip", req.getRemoteAddr())).update();
        if (n == 1) events.log("guest_attested", link.albumId(), guestId, "{}");
    }

    @PostMapping(value = "/files", consumes = "multipart/form-data")
    public ResponseEntity<Map<String, Object>> upload(@PathVariable String token,
                                                      @RequestHeader("X-Guest-Id") String guestHeader,
                                                      @RequestPart("file") MultipartFile file) throws IOException {
        var link = albums.resolve(token, "contribute");
        String guestId = guest(guestHeader);
        Integer attested = jdbc.sql("""
                SELECT count(*) FROM consents WHERE subject_ref = ? AND album_id = ? AND kind = 'uploader_attestation'""")
            .params(guestId, link.albumId()).query(Integer.class).single();
        if (attested == 0) throw new ApiException(HttpStatus.FORBIDDEN, "attestation_required", "Please confirm before uploading");
        if (file.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "empty_file", "Empty file");
        var result = assets.ingest(link.albumId(), "guest", guestId, file.getInputStream());
        return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
            .body(Map.of("id", result.asset().id(), "duplicate", result.duplicate()));
    }
}
