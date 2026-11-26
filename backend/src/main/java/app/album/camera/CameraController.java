package app.album.camera;

import app.album.albums.AlbumService;
import app.album.common.ApiException;
import app.album.events.EventLogger;
import app.album.media.AssetService;
import app.album.media.MediaServer;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * Party Camera: a disposable film camera in the guest's browser. Each guest gets a roll of N shots;
 * shots stay hidden from guests and family until they "develop" (9:00 IST next morning, or when the host says).
 * Access = contribute link token + the guest's random id (no account).
 */
@RestController
@RequestMapping("/api/v1/contribute/{token}/camera")
public class CameraController {
    private static final Pattern GUEST_ID = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private final AlbumService albums;
    private final AssetService assets;
    private final MediaServer media;
    private final JdbcClient jdbc;
    private final EventLogger events;
    private final int shotsPerRoll;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    public CameraController(AlbumService albums, AssetService assets, MediaServer media, JdbcClient jdbc, EventLogger events,
                            org.springframework.transaction.support.TransactionTemplate tx,
                            @Value("${app.camera.shots-per-roll:27}") int shotsPerRoll) {
        this.albums = albums; this.assets = assets; this.media = media; this.jdbc = jdbc; this.events = events; this.tx = tx; this.shotsPerRoll = shotsPerRoll;
    }

    private static String guest(String raw) {
        if (raw == null || !GUEST_ID.matcher(raw).matches()) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_guest", "Invalid guest id");
        return raw;
    }

    record Shot(UUID id, OffsetDateTime developsAt, boolean developed) {}

    private List<Shot> roll(UUID albumId, String guestId) {
        return jdbc.sql("""
                SELECT a.id, camera_develops_at(a.created_at, al.reveal_at) AS develops_at,
                       camera_develops_at(a.created_at, al.reveal_at) <= now() AS developed
                FROM assets a JOIN albums al ON al.id = a.album_id
                WHERE a.album_id = ? AND a.guest_id = ? AND a.source = 'camera' AND a.deleted_at IS NULL
                ORDER BY a.created_at, a.id""").params(albumId, guestId).query(Shot.class).list();
    }

    /** The guest's roll: how many shots are left, when they develop, and (once developed) the photos. */
    @GetMapping("/roll")
    public Map<String, Object> getRoll(@PathVariable String token, @RequestHeader("X-Guest-Id") String guestHeader) {
        var link = albums.resolve(token, "contribute");
        String guestId = guest(guestHeader);
        List<Shot> shots = roll(link.albumId(), guestId);
        // reveal_at is usually NULL: read it directly (Stream.findFirst() throws on a null element).
        List<OffsetDateTime> rows = jdbc.sql("SELECT reveal_at FROM albums WHERE id = ?").param(link.albumId())
            .query((rs, i) -> rs.getObject(1, OffsetDateTime.class)).list();
        OffsetDateTime albumReveal = rows.isEmpty() ? null : rows.get(0);
        OffsetDateTime next = shots.stream().filter(s -> !s.developed()).map(Shot::developsAt).min(OffsetDateTime::compareTo)
            .orElseGet(() -> albumReveal != null ? albumReveal
                : jdbc.sql("SELECT camera_develops_at(now(), NULL)").query(OffsetDateTime.class).single());
        List<Map<String, Object>> developed = new ArrayList<>();
        for (Shot s : shots) {
            if (!s.developed()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("thumbUrl", "/api/v1/contribute/" + token + "/camera/shots/" + s.id() + "/thumb?g=" + guestId);
            m.put("viewUrl", "/api/v1/contribute/" + token + "/camera/shots/" + s.id() + "/view?g=" + guestId);
            developed.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shotsPerRoll", shotsPerRoll);
        out.put("taken", shots.size());
        out.put("left", Math.max(0, shotsPerRoll - shots.size()));
        out.put("developsAt", next);
        out.put("developed", developed);
        out.put("waiting", shots.size() - developed.size());
        return out;
    }

    /** Takes one shot (an already-filtered JPEG from the browser camera). */
    @PostMapping(value = "/shots", consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> shoot(@PathVariable String token, @RequestHeader("X-Guest-Id") String guestHeader,
                                     @RequestPart("file") MultipartFile file) throws IOException {
        var link = albums.resolve(token, "contribute");
        String guestId = guest(guestHeader);
        Integer attested = jdbc.sql("SELECT count(*) FROM consents WHERE subject_ref = ? AND album_id = ? AND kind = 'uploader_attestation'")
            .params(guestId, link.albumId()).query(Integer.class).single();
        if (attested == 0) throw new ApiException(HttpStatus.FORBIDDEN, "attestation_required", "Please confirm before taking photos");
        // Serialize per guest so two quick taps cannot exceed the roll. Transaction-scoped lock: with a
        // connection pool, a session lock could be released on a different connection and leak forever.
        byte[] bytes = file.getBytes();
        Map<String, Object> result = tx.execute(st -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param("roll:" + link.albumId() + ":" + guestId).query(Object.class).list();
            if (roll(link.albumId(), guestId).size() >= shotsPerRoll) {
                throw new ApiException(HttpStatus.CONFLICT, "roll_full", "Your roll is finished");
            }
            try {
                var r = assets.ingest(link.albumId(), "guest", guestId, new java.io.ByteArrayInputStream(bytes), "camera");
                return Map.<String, Object>of("id", r.asset().id(), "left", Math.max(0, shotsPerRoll - roll(link.albumId(), guestId).size()));
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });
        events.log("camera_shot", link.albumId(), guestId, "{}");
        return result;
    }

    /** A developed shot from the guest's own roll. Undeveloped or someone else's: not found. */
    @GetMapping("/shots/{assetId}/{kind}")
    public ResponseEntity<InputStreamResource> shot(@PathVariable String token, @PathVariable UUID assetId, @PathVariable String kind,
                                                    @RequestParam("g") String guestParam) {
        var link = albums.resolve(token, "contribute");
        String guestId = guest(guestParam);
        if (!kind.equals("thumb") && !kind.equals("view")) throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        boolean mine = roll(link.albumId(), guestId).stream().anyMatch(s -> s.id().equals(assetId) && s.developed());
        if (!mine) throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        return media.serve(assets.getInAlbum(link.albumId(), assetId), kind, null);
    }
}
