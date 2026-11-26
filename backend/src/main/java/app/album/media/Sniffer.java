package app.album.media;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Detects the real image type from magic bytes. The client-sent content type is never trusted. */
public final class Sniffer {
    private static final Set<String> HEIF_BRANDS = Set.of("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1");

    private Sniffer() {}

    /** Returns jpeg/png/webp/heic mime or null when unsupported. */
    public static String mime(byte[] h, int n) {
        if (n >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (n >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return "image/png";
        if (n >= 12 && new String(h, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                && new String(h, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return "image/webp";
        if (n >= 12 && new String(h, 4, 4, StandardCharsets.US_ASCII).equals("ftyp")
                && HEIF_BRANDS.contains(new String(h, 8, 4, StandardCharsets.US_ASCII))) return "image/heic";
        return null;
    }

    public static String ext(String mime) {
        return switch (mime) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "image/heic" -> "heic";
            default -> "bin";
        };
    }
}
