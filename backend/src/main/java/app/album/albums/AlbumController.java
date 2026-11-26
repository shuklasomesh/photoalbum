package app.album.albums;

import app.album.common.ApiException;
import app.album.identity.SessionInterceptor;
import app.album.media.AssetService;
import app.album.media.MediaSigner;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Owner-only endpoints (Bearer session enforced by SessionInterceptor). */
@RestController
@RequestMapping("/api/v1/albums")
public class AlbumController {
    public record CreateAlbum(@NotBlank String title, @NotBlank String eventType) {}
    public record CreateLink(@NotBlank String kind) {}
    public record LinkView(UUID id, String kind, String token, OffsetDateTime createdAt, boolean revoked) {}
    public record AssetView(UUID id, String mime, long bytes, String uploaderKind, String proxyStatus,
                            OffsetDateTime createdAt, Integer width, Integer height, boolean edited, String source,
                            String thumbUrl, String viewUrl, String originalUrl) {}

    private final AlbumService albums;
    private final AssetService assets;
    private final MediaSigner signer;
    private final app.album.media.ZipStreamer zips;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;
    private final app.album.events.EventLogger events;

    public AlbumController(AlbumService albums, AssetService assets, MediaSigner signer, app.album.media.ZipStreamer zips,
                           org.springframework.jdbc.core.simple.JdbcClient jdbc, app.album.events.EventLogger events) {
        this.albums = albums; this.assets = assets; this.signer = signer; this.zips = zips; this.jdbc = jdbc; this.events = events;
    }

    private static UUID user(HttpServletRequest req) { return (UUID) req.getAttribute(SessionInterceptor.USER_ATTR); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AlbumService.AlbumSummary create(@Valid @RequestBody CreateAlbum body, HttpServletRequest req) {
        UUID id = albums.create(user(req), body.title(), body.eventType());
        return albums.requireOwned(user(req), id);
    }

    public record AlbumCard(UUID id, String title, String eventType, OffsetDateTime createdAt, int photoCount, int guestCount, String coverUrl) {}

    /** Album list with a signed cover thumbnail (latest ready photo). */
    @GetMapping
    public List<AlbumCard> list(HttpServletRequest req) {
        return albums.list(user(req)).stream().map(a -> {
            UUID cover = jdbc.sql("""
                    SELECT id FROM assets WHERE album_id = ? AND deleted_at IS NULL AND proxy_status = 'ready'
                    ORDER BY created_at DESC LIMIT 1""").param(a.id()).query(UUID.class).optional().orElse(null);
            return new AlbumCard(a.id(), a.title(), a.eventType(), a.createdAt(), a.photoCount(), a.guestCount(),
                cover == null ? null : signer.url(cover, "view"));
        }).toList();
    }

    @GetMapping("/{id}")
    public AlbumService.AlbumSummary get(@PathVariable UUID id, HttpServletRequest req) {
        return albums.requireOwned(user(req), id);
    }

    @GetMapping("/{id}/links")
    public List<LinkView> links(@PathVariable UUID id, HttpServletRequest req) {
        albums.requireOwned(user(req), id);
        return albums.links(id).stream()
            .map(l -> new LinkView(l.id(), l.kind(), albums.token(l.id()), l.createdAt(), l.revokedAt() != null)).toList();
    }

    @PostMapping("/{id}/links")
    @ResponseStatus(HttpStatus.CREATED)
    public LinkView createLink(@PathVariable UUID id, @Valid @RequestBody CreateLink body, HttpServletRequest req) {
        albums.requireOwned(user(req), id);
        UUID linkId = albums.insertLink(id, body.kind());
        return new LinkView(linkId, body.kind(), albums.token(linkId), OffsetDateTime.now(), false);
    }

    @DeleteMapping("/{id}/links/{linkId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID id, @PathVariable UUID linkId, HttpServletRequest req) {
        albums.requireOwned(user(req), id);
        albums.revokeLink(id, linkId);
    }

    @GetMapping("/{id}/assets")
    public List<AssetView> assets(@PathVariable UUID id, HttpServletRequest req) {
        albums.requireOwned(user(req), id);
        var edited = new java.util.HashSet<>(jdbc.sql(
                "SELECT h.asset_id FROM edit_heads h JOIN assets a ON a.id = h.asset_id WHERE a.album_id = ? AND h.head_id IS NOT NULL")
            .param(id).query(UUID.class).list());
        return assets.listAlbum(id).stream().map(a -> new AssetView(a.id(), a.mime(), a.bytes(), a.uploaderKind(),
            a.proxyStatus(), a.createdAt(), a.width(), a.height(), edited.contains(a.id()), a.source(),
            "ready".equals(a.proxyStatus()) ? signer.url(a.id(), "thumb") : null,
            "ready".equals(a.proxyStatus()) ? signer.url(a.id(), "view") : null,
            signer.url(a.id(), "original"))).toList();
    }

    public record RevealRequest(String at) {}
    public record CameraStatus(int shots, int guests, int waiting, java.time.OffsetDateTime nextDevelop, java.time.OffsetDateTime revealAt) {}

    @GetMapping("/{id}/camera")
    public CameraStatus camera(@PathVariable UUID id, HttpServletRequest req) {
        albums.requireOwned(user(req), id);
        return jdbc.sql("""
                SELECT count(a.id)::int AS shots, count(DISTINCT a.guest_id)::int AS guests,
                  count(a.id) FILTER (WHERE camera_develops_at(a.created_at, al.reveal_at) > now())::int AS waiting,
                  min(camera_develops_at(a.created_at, al.reveal_at)) FILTER (WHERE camera_develops_at(a.created_at, al.reveal_at) > now()) AS next_develop,
                  al.reveal_at
                FROM albums al LEFT JOIN assets a ON a.album_id = al.id AND a.source = 'camera' AND a.deleted_at IS NULL
                WHERE al.id = ? GROUP BY al.reveal_at""").param(id).query(CameraStatus.class).single();
    }

    /** Party Camera: develop every roll now ("now"), at a time (ISO-8601), or back to the default rule (null). */
    @PostMapping("/{id}/camera/reveal")
    public Map<String, Object> reveal(@PathVariable UUID id, @RequestBody RevealRequest body, HttpServletRequest req) {
        albums.requireOwned(user(req), id);
        java.time.OffsetDateTime at = body.at() == null ? null
            : body.at().equals("now") ? java.time.OffsetDateTime.now() : java.time.OffsetDateTime.parse(body.at());
        jdbc.sql("UPDATE albums SET reveal_at = ? WHERE id = ?").params(at, id).update();
        events.log("camera_reveal_set", id, user(req).toString(), "{}");
        return java.util.Collections.singletonMap("revealAt", at);
    }

    /** Export of originals: byte-identical, never re-encoded. */
    @GetMapping("/{id}/export")
    public org.springframework.http.ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> export(
            @PathVariable UUID id, HttpServletRequest req) {
        var album = albums.requireOwned(user(req), id);
        events.log("export_originals", id, user(req).toString(), "{\"count\":" + album.photoCount() + "}");
        return zips.originals(assets.listAlbum(id), "album-originals.zip");
    }

    @PostMapping(value = "/{id}/assets", consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    public AssetService.Asset upload(@PathVariable UUID id, @RequestPart("file") MultipartFile file,
                                     HttpServletRequest req) throws IOException {
        albums.requireOwned(user(req), id);
        if (file.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "empty_file", "Empty file");
        return assets.ingest(id, "owner", null, file.getInputStream()).asset();
    }
}
