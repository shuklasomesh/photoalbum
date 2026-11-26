package app.album.curation;

import app.album.albums.AlbumService;
import app.album.identity.SessionInterceptor;
import app.album.media.MediaSigner;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/** Owner-only: the auto-built album draft, host corrections, acceptance and semantic search. */
@RestController
@RequestMapping("/api/v1/albums/{albumId}")
public class CurationController {
    public record OverrideRequest(UUID assetId, String action) {}
    public record SearchHit(UUID assetId, double score, String thumbUrl) {}

    private final AlbumService albums;
    private final CurationService curation;
    private final MediaSigner signer;

    public CurationController(AlbumService albums, CurationService curation, MediaSigner signer) {
        this.albums = albums; this.curation = curation; this.signer = signer;
    }

    private UUID owner(UUID albumId, HttpServletRequest req) {
        UUID user = (UUID) req.getAttribute(SessionInterceptor.USER_ATTR);
        albums.requireOwned(user, albumId);
        return user;
    }

    @GetMapping("/draft")
    public CurationService.DraftState draft(@PathVariable UUID albumId, HttpServletRequest req) {
        owner(albumId, req);
        return curation.get(albumId);
    }

    @PostMapping("/draft")
    public CurationService.DraftState generate(@PathVariable UUID albumId, HttpServletRequest req) {
        return curation.generate(albumId, owner(albumId, req));
    }

    @PostMapping("/draft/overrides")
    public CurationService.DraftState override(@PathVariable UUID albumId, @RequestBody OverrideRequest body, HttpServletRequest req) {
        UUID user = owner(albumId, req);
        return curation.override(albumId, user, body.assetId(), body.action());
    }

    @PostMapping("/draft/accept")
    public CurationService.DraftState accept(@PathVariable UUID albumId, HttpServletRequest req) {
        return curation.accept(albumId, owner(albumId, req));
    }

    /** Signed thumbnail/view URLs for every photo in the draft (the draft itself stores only ids). */
    @GetMapping("/draft/media")
    public Map<UUID, Map<String, String>> media(@PathVariable UUID albumId, HttpServletRequest req) {
        owner(albumId, req);
        var s = curation.get(albumId);
        var out = new java.util.LinkedHashMap<UUID, Map<String, String>>();
        if (s.draft() == null) return out;
        java.util.Set<UUID> ids = new java.util.LinkedHashSet<>();
        s.draft().chapters().forEach(c -> ids.addAll(c.photos()));
        s.draft().setAside().forEach(a -> ids.add(a.assetId()));
        for (UUID id : ids) out.put(id, Map.of("thumb", signer.url(id, "thumb"), "view", signer.url(id, "view")));
        return out;
    }

    @GetMapping("/search")
    public List<SearchHit> search(@PathVariable UUID albumId, @RequestParam String q, @RequestParam(defaultValue = "24") int limit, HttpServletRequest req) {
        owner(albumId, req);
        return curation.search(albumId, q, limit).stream().map(h -> new SearchHit(h.assetId(), h.score(), signer.url(h.assetId(), "thumb"))).toList();
    }
}
