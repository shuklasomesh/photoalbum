package app.album.ai;

import app.album.albums.AlbumService;
import app.album.common.ApiException;
import app.album.editing.EditService;
import app.album.identity.SessionInterceptor;
import app.album.media.AssetService;
import app.album.media.MediaServer;
import app.album.media.MediaSigner;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class AiController {
    private final AlbumService albums;
    private final AssetService assets;
    private final EditService edits;
    private final AiJobService jobs;
    private final CreditService credits;
    private final MediaSigner signer;
    private final MediaServer media;

    public AiController(AlbumService albums, AssetService assets, EditService edits, AiJobService jobs, CreditService credits,
                        MediaSigner signer, MediaServer media) {
        this.albums = albums; this.assets = assets; this.edits = edits; this.jobs = jobs; this.credits = credits;
        this.signer = signer; this.media = media;
    }

    private static UUID user(HttpServletRequest r) { return (UUID) r.getAttribute(SessionInterceptor.USER_ATTR); }

    /** Starts an AI edit on the photo's current base image (the original, or the last kept AI result). */
    @PostMapping(value = "/api/v1/albums/{albumId}/assets/{assetId}/ai", consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AiJobService.JobView submit(@PathVariable UUID albumId, @PathVariable UUID assetId, @RequestParam String task,
                                       @RequestPart(value = "mask", required = false) MultipartFile mask,
                                       @RequestHeader(value = "Idempotency-Key", required = false) String idem,
                                       HttpServletRequest req) throws IOException {
        albums.requireOwned(user(req), albumId);
        var asset = assets.getInAlbum(albumId, assetId);
        String baseSha = asset.sha256();
        UUID lastAi = lastAiJob(edits.state(assetId).ops());
        if (lastAi != null) baseSha = jobs.get(lastAi).outputSha();
        var job = jobs.submit(user(req), assetId, asset.sha256(), task, mask == null ? null : mask.getBytes(), idem, baseSha);
        return jobs.view(job);
    }

    @GetMapping("/api/v1/albums/{albumId}/assets/{assetId}/ai/{jobId}")
    public AiJobService.JobView status(@PathVariable UUID albumId, @PathVariable UUID assetId, @PathVariable UUID jobId, HttpServletRequest req) {
        albums.requireOwned(user(req), albumId);
        var j = jobs.get(jobId);
        if (!j.assetId().equals(assetId) || !j.userId().equals(user(req))) throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        return jobs.view(j);
    }

    @GetMapping("/api/v1/me/credits")
    public Map<String, Integer> credits(HttpServletRequest req) {
        return Map.of("balance", credits.balance(user(req)));
    }

    /** Signed media for frozen AI outputs (kind = ai-<jobId>-<view|thumb|full>). */
    @GetMapping("/api/v1/media-ai/{assetId}/{kind}")
    public ResponseEntity<InputStreamResource> output(@PathVariable UUID assetId, @PathVariable String kind,
                                                      @RequestParam long exp, @RequestParam String sig) {
        if (!signer.valid(assetId, kind, exp, sig)) throw new ApiException(HttpStatus.FORBIDDEN, "bad_signature", "Link expired");
        var m = java.util.regex.Pattern.compile("^ai-([0-9a-f-]{36})-(view|thumb|full)$").matcher(kind);
        if (!m.matches()) throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        String key = jobs.outputKey(assetId, UUID.fromString(m.group(1)), m.group(2));
        return media.stream(key, MediaServer.mimeOf(key), null);
    }

    static UUID lastAiJob(JsonNode ops) {
        UUID last = null;
        if (ops != null) for (JsonNode op : ops) if ("ai".equals(op.path("type").asText())) last = UUID.fromString(op.get("jobId").asText());
        return last;
    }
}
