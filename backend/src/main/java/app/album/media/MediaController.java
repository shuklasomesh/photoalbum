package app.album.media;

import app.album.common.ApiException;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/media")
public class MediaController {
    private final AssetService assets;
    private final MediaServer server;
    private final MediaSigner signer;

    public MediaController(AssetService assets, MediaServer server, MediaSigner signer) {
        this.assets = assets; this.server = server; this.signer = signer;
    }

    @GetMapping("/{assetId}/{kind}")
    public ResponseEntity<InputStreamResource> get(@PathVariable UUID assetId, @PathVariable String kind,
                                                   @RequestParam long exp, @RequestParam String sig) {
        if (!signer.valid(assetId, kind, exp, sig)) throw new ApiException(HttpStatus.FORBIDDEN, "bad_signature", "Link expired");
        return server.serve(assets.get(assetId), kind, null);
    }
}
