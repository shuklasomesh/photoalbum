package app.album.receive;

import app.album.albums.AlbumService;
import app.album.common.ApiException;
import app.album.common.UaClass;
import app.album.events.EventLogger;
import app.album.media.AssetService;
import app.album.media.ZipStreamer;
import app.album.media.MediaServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** One-screen receive flow for elders: access = possession of the receive link token. */
@RestController
@RequestMapping("/api/v1/receive/{token}")
public class ReceiveController {
    private static final Set<String> EVENT_NAMES = Set.of(
        "receive_opened", "receive_save_clicked", "receive_first_save", "receive_save_failed", "receive_zip_fallback",
        "story_opened", "story_completed");

    public record ReceiveEvent(String name, Long ms, String method) {}

    private final AlbumService albums;
    private final AssetService assets;
    private final MediaServer media;
    private final ZipStreamer zips;
    private final app.album.curation.CurationService curation;
    private final EventLogger events;
    private final ObjectMapper json = new ObjectMapper();

    public ReceiveController(AlbumService albums, AssetService assets, MediaServer media, ZipStreamer zips, EventLogger events,
                             app.album.curation.CurationService curation) {
        this.albums = albums; this.assets = assets; this.media = media; this.zips = zips; this.curation = curation; this.events = events;
    }

    private static String name(int index, AssetService.Asset a) { return ZipStreamer.name(index, a); }

    @GetMapping
    public Map<String, Object> list(@PathVariable String token) {
        var link = albums.resolve(token, "receive");
        List<AssetService.Asset> all = assets.listForFamily(link.albumId());
        List<Map<String, Object>> items = new java.util.ArrayList<>();
        long total = 0;
        for (int i = 0; i < all.size(); i++) {
            var a = all.get(i);
            total += a.bytes();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id()); m.put("name", name(i, a)); m.put("mime", a.mime()); m.put("bytes", a.bytes());
            m.put("thumbReady", "ready".equals(a.proxyStatus()));
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("albumTitle", link.albumTitle());
        out.put("count", items.size());
        out.put("totalBytes", total);
        out.put("assets", items);
        out.put("story", story(link.albumId(), all));
        return out;
    }

    /**
     * The curated album as a story, but only once the host has accepted it. Contains only photos the
     * family may see (no set-aside photos, no undeveloped camera shots).
     */
    private Map<String, Object> story(UUID albumId, List<AssetService.Asset> visible) {
        var st = curation.get(albumId);
        if (st.draft() == null || !"accepted".equals(st.status())) return null;
        java.util.Set<UUID> ok = new java.util.HashSet<>();
        for (var a : visible) ok.add(a.id());
        List<Map<String, Object>> chapters = new java.util.ArrayList<>();
        for (var c : st.draft().chapters()) {
            List<UUID> ids = c.picks().stream().map(app.album.curation.CurationEngine.Pick::assetId).filter(ok::contains).toList();
            if (ids.isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("title", c.title());
            m.put("photos", ids);
            chapters.add(m);
        }
        if (chapters.isEmpty()) return null;
        Map<String, Object> s = new LinkedHashMap<>();
        UUID cover = st.draft().cover();
        s.put("cover", cover != null && ok.contains(cover) ? cover : ((List<?>) chapters.get(0).get("photos")).get(0));
        s.put("theme", st.draft().theme());
        s.put("chapters", chapters);
        s.put("picked", chapters.stream().mapToInt(c -> ((List<?>) c.get("photos")).size()).sum());
        return s;
    }

    @GetMapping("/assets/{assetId}/{kind}")
    public ResponseEntity<InputStreamResource> asset(@PathVariable String token, @PathVariable UUID assetId,
                                                     @PathVariable String kind, @RequestParam(defaultValue = "false") boolean download) {
        var link = albums.resolve(token, "receive");
        var a = assets.getForFamily(link.albumId(), assetId);
        String dl = null;
        if (download && kind.equals("original")) {
            List<AssetService.Asset> all = assets.listForFamily(link.albumId());
            for (int i = 0; i < all.size(); i++) if (all.get(i).id().equals(assetId)) dl = name(i, a);
        }
        return media.serve(a, kind, dl);
    }

    /** Fallback for devices where the share sheet cannot take many files: all originals in one zip. */
    @GetMapping("/zip")
    public ResponseEntity<StreamingResponseBody> zip(@PathVariable String token) {
        var link = albums.resolve(token, "receive");
        return zips.originals(assets.listForFamily(link.albumId()), "photos.zip");
    }

    @PostMapping("/events")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void event(@PathVariable String token, @RequestBody ReceiveEvent e, HttpServletRequest req) throws IOException {
        var link = albums.resolve(token, "receive");
        if (e.name() == null || !EVENT_NAMES.contains(e.name())) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_event", "Unknown event");
        if (e.ms() != null && (e.ms() < 0 || e.ms() > 3_600_000L)) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_event", "Bad value");
        if (e.method() != null && !e.method().matches("^[a-z_]{1,20}$")) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_event", "Bad value");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("ua", UaClass.of(req.getHeader("User-Agent")));
        if (e.ms() != null) props.put("ms", e.ms());
        if (e.method() != null) props.put("method", e.method());
        events.log(e.name(), link.albumId(), null, json.writeValueAsString(props));
    }
}
