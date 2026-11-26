package app.album.media;

import java.io.InputStream;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** Streams originals as a zip without recompression (photos are already compressed). */
@Component
public class ZipStreamer {
    private final BlobStore blobs;

    public ZipStreamer(BlobStore blobs) { this.blobs = blobs; }

    public static String name(int index, AssetService.Asset a) {
        return String.format("IMG_%04d.%s", index + 1, Sniffer.ext(a.mime()));
    }

    public ResponseEntity<StreamingResponseBody> originals(List<AssetService.Asset> all, String filename) {
        StreamingResponseBody body = out -> {
            try (ZipOutputStream z = new ZipOutputStream(out)) {
                z.setLevel(Deflater.NO_COMPRESSION);
                for (int i = 0; i < all.size(); i++) {
                    var a = all.get(i);
                    z.putNextEntry(new ZipEntry(name(i, a)));
                    try (InputStream in = blobs.open("originals/" + a.sha256())) { in.transferTo(z); }
                    z.closeEntry();
                }
            }
        };
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.parseMediaType("application/zip"));
        h.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        return new ResponseEntity<>(body, h, HttpStatus.OK);
    }
}
