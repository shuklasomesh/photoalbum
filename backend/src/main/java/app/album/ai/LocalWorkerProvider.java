package app.album.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Self-hosted Python worker (LaMa, BiRefNet, YuNet face guard) over internal HTTP. */
@Component
public class LocalWorkerProvider implements EditProvider {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String baseUrl, token;
    private final long microsPerCpuSecond;
    private final boolean enabled;

    public LocalWorkerProvider(@Value("${app.ai.local.url}") String baseUrl,
                               @Value("${app.ai.local.token}") String token,
                               @Value("${app.ai.local.enabled}") boolean enabled,
                               @Value("${app.ai.local.cost-micros-per-second}") long microsPerCpuSecond) {
        this.baseUrl = baseUrl; this.token = token; this.enabled = enabled; this.microsPerCpuSecond = microsPerCpuSecond;
    }

    @Override public String name() { return "local"; }

    @Override public boolean supports(String task) { return enabled && (task.equals("remove") || task.equals("cutout")); }

    @Override
    public Result submit(Request r) throws ProviderException {
        String boundary = "----album" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        part(body, boundary, "image", "image.bin", r.image());
        if (r.mask() != null) part(body, boundary, "mask", "mask.png", r.mask());
        body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        String path = r.task().equals("remove") ? "/v1/remove-object" : "/v1/cutout";
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofMinutes(3))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .header("X-Worker-Token", token)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        HttpResponse<byte[]> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (Exception e) {
            throw new ProviderException("worker_unreachable", "AI worker unreachable: " + e.getMessage(), false);
        }
        int sc = res.statusCode();
        if (sc == 200) {
            return Result.done(res.body(), res.headers().firstValue("content-type").orElse("application/octet-stream"),
                res.headers().firstValue("x-model").orElse("unknown"),
                Long.parseLong(res.headers().firstValue("x-ms").orElse("0")),
                Integer.parseInt(res.headers().firstValue("x-faces").orElse("0")));
        }
        String code = "worker_error", msg = "AI worker error " + sc;
        try {
            JsonNode d = json.readTree(res.body()).path("detail");
            if (d.has("code")) { code = d.get("code").asText(); msg = d.path("message").asText(msg); }
        } catch (Exception ignored) { }
        throw new ProviderException(code, msg, sc >= 400 && sc < 500);
    }

    @Override public Result poll(String providerRef) { throw new UnsupportedOperationException("synchronous provider"); }

    @Override public long costMicros(String task, long durationMs) { return durationMs * microsPerCpuSecond / 1000; }

    private static void part(ByteArrayOutputStream out, String boundary, String name, String filename, byte[] data) {
        out.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename
            + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(data);
        out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
    }
}
