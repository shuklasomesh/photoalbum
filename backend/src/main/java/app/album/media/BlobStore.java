package app.album.media;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/** Storage adapter. Local disk now; S3 (ap-south-1) implementation is NOT built yet. */
public interface BlobStore {
    /** Stores the file under key unless it already exists (content-addressed keys are immutable). */
    void putIfAbsent(String key, Path file) throws IOException;
    InputStream open(String key) throws IOException;
    long size(String key) throws IOException;
    boolean exists(String key);
}
