package app.album.albums;

import app.album.common.ApiException;
import app.album.events.EventLogger;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AlbumService {
    public record AlbumSummary(UUID id, String title, String eventType, OffsetDateTime createdAt,
                               OffsetDateTime expiresAt, int photoCount, int guestCount) {}
    public record Link(UUID id, String kind, OffsetDateTime createdAt, OffsetDateTime revokedAt) {}
    public record LinkInfo(UUID linkId, UUID albumId, String albumTitle) {}

    public static final Set<String> EVENT_TYPES = Set.of("birthday", "wedding", "family", "other");
    private static final String SUMMARY_SQL = """
        SELECT a.id, a.title, a.event_type, a.created_at, a.expires_at,
          (SELECT count(*) FROM assets s WHERE s.album_id = a.id AND s.deleted_at IS NULL)::int AS photo_count,
          (SELECT count(DISTINCT s.guest_id) FROM assets s WHERE s.album_id = a.id AND s.deleted_at IS NULL)::int AS guest_count
        FROM albums a""";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final LinkTokens tokens;
    private final EventLogger events;
    private final Duration ttl;

    public AlbumService(JdbcClient jdbc, TransactionTemplate tx, LinkTokens tokens, EventLogger events,
                        @Value("${app.album.ttl-days}") long ttlDays) {
        this.jdbc = jdbc; this.tx = tx; this.tokens = tokens; this.events = events; this.ttl = Duration.ofDays(ttlDays);
    }

    public UUID create(UUID ownerId, String title, String eventType) {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty() || t.length() > 80) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_title", "Title must be 1-80 characters");
        if (!EVENT_TYPES.contains(eventType)) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_event_type", "Unknown event type");
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            jdbc.sql("INSERT INTO albums (id, owner_id, title, event_type, expires_at) VALUES (?, ?, ?, ?, ?)")
                .params(id, ownerId, t, eventType, Timestamp.from(Instant.now().plus(ttl))).update();
            insertLink(id, "contribute");
            insertLink(id, "receive");
        });
        events.log("album_created", id, ownerId.toString(), "{\"event_type\":\"" + eventType + "\"}");
        return id;
    }

    public List<AlbumSummary> list(UUID ownerId) {
        return jdbc.sql(SUMMARY_SQL + " WHERE a.owner_id = ? AND a.deleted_at IS NULL ORDER BY a.created_at DESC")
            .param(ownerId).query(AlbumSummary.class).list();
    }

    /** Owner-scoped fetch. Another user's album looks identical to a missing one (404). */
    public AlbumSummary requireOwned(UUID ownerId, UUID albumId) {
        return jdbc.sql(SUMMARY_SQL + " WHERE a.id = ? AND a.owner_id = ? AND a.deleted_at IS NULL")
            .params(albumId, ownerId).query(AlbumSummary.class).optional()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found", "Album not found"));
    }

    public List<Link> links(UUID albumId) {
        return jdbc.sql("SELECT id, kind, created_at, revoked_at FROM share_links WHERE album_id = ? ORDER BY created_at")
            .param(albumId).query(Link.class).list();
    }

    public UUID insertLink(UUID albumId, String kind) {
        if (!kind.equals("contribute") && !kind.equals("receive")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_kind", "Unknown link kind");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO share_links (id, album_id, kind) VALUES (?, ?, ?)").params(id, albumId, kind).update();
        return id;
    }

    public void revokeLink(UUID albumId, UUID linkId) {
        int n = jdbc.sql("UPDATE share_links SET revoked_at = now() WHERE id = ? AND album_id = ? AND revoked_at IS NULL")
            .params(linkId, albumId).update();
        if (n == 0) throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Link not found");
    }

    public String token(UUID linkId) { return tokens.create(linkId); }

    /** Resolves a public capability token. Any failure is the same generic 404 (no probing signal). */
    public LinkInfo resolve(String token, String kind) {
        return tokens.parse(token).flatMap(linkId -> jdbc.sql("""
                SELECT l.id AS link_id, a.id AS album_id, a.title AS album_title
                FROM share_links l JOIN albums a ON a.id = l.album_id
                WHERE l.id = ? AND l.kind = ? AND l.revoked_at IS NULL
                  AND (l.expires_at IS NULL OR l.expires_at > now())
                  AND a.deleted_at IS NULL AND a.expires_at > now()""")
            .params(linkId, kind).query(LinkInfo.class).optional())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found", "This link is not available"));
    }
}
