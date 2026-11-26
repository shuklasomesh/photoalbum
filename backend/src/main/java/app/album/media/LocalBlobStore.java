package app.album.media;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalBlobStore implements BlobStore {
    private final Path root;

    public LocalBlobStore(@Value("${app.storage.local-dir}") String dir) throws IOException {
        this.root = Path.of(dir).toAbsolutePath().normalize();
        Files.createDirectories(root);
    }

    private Path resolve(String key) {
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root)) throw new IllegalArgumentException("bad key");
        return p;
    }

    @Override
    public void putIfAbsent(String key, Path file) throws IOException {
        Path target = resolve(key);
        if (Files.exists(target)) return;
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".part-", ".tmp");
        try {
            Files.copy(file, tmp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (FileAlreadyExistsException ignored) {
                // concurrent writer stored identical content-addressed bytes
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Override public InputStream open(String key) throws IOException { return Files.newInputStream(resolve(key)); }
    @Override public long size(String key) throws IOException { return Files.size(resolve(key)); }
    @Override public boolean exists(String key) { return Files.exists(resolve(key)); }
}
