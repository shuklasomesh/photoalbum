package app.album.media;

import app.album.common.ApiException;
import app.album.events.EventLogger;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class AssetService {
    public record Asset(UUID id, UUID albumId, String sha256, String mime, long bytes, Integer width, Integer height,
                        String uploaderKind, String guestId, String proxyStatus, OffsetDateTime createdAt, String source) {}
    public record IngestResult(Asset asset, boolean duplicate) {}

    private final JdbcClient jdbc;
    private final BlobStore blobs;
    private final ProxyService proxies;
    private final EventLogger events;
    private final long maxBytes;
    private final int maxPerAlbum, maxPerGuest;

    public AssetService(JdbcClient jdbc, BlobStore blobs, ProxyService proxies, EventLogger events,
                        @Value("${app.upload.max-bytes}") long maxBytes,
                        @Value("${app.upload.max-assets-per-album}") int maxPerAlbum,
                        @Value("${app.upload.max-assets-per-guest}") int maxPerGuest) {
        this.jdbc = jdbc; this.blobs = blobs; this.proxies = proxies; this.events = events;
        this.maxBytes = maxBytes; this.maxPerAlbum = maxPerAlbum; this.maxPerGuest = maxPerGuest;
    }

    /** Streams to a temp file while hashing, sniffs the type, stores the immutable original, queues proxies. */
    public IngestResult ingest(UUID albumId, String uploaderKind, String guestId, InputStream in) throws IOException {
        return ingest(albumId, uploaderKind, guestId, in, "upload");
    }

    /** source = "upload" (from the gallery) or "camera" (Party Camera shot, hidden until it develops). */
    public IngestResult ingest(UUID albumId, String uploaderKind, String guestId, InputStream in, String source) throws IOException {
        Path tmp = Files.createTempFile("upload-", ".bin");
        boolean handedOff = false;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long total = 0;
            byte[] head = new byte[16];
            int headLen = 0;
            try (DigestInputStream din = new DigestInputStream(in, md);
                 var out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int r;
                while ((r = din.read(buf)) != -1) {
                    if (headLen < head.length) {
                        int c = Math.min(r, head.length - headLen);
                        System.arraycopy(buf, 0, head, headLen, c);
                        headLen += c;
                    }
                    total += r;
                    if (total > maxBytes) throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "file_too_large", "Photo is too large");
                    out.write(buf, 0, r);
                }
            }
            String mime = Sniffer.mime(head, headLen);
            if (total == 0 || mime == null) {
                throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_type", "Only JPEG, PNG, WebP and HEIC photos are supported");
            }
            String sha = HexFormat.of().formatHex(md.digest());

            var existing = findBySha(albumId, sha);
            if (existing != null) return new IngestResult(existing, true);

            int inAlbum = jdbc.sql("SELECT count(*) FROM assets WHERE album_id = ? AND deleted_at IS NULL")
                .param(albumId).query(Integer.class).single();
            if (inAlbum >= maxPerAlbum) throw new ApiException(HttpStatus.CONFLICT, "album_full", "This album is full");
            if (guestId != null) {
                int byGuest = jdbc.sql("SELECT count(*) FROM assets WHERE album_id = ? AND guest_id = ? AND deleted_at IS NULL")
                    .params(albumId, guestId).query(Integer.class).single();
                if (byGuest >= maxPerGuest) throw new ApiException(HttpStatus.CONFLICT, "guest_limit", "Upload limit reached");
            }

            blobs.putIfAbsent("originals/" + sha, tmp);
            UUID id = UUID.randomUUID();
            try {
                jdbc.sql("""
                        INSERT INTO assets (id, album_id, sha256, mime, bytes, uploader_kind, guest_id, source)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(id, albumId, sha, mime, total, uploaderKind, guestId, source).update();
            } catch (DuplicateKeyException race) {
                return new IngestResult(findBySha(albumId, sha), true);
            }
            proxies.submit(id, tmp);
            handedOff = true;
            events.log(guestId != null ? "guest_upload" : "owner_upload", albumId, guestId, "{\"bytes\":" + total + "}");
            return new IngestResult(get(id), false);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            if (!handedOff) Files.deleteIfExists(tmp);
        }
    }

    private Asset findBySha(UUID albumId, String sha) {
        return jdbc.sql("SELECT * FROM assets WHERE album_id = ? AND sha256 = ? AND deleted_at IS NULL")
            .params(albumId, sha).query(Asset.class).optional().orElse(null);
    }

    public Asset get(UUID id) {
        return jdbc.sql("SELECT * FROM assets WHERE id = ? AND deleted_at IS NULL").param(id).query(Asset.class).single();
    }

    public Asset getInAlbum(UUID albumId, UUID assetId) {
        return jdbc.sql("SELECT * FROM assets WHERE id = ? AND album_id = ? AND deleted_at IS NULL")
            .params(assetId, albumId).query(Asset.class).optional()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found"));
    }

    /** What family members (receive link) may see: everything except Party Camera shots that have not developed yet. */
    public List<Asset> listForFamily(UUID albumId) {
        return jdbc.sql("""
                SELECT a.* FROM assets a JOIN albums al ON al.id = a.album_id
                WHERE a.album_id = ? AND a.deleted_at IS NULL
                  AND (a.source <> 'camera' OR camera_develops_at(a.created_at, al.reveal_at) <= now())
                ORDER BY a.created_at, a.id""").param(albumId).query(Asset.class).list();
    }

    /** Same rule for a single photo: an undeveloped camera shot is "not found" for family links. */
    public Asset getForFamily(UUID albumId, UUID assetId) {
        return listForFamily(albumId).stream().filter(a -> a.id().equals(assetId)).findFirst()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found"));
    }

    public List<Asset> listAlbum(UUID albumId) {
        return jdbc.sql("SELECT * FROM assets WHERE album_id = ? AND deleted_at IS NULL ORDER BY created_at, id")
            .param(albumId).query(Asset.class).list();
    }

    public String derivativeKey(UUID assetId, String kind) {
        return jdbc.sql("SELECT blob_key FROM derivatives WHERE asset_id = ? AND kind = ?")
            .params(assetId, kind).query(String.class).optional().orElse(null);
    }
}
