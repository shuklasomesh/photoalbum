package app.album.curation;

import app.album.common.ApiException;
import app.album.curation.CurationEngine.*;
import app.album.events.EventLogger;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class CurationService {
    public record Progress(int total, int analyzed, int failed) {
        public boolean complete() { return analyzed + failed >= total; }
    }
    public record DraftState(String status, int version, Progress progress, Draft draft, OffsetDateTime acceptedAt) {}
    public record Hit(UUID assetId, double score) {}

    private final JdbcClient jdbc;
    private final PhotoAnalyzer analyzer;
    private final EventLogger events;
    private final CurationEngine engine = new CurationEngine(Params.defaults());
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    public CurationService(JdbcClient jdbc, PhotoAnalyzer analyzer, EventLogger events) {
        this.jdbc = jdbc; this.analyzer = analyzer; this.events = events;
    }

    public Progress progress(UUID albumId) {
        return jdbc.sql("""
                SELECT count(*)::int AS total,
                  count(*) FILTER (WHERE x.status = 'done')::int AS analyzed,
                  count(*) FILTER (WHERE x.status = 'failed' OR a.proxy_status = 'failed')::int AS failed
                FROM assets a LEFT JOIN asset_analysis x ON x.asset_id = a.id
                WHERE a.album_id = ? AND a.deleted_at IS NULL""").param(albumId).query(Progress.class).single();
    }

    public DraftState get(UUID albumId) {
        Progress pr = progress(albumId);
        return jdbc.sql("SELECT status, version, draft::text AS draft, accepted_at FROM curation_drafts WHERE album_id = ?").param(albumId)
            .query((rs, i) -> new DraftState(rs.getString(1), rs.getInt(2), pr, read(rs.getString(3)),
                rs.getObject(4, OffsetDateTime.class))).optional()
            .orElse(new DraftState("none", 0, pr, null, null));
    }

    /** Builds (or rebuilds) the draft from all analysed photos plus host overrides. */
    public DraftState generate(UUID albumId, UUID userId) {
        Progress pr = progress(albumId);
        if (pr.total() == 0) throw new ApiException(HttpStatus.CONFLICT, "no_photos", "Add some photos first");
        if (!pr.complete()) throw new ApiException(HttpStatus.ACCEPTED, "analysing", "Still looking at your photos: " + pr.analyzed() + " of " + pr.total());
        List<Photo> photos = load(albumId);
        Set<UUID> inc = new HashSet<>(), exc = new HashSet<>();
        jdbc.sql("SELECT asset_id, action FROM curation_overrides WHERE album_id = ?").param(albumId)
            .query((rs, i) -> (rs.getString(2).equals("include") ? inc : exc).add((UUID) rs.getObject(1))).list();
        Draft d = engine.run(photos, inc, exc);
        String body = write(d);
        jdbc.sql("""
                INSERT INTO curation_drafts (album_id, status, algorithm, draft) VALUES (?, 'draft', ?, ?::jsonb)
                ON CONFLICT (album_id) DO UPDATE SET draft = EXCLUDED.draft, algorithm = EXCLUDED.algorithm, status = 'draft',
                  version = curation_drafts.version + 1, updated_at = now(), accepted_at = NULL""")
            .params(albumId, CurationEngine.ALGORITHM, body).update();
        events.log("curation_drafted", albumId, userId.toString(),
            "{\"total\":" + d.stats().total() + ",\"picked\":" + d.stats().picked() + ",\"set_aside\":" + d.stats().setAside() + "}");
        return get(albumId);
    }

    public DraftState override(UUID albumId, UUID userId, UUID assetId, String action) {
        if (!Set.of("include", "exclude", "clear").contains(action)) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_action", "Unknown action");
        if (action.equals("clear")) jdbc.sql("DELETE FROM curation_overrides WHERE album_id = ? AND asset_id = ?").params(albumId, assetId).update();
        else jdbc.sql("""
                INSERT INTO curation_overrides (album_id, asset_id, action) VALUES (?, ?, ?)
                ON CONFLICT (album_id, asset_id) DO UPDATE SET action = EXCLUDED.action, created_at = now()""").params(albumId, assetId, action).update();
        events.log("curation_changed", albumId, userId.toString(), "{\"action\":\"" + action + "\"}");
        return generate(albumId, userId);
    }

    public DraftState accept(UUID albumId, UUID userId) {
        int n = jdbc.sql("UPDATE curation_drafts SET status = 'accepted', accepted_at = now() WHERE album_id = ?").param(albumId).update();
        if (n == 0) throw new ApiException(HttpStatus.CONFLICT, "no_draft", "Make a draft first");
        int changes = jdbc.sql("SELECT count(*) FROM curation_overrides WHERE album_id = ?").param(albumId).query(Integer.class).single();
        DraftState s = get(albumId);
        events.log("curation_accepted", albumId, userId.toString(),
            "{\"picked\":" + s.draft().stats().picked() + ",\"host_changes\":" + changes + ",\"version\":" + s.version() + "}");
        return s;
    }

    /** Semantic search within one album (English or Hindi text) via SigLIP 2 + pgvector cosine distance. */
    public List<Hit> search(UUID albumId, String q, int limit) {
        if (q == null || q.isBlank() || q.length() > 200) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_query", "Type what you are looking for");
        float[] e;
        try { e = analyzer.embedText(q); }
        catch (Exception ex) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "search_unavailable", "Search is unavailable right now"); }
        return jdbc.sql("""
                SELECT x.asset_id, 1 - (x.embedding <=> ?::vector) AS score
                FROM asset_analysis x JOIN assets a ON a.id = x.asset_id
                WHERE a.album_id = ? AND a.deleted_at IS NULL AND x.status = 'done'
                ORDER BY x.embedding <=> ?::vector LIMIT ?""")
            .params(vec(e), albumId, vec(e), Math.min(Math.max(limit, 1), 60))
            .query((rs, i) -> new Hit((UUID) rs.getObject(1), Math.round(rs.getDouble(2) * 1000) / 1000.0)).list();
    }

    private List<Photo> load(UUID albumId) {
        return jdbc.sql("""
                SELECT a.id, COALESCE(a.taken_at, a.created_at) AS t, (a.taken_at IS NOT NULL) AS known, COALESCE(a.width, 1) AS w, COALESCE(a.height, 1) AS h, x.embedding::text AS emb,
                  x.phash, x.sharpness, x.face_sharpness, x.brightness, x.clipped_dark, x.clipped_bright, x.faces, x.eyes_checked, x.eyes_closed,
                  x.aesthetic, x.moments::text AS moments, x.palette::text AS palette
                FROM assets a JOIN asset_analysis x ON x.asset_id = a.id
                WHERE a.album_id = ? AND a.deleted_at IS NULL AND x.status = 'done'""").param(albumId)
            .query((rs, i) -> {
                List<Moment> moments = new ArrayList<>();
                for (JsonNode m : tree(rs.getString("moments"))) moments.add(new Moment(m.get("id").asText(), m.get("score").asDouble()));
                List<Swatch> palette = new ArrayList<>();
                for (JsonNode s : tree(rs.getString("palette"))) palette.add(new Swatch(s.get("hex").asText(), s.get("weight").asDouble()));
                // Read the nullable column on its own: rs.wasNull() reports on the LAST column read. (Calling it after
                // another getter turned "no face" into face_sharpness = 0.0 and marked every face-less photo blurry.)
                double fsRaw = rs.getDouble("face_sharpness");
                Double faceSharp = rs.wasNull() ? null : fsRaw;   // wasNull() checked immediately after ITS getter
                return new Photo((UUID) rs.getObject("id"), rs.getObject("t", OffsetDateTime.class).toInstant(), rs.getBoolean("known"), rs.getInt("w"), rs.getInt("h"),
                    parseVec(rs.getString("emb")), rs.getLong("phash"), rs.getDouble("sharpness"), faceSharp,
                    rs.getDouble("brightness"), rs.getDouble("clipped_dark"), rs.getDouble("clipped_bright"), rs.getInt("faces"),
                    rs.getInt("eyes_checked"), rs.getInt("eyes_closed"), rs.getDouble("aesthetic"), moments, palette);
            }).list();
    }

    private JsonNode tree(String s) { try { return json.readTree(s); } catch (Exception e) { throw new IllegalStateException(e); } }
    private String write(Draft d) { try { return json.writeValueAsString(d); } catch (Exception e) { throw new IllegalStateException(e); } }
    private Draft read(String s) { try { return json.readValue(s, Draft.class); } catch (Exception e) { throw new IllegalStateException(e); } }

    static String vec(float[] e) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < e.length; i++) { if (i > 0) sb.append(','); sb.append(e[i]); }
        return sb.append(']').toString();
    }

    static float[] parseVec(String s) {
        String[] parts = s.substring(1, s.length() - 1).split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i]);
        return out;
    }
}
