package app.album.media;

import app.album.common.ApiException;
import java.io.IOException;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/** Streams thumb/view/original bytes. Authorization is decided by the caller (token or signed URL). */
@Component
public class MediaServer {
    private final AssetService assets;
    private final BlobStore blobs;

    public MediaServer(AssetService assets, BlobStore blobs) { this.assets = assets; this.blobs = blobs; }

    public ResponseEntity<InputStreamResource> serve(AssetService.Asset a, String kind, String downloadName) {
        String key;
        String mime;
        switch (kind) {
            case "original" -> { key = "originals/" + a.sha256(); mime = a.mime(); }
            case "thumb", "view" -> {
                key = assets.derivativeKey(a.id(), kind);
                if (key == null) throw new ApiException(HttpStatus.NOT_FOUND, "not_ready", "Preview not ready");
                mime = mimeOf(key);
            }
            default -> throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        }
        return stream(key, mime, downloadName);
    }

    public static String mimeOf(String key) {
        return key.endsWith(".png") ? "image/png" : "image/jpeg";
    }

    /** Streams any stored blob (used for AI outputs too). */
    public ResponseEntity<InputStreamResource> stream(String key, String mime, String downloadName) {
        try {
            HttpHeaders h = new HttpHeaders();
            h.setContentType(MediaType.parseMediaType(mime));
            h.setContentLength(blobs.size(key));
            h.set("X-Content-Type-Options", "nosniff");
            h.setCacheControl(CacheControl.noStore().getHeaderValue());
            if (downloadName != null) {
                h.setContentDisposition(ContentDisposition.attachment().filename(downloadName).build());
            }
            return new ResponseEntity<>(new InputStreamResource(blobs.open(key)), h, HttpStatus.OK);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "not_found", "Not found");
        }
    }
}
