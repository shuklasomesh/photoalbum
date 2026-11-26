package app.album.curation;

import app.album.media.BlobStore;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Background analysis of every ready photo (same lease/retry pattern as AI jobs). Uses the 1600 px view proxy. */
@Service
public class AnalysisService {
    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);

    private final JdbcClient jdbc;
    private final BlobStore blobs;
    private final PhotoAnalyzer analyzer;
    private final boolean runnerEnabled;
    private final int maxAttempts = 3;

    public AnalysisService(JdbcClient jdbc, BlobStore blobs, PhotoAnalyzer analyzer, @Value("${app.curation.runner-enabled:true}") boolean runnerEnabled) {
        this.jdbc = jdbc; this.blobs = blobs; this.analyzer = analyzer; this.runnerEnabled = runnerEnabled;
    }

    @Scheduled(fixedDelayString = "${app.curation.poll-ms:500}")
    public void pump() {
        if (!runnerEnabled) return;
        jdbc.sql("""
                INSERT INTO asset_analysis (asset_id, status)
                SELECT a.id, 'pending' FROM assets a
                WHERE a.proxy_status = 'ready' AND a.deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM asset_analysis x WHERE x.asset_id = a.id)
                ON CONFLICT DO NOTHING""").update();
        for (int i = 0; i < 20; i++) {
            Optional<UUID> next = jdbc.sql("""
                    UPDATE asset_analysis SET status = 'running', attempts = attempts + 1, next_attempt_at = now() + interval '5 minutes'
                    WHERE asset_id = (SELECT asset_id FROM asset_analysis WHERE status IN ('pending', 'running') AND next_attempt_at <= now()
                                      ORDER BY next_attempt_at FOR UPDATE SKIP LOCKED LIMIT 1)
                    RETURNING asset_id""").query(UUID.class).optional();
            if (next.isEmpty()) return;
            process(next.get());
        }
    }

    void process(UUID assetId) {
        long t0 = System.currentTimeMillis();
        try {
            String key = jdbc.sql("SELECT blob_key FROM derivatives WHERE asset_id = ? AND kind = 'view'").param(assetId).query(String.class).single();
            byte[] img;
            try (InputStream in = blobs.open(key)) { img = in.readAllBytes(); }
            JsonNode r = analyzer.analyze(img);
            StringBuilder vec = new StringBuilder("[");
            JsonNode e = r.get("embedding");
            for (int i = 0; i < e.size(); i++) { if (i > 0) vec.append(','); vec.append(e.get(i).asDouble()); }
            vec.append(']');
            jdbc.sql("""
                    UPDATE asset_analysis SET status = 'done', embedding = ?::vector, phash = ?, sharpness = ?, face_sharpness = ?, brightness = ?,
                      clipped_dark = ?, clipped_bright = ?, faces = ?, eyes_checked = ?, eyes_closed = ?, aesthetic = ?, moments = ?::jsonb,
                      palette = ?::jsonb, model = ?, duration_ms = ?, error = NULL, analyzed_at = now()
                    WHERE asset_id = ?""")
                .params(vec.toString(), Long.parseUnsignedLong(r.get("phash").asText(), 16), r.get("sharpness").asDouble(),
                    r.get("face_sharpness").isNull() ? null : r.get("face_sharpness").asDouble(), r.get("brightness").asDouble(),
                    r.get("clipped_dark").asDouble(), r.get("clipped_bright").asDouble(), r.get("faces").asInt(),
                    r.path("eyes_checked").asInt(0), r.get("eyes_closed").asInt(), r.get("aesthetic").asDouble(),
                    r.get("moments").toString(), r.get("palette").toString(), r.path("model").asText("unknown"),
                    (int) (System.currentTimeMillis() - t0), assetId).update();
        } catch (Exception ex) {
            int attempts = jdbc.sql("SELECT attempts FROM asset_analysis WHERE asset_id = ?").param(assetId).query(Integer.class).single();
            boolean dead = attempts >= maxAttempts;
            log.warn("analysis failed asset={} attempt={} dead={}: {}", assetId, attempts, dead, ex.getMessage());
            jdbc.sql("UPDATE asset_analysis SET status = ?, error = ?, next_attempt_at = now() + make_interval(secs => ?) WHERE asset_id = ?")
                .params(dead ? "failed" : "pending", String.valueOf(ex.getMessage()), Math.pow(2, attempts), assetId).update();
        }
    }
}
