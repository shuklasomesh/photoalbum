package app.album.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Generates thumb/view proxies with libvips (via tools/make_proxy.py) off the request thread. */
@Service
public class ProxyService {
    private static final Logger log = LoggerFactory.getLogger(ProxyService.class);

    private final JdbcClient jdbc;
    private final BlobStore blobs;
    private final ObjectMapper json = new ObjectMapper();
    private final String python, script;
    private final long timeoutSeconds;
    private final ExecutorService pool;

    public ProxyService(JdbcClient jdbc, BlobStore blobs,
                        @Value("${app.proxy.python}") String python,
                        @Value("${app.proxy.script}") String script,
                        @Value("${app.proxy.timeout-seconds}") long timeoutSeconds,
                        @Value("${app.proxy.threads}") int threads) {
        this.jdbc = jdbc; this.blobs = blobs; this.python = python; this.script = script;
        this.timeoutSeconds = timeoutSeconds; this.pool = Executors.newFixedThreadPool(threads);
    }

    @PreDestroy void shutdown() { pool.shutdown(); }

    /** Takes ownership of inputFile (deleted when done). Inside a transaction, starts only after COMMIT:
     *  otherwise the worker can run before the new asset row is visible and the preview is silently lost. */
    public void submit(UUID assetId, Path inputFile) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        if (status == STATUS_COMMITTED) start(assetId, inputFile);
                        else { try { Files.deleteIfExists(inputFile); } catch (Exception ignored) { } }
                    }
                });
            return;
        }
        start(assetId, inputFile);
    }

    private void start(UUID assetId, Path inputFile) {
        pool.submit(() -> {
            try {
                generate(assetId, inputFile);
            } finally {
                try { Files.deleteIfExists(inputFile); } catch (Exception ignored) { }
            }
        });
    }

    /** Result of running the libvips script: metadata plus stored blob keys per kind (thumb/view). */
    public record Proxies(JsonNode meta, java.util.Map<String, String> keys, java.util.Map<String, Long> sizes) {}

    /** Runs make_proxy.py and stores proxies under keyPrefix. Synchronous; caller picks the thread. */
    public Proxies makeProxies(Path input, String keyPrefix) throws Exception {
        Path out = Files.createTempDirectory("proxy-");
        try {
            Process p = new ProcessBuilder(python, script, input.toString(), out.toString()).start();
            byte[] stdout = p.getInputStream().readAllBytes();
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("proxy timeout");
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("proxy exit " + p.exitValue() + ": "
                    + new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
            }
            JsonNode meta = json.readTree(stdout);
            String ext = meta.path("alpha").asBoolean(false) ? "png" : "jpg";
            var keys = new java.util.LinkedHashMap<String, String>();
            var sizes = new java.util.LinkedHashMap<String, Long>();
            for (String kind : new String[] {"thumb", "view"}) {
                Path f = out.resolve(kind + "." + ext);
                String key = keyPrefix + "/" + kind + "." + ext;
                blobs.putIfAbsent(key, f);
                keys.put(kind, key);
                sizes.put(kind, Files.size(f));
            }
            return new Proxies(meta, keys, sizes);
        } finally {
            try (var s = Files.walk(out)) { s.sorted(Comparator.reverseOrder()).forEach(q -> q.toFile().delete()); }
            catch (Exception ignored) { }
        }
    }

    void generate(UUID assetId, Path input) {
        long start = System.nanoTime();
        try {
            Proxies px = makeProxies(input, "proxies/" + assetId);
            for (String kind : px.keys().keySet()) {
                jdbc.sql("""
                        INSERT INTO derivatives (id, asset_id, kind, blob_key, bytes) VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (asset_id, kind) DO NOTHING""")
                    .params(UUID.randomUUID(), assetId, kind, px.keys().get(kind), px.sizes().get(kind)).update();
            }
            JsonNode meta = px.meta();
            Timestamp taken = meta.hasNonNull("taken_at") ? Timestamp.from(Instant.parse(meta.get("taken_at").asText())) : null;
            jdbc.sql("UPDATE assets SET width = ?, height = ?, taken_at = ?, proxy_status = 'ready' WHERE id = ?")
                .params(meta.get("width").asInt(), meta.get("height").asInt(), taken, assetId).update();
            log.info("proxy ready asset={} ms={}", assetId, (System.nanoTime() - start) / 1_000_000);
        } catch (Exception e) {
            log.error("proxy failed asset={}: {}", assetId, e.getMessage());
            jdbc.sql("UPDATE assets SET proxy_status = 'failed' WHERE id = ?").param(assetId).update();
        }
    }
}
