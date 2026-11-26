package app.album.ai;

import app.album.common.ApiException;
import app.album.events.EventLogger;
import app.album.media.BlobStore;
import app.album.media.MediaSigner;
import app.album.media.ProxyService;
import jakarta.annotation.PreDestroy;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Async AI jobs on a Postgres-backed queue (SKIP LOCKED). Same contract as the SQS design in
 * ARCHITECTURE.md (idempotency keys, retries with backoff, dead-letter state, status polling),
 * so the transport can be swapped for SQS without changing callers.
 */
@Service
public class AiJobService {
    private static final Logger log = LoggerFactory.getLogger(AiJobService.class);

    public record Job(UUID id, String idempotencyKey, UUID userId, UUID assetId, String task, String provider, String model,
                      String status, int attempts, String inputSha, String maskKey, String outputSha, String outputMime,
                      int credits, Long costMicros, Integer durationMs, Integer facesDetected, String errorCode,
                      String errorMessage, OffsetDateTime createdAt, OffsetDateTime finishedAt) {}

    public record JobView(UUID id, String task, String status, String label, String model, String errorCode,
                          String errorMessage, String viewUrl, String thumbUrl, String fullUrl, int creditsLeft) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final BlobStore blobs;
    private final ProxyService proxies;
    private final ProviderRouter router;
    private final CreditService credits;
    private final MediaSigner signer;
    private final EventLogger events;
    private final int maxAttempts, creditsRemove, creditsCutout;
    private final long backoffBaseMs;
    private final boolean runnerEnabled;
    private final ExecutorService pool;
    private final Semaphore slots;

    public AiJobService(JdbcClient jdbc, TransactionTemplate tx, BlobStore blobs, ProxyService proxies, ProviderRouter router,
                        CreditService credits, MediaSigner signer, EventLogger events,
                        @Value("${app.ai.max-attempts}") int maxAttempts,
                        @Value("${app.ai.credits.remove}") int creditsRemove,
                        @Value("${app.ai.credits.cutout}") int creditsCutout,
                        @Value("${app.ai.concurrency}") int concurrency,
                        @Value("${app.ai.backoff-base-ms}") long backoffBaseMs,
                        @Value("${app.ai.runner-enabled:true}") boolean runnerEnabled) {
        this.backoffBaseMs = backoffBaseMs;
        this.runnerEnabled = runnerEnabled;
        this.jdbc = jdbc; this.tx = tx; this.blobs = blobs; this.proxies = proxies; this.router = router;
        this.credits = credits; this.signer = signer; this.events = events; this.maxAttempts = maxAttempts;
        this.creditsRemove = creditsRemove; this.creditsCutout = creditsCutout;
        this.pool = Executors.newFixedThreadPool(concurrency);
        this.slots = new Semaphore(concurrency);
    }

    @PreDestroy void stop() { pool.shutdownNow(); }

    public static String label(String task) {
        return switch (task) {
            case "remove" -> "Object removed with AI";
            case "cutout" -> "Background removed with AI";
            default -> "Edited with AI";
        };
    }

    // ------------------------------------------------------------------ submit

    /** Idempotent: the same (user, key) always returns the same job and is charged once. */
    public Job submit(UUID userId, UUID assetId, String originalSha, String task, byte[] mask, String idemKey, String baseSha) {
        if (!task.equals("remove") && !task.equals("cutout")) throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_task", "Unknown AI tool");
        if (idemKey == null || !idemKey.matches("^[A-Za-z0-9_-]{8,80}$")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "idempotency_key_required", "Idempotency-Key header is required");
        }
        Optional<Job> existing = byKey(userId, idemKey);
        if (existing.isPresent()) return existing.get();
        if (task.equals("remove")) {
            if (mask == null || mask.length < 8 || mask.length > 8_000_000 || (mask[0] & 0xFF) != 0x89 || mask[1] != 'P') {
                throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_mask", "Paint over what you want removed");
            }
        }
        router.pick(task); // fail fast when the kill switch is on or no provider exists
        UUID id = UUID.randomUUID();
        int cost = task.equals("remove") ? creditsRemove : creditsCutout;
        String maskKey = null;
        if (mask != null) {
            maskKey = "masks/" + id + ".png";
            Path tmp = null;
            try { tmp = Files.createTempFile("mask-", ".png"); Files.write(tmp, mask); blobs.putIfAbsent(maskKey, tmp); }
            catch (Exception e) { throw new IllegalStateException(e); }
            finally { if (tmp != null) try { Files.deleteIfExists(tmp); } catch (Exception ignored) { } }
        }
        final String mk = maskKey;
        try {
            tx.executeWithoutResult(s -> {
                credits.lockUser(userId);
                jdbc.sql("""
                        INSERT INTO ai_jobs (id, idempotency_key, user_id, asset_id, task, status, input_sha, mask_key, credits)
                        VALUES (?, ?, ?, ?, ?, 'queued', ?, ?, ?)""")
                    .params(id, idemKey, userId, assetId, task, baseSha, mk, cost).update();
                credits.reserve(userId, id, cost);
            });
        } catch (org.springframework.dao.DuplicateKeyException race) {
            return byKey(userId, idemKey).orElseThrow();
        }
        events.log("ai_edit_requested", null, userId.toString(), "{\"task\":\"" + task + "\"}");
        return get(id);
    }

    // ------------------------------------------------------------------ worker loop

    @Scheduled(fixedDelayString = "${app.ai.poll-ms}")
    public void pump() {
        if (!runnerEnabled) return; // e.g. API-only nodes, or test contexts that must not steal jobs
        while (slots.tryAcquire()) {
            Optional<Job> job = claim();
            if (job.isEmpty()) { slots.release(); return; }
            pool.submit(() -> {
                try { execute(job.get()); }
                catch (Throwable t) { log.error("ai job {} crashed", job.get().id(), t); }
                finally { slots.release(); }
            });
        }
    }

    /** Lease-based claim: a job whose worker died becomes claimable again when its lease expires. */
    private Optional<Job> claim() {
        return jdbc.sql("""
                UPDATE ai_jobs SET status = 'running', attempts = attempts + 1, next_attempt_at = now() + interval '10 minutes'
                WHERE id = (SELECT id FROM ai_jobs WHERE status IN ('queued', 'running') AND next_attempt_at <= now()
                            ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 1)
                RETURNING *""").query(Job.class).optional();
    }

    void execute(Job job) {
        EditProvider provider;
        try { provider = router.pick(job.task()); }
        catch (ApiException e) { fail(job, "failed", e.code(), e.getMessage()); return; }
        try {
            byte[] image = read(blobKeyForSha(job.inputSha()));
            byte[] mask = job.maskKey() == null ? null : read(job.maskKey());
            EditProvider.Result r = provider.submit(new EditProvider.Request(job.task(), image, mask));
            if (r.status() != EditProvider.Status.DONE) throw new EditProvider.ProviderException("async_unsupported", "async provider not wired", true);
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(r.output()));
            String ext = r.mime().contains("png") ? "png" : "jpg";
            Path tmp = Files.createTempFile("ai-", "." + ext);
            try {
                Files.write(tmp, r.output());
                blobs.putIfAbsent("ai/" + sha + "." + ext, tmp);
                proxies.makeProxies(tmp, "ai/" + sha);
            } finally { Files.deleteIfExists(tmp); }
            long cost = provider.costMicros(job.task(), r.durationMs());
            tx.executeWithoutResult(s -> {
                jdbc.sql("""
                        UPDATE ai_jobs SET status = 'succeeded', provider = ?, model = ?, output_sha = ?, output_mime = ?,
                          cost_micros = ?, duration_ms = ?, faces_detected = ?, finished_at = now(), error_code = NULL, error_message = NULL
                        WHERE id = ?""")
                    .params(provider.name(), r.model(), sha, r.mime(), cost, (int) r.durationMs(), r.faces(), job.id()).update();
                credits.commit(job.userId(), job.id());
            });
            events.log("ai_edit_succeeded", null, job.userId().toString(),
                "{\"task\":\"" + job.task() + "\",\"ms\":" + r.durationMs() + ",\"cost_micros\":" + cost + "}");
        } catch (EditProvider.ProviderException e) {
            if (e.permanent) fail(job, "failed", e.code, e.getMessage());
            else retryOrDead(job, e.code, e.getMessage());
        } catch (Exception e) {
            retryOrDead(job, "internal", e.getMessage());
        }
    }

    private void retryOrDead(Job job, String code, String message) {
        if (job.attempts() >= maxAttempts) {
            log.error("ai job {} dead-lettered after {} attempts: {} {}", job.id(), job.attempts(), code, message);
            fail(job, "dead", code, "The AI service is unavailable. Your credit was refunded.");
            return;
        }
        double backoffSeconds = backoffBaseMs * Math.pow(2, job.attempts() - 1) / 1000.0;
        jdbc.sql("UPDATE ai_jobs SET status = 'queued', next_attempt_at = now() + make_interval(secs => ?), error_code = ?, error_message = ? WHERE id = ?")
            .params(backoffSeconds, code, message, job.id()).update();
    }

    private void fail(Job job, String status, String code, String message) {
        tx.executeWithoutResult(s -> {
            jdbc.sql("UPDATE ai_jobs SET status = ?, error_code = ?, error_message = ?, finished_at = now() WHERE id = ?")
                .params(status, code, message, job.id()).update();
            credits.refund(job.userId(), job.id(), job.credits(), code);
        });
        events.log("ai_edit_failed", null, job.userId().toString(), "{\"task\":\"" + job.task() + "\",\"code\":\"" + code + "\"}");
    }

    // ------------------------------------------------------------------ reads

    public Job get(UUID id) {
        return jdbc.sql("SELECT * FROM ai_jobs WHERE id = ?").param(id).query(Job.class).optional()
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found", "Job not found"));
    }

    private Optional<Job> byKey(UUID userId, String key) {
        return jdbc.sql("SELECT * FROM ai_jobs WHERE user_id = ? AND idempotency_key = ?").params(userId, key).query(Job.class).optional();
    }

    public List<Job> jobsFor(List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return ids.stream().map(this::get).toList();
    }

    public JobView view(Job j) {
        boolean ok = "succeeded".equals(j.status());
        return new JobView(j.id(), j.task(), j.status(), label(j.task()), j.model(), j.errorCode(), j.errorMessage(),
            ok ? signer.url(j.assetId(), "ai-" + j.id() + "-view") : null,
            ok ? signer.url(j.assetId(), "ai-" + j.id() + "-thumb") : null,
            ok ? signer.url(j.assetId(), "ai-" + j.id() + "-full") : null,
            credits.balance(j.userId()));
    }

    /** Blob key for a frozen AI output variant (full/view/thumb). */
    public String outputKey(UUID assetId, UUID jobId, String variant) {
        Job j = get(jobId);
        if (!j.assetId().equals(assetId) || !"succeeded".equals(j.status())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        }
        String ext = j.outputMime().contains("png") ? "png" : "jpg";
        if (variant.equals("full")) return "ai/" + j.outputSha() + "." + ext;
        for (String e : new String[] {"png", "jpg"}) {
            String k = "ai/" + j.outputSha() + "/" + variant + "." + e;
            if (blobs.exists(k)) return k;
        }
        throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
    }

    /** Originals live at originals/<sha>; AI outputs at ai/<sha>.<ext>. */
    String blobKeyForSha(String sha) {
        if (blobs.exists("originals/" + sha)) return "originals/" + sha;
        for (String e : new String[] {"png", "jpg"}) if (blobs.exists("ai/" + sha + "." + e)) return "ai/" + sha + "." + e;
        throw new IllegalStateException("input blob missing for " + sha);
    }

    private byte[] read(String key) throws Exception {
        try (InputStream in = blobs.open(key)) { return in.readAllBytes(); }
    }
}
