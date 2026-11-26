package app.album.albums;

import app.album.common.Hasher;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Token = linkId (32 hex) + "." + 32 hex HMAC. Derived, so it needs no storage and can be re-shown to the owner. */
@Component
public class LinkTokens {
    private final Hasher hasher;

    public LinkTokens(Hasher hasher) { this.hasher = hasher; }

    public String create(UUID linkId) {
        String id = linkId.toString().replace("-", "");
        return id + "." + hasher.hmac("link", id).substring(0, 32);
    }

    public Optional<UUID> parse(String token) {
        if (token == null || token.length() != 65 || token.charAt(32) != '.') return Optional.empty();
        String id = token.substring(0, 32);
        if (!id.matches("[0-9a-f]{32}")) return Optional.empty();
        if (!hasher.constantTimeEquals(token.substring(33), hasher.hmac("link", id).substring(0, 32))) return Optional.empty();
        return Optional.of(UUID.fromString(id.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5")));
    }
}
