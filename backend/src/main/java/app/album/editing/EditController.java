package app.album.editing;

import app.album.albums.AlbumService;
import app.album.identity.SessionInterceptor;
import app.album.media.AssetService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/** Owner-only edit graph endpoints (session enforced by SessionInterceptor on /api/v1/albums/**). */
@RestController
@RequestMapping("/api/v1/albums/{albumId}/assets/{assetId}/edits")
public class EditController {
    public record SaveRequest(UUID baseHeadId, JsonNode ops) {}
    /** Edit state plus what the client needs to render AI nodes: their labels and the base image to draw on. */
    public record View(UUID headId, JsonNode ops, boolean canUndo, boolean canRedo, int versionCount,
                       List<app.album.ai.AiJobService.JobView> ai, String baseViewUrl, String baseFullUrl, String baseMime) {}

    private final AlbumService albums;
    private final AssetService assets;
    private final EditService edits;
    private final app.album.ai.AiJobService jobs;

    public EditController(AlbumService albums, AssetService assets, EditService edits, app.album.ai.AiJobService jobs) {
        this.albums = albums; this.assets = assets; this.edits = edits; this.jobs = jobs;
    }

    private View view(EditService.State s) {
        List<app.album.ai.AiJobService.JobView> ai = new java.util.ArrayList<>();
        for (JsonNode op : s.ops()) if ("ai".equals(op.path("type").asText())) ai.add(jobs.view(jobs.get(UUID.fromString(op.get("jobId").asText()))));
        var last = ai.isEmpty() ? null : ai.get(ai.size() - 1);
        var lastJob = last == null ? null : jobs.get(last.id());
        return new View(s.headId(), s.ops(), s.canUndo(), s.canRedo(), s.versionCount(), ai,
            last == null ? null : last.viewUrl(), last == null ? null : last.fullUrl(), lastJob == null ? null : lastJob.outputMime());
    }

    private void authorize(UUID albumId, UUID assetId, HttpServletRequest req) {
        albums.requireOwned((UUID) req.getAttribute(SessionInterceptor.USER_ATTR), albumId);
        assets.getInAlbum(albumId, assetId);
    }

    @GetMapping
    public View get(@PathVariable UUID albumId, @PathVariable UUID assetId, HttpServletRequest req) {
        authorize(albumId, assetId, req);
        return view(edits.state(assetId));
    }

    @PostMapping
    public View save(@PathVariable UUID albumId, @PathVariable UUID assetId,
                                  @RequestBody SaveRequest body, HttpServletRequest req) {
        authorize(albumId, assetId, req);
        return view(edits.save(assetId, (UUID) req.getAttribute(SessionInterceptor.USER_ATTR), body.baseHeadId(), body.ops()));
    }

    @PostMapping("/undo")
    public View undo(@PathVariable UUID albumId, @PathVariable UUID assetId, HttpServletRequest req) {
        authorize(albumId, assetId, req);
        return view(edits.undo(assetId));
    }

    @PostMapping("/redo")
    public View redo(@PathVariable UUID albumId, @PathVariable UUID assetId, HttpServletRequest req) {
        authorize(albumId, assetId, req);
        return view(edits.redo(assetId));
    }

    @PostMapping("/revert")
    public View revert(@PathVariable UUID albumId, @PathVariable UUID assetId, HttpServletRequest req) {
        authorize(albumId, assetId, req);
        return view(edits.revert(assetId));
    }

    @GetMapping("/history")
    public List<EditService.Version> history(@PathVariable UUID albumId, @PathVariable UUID assetId, HttpServletRequest req) {
        authorize(albumId, assetId, req);
        return edits.history(assetId);
    }
}
