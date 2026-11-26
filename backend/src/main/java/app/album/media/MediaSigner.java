package app.album.media;

import app.album.common.Hasher;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Short-lived signed URLs so <img> tags can load owner media without an Authorization header. */
@Component
public class MediaSigner {
    private final Hasher hasher;
    private final long ttlSeconds;

    public MediaSigner(Hasher hasher, @Value("${app.media.signed-url-seconds}") long ttlSeconds) {
        this.hasher = hasher; this.ttlSeconds = ttlSeconds;
    }

    public String url(UUID assetId, String kind) {
        long exp = Instant.now().getEpochSecond() + ttlSeconds;
        String base = kind.startsWith("ai-") ? "/api/v1/media-ai/" : "/api/v1/media/";
        return base + assetId + "/" + kind + "?exp=" + exp + "&sig=" + sig(assetId, kind, exp);
    }

    public boolean valid(UUID assetId, String kind, long exp, String sig) {
        return exp > Instant.now().getEpochSecond() && sig != null && hasher.constantTimeEquals(sig, sig(assetId, kind, exp));
    }

    private String sig(UUID assetId, String kind, long exp) {
        return hasher.hmac("media", assetId + ":" + kind + ":" + exp);
    }
}
