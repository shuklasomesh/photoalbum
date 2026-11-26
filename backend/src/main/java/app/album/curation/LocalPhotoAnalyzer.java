package app.album.curation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LocalPhotoAnalyzer implements PhotoAnalyzer {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String baseUrl, token;

    public LocalPhotoAnalyzer(@Value("${app.ai.local.url}") String baseUrl, @Value("${app.ai.local.token}") String token) {
        this.baseUrl = baseUrl; this.token = token;
    }

    @Override
    public JsonNode analyze(byte[] image) throws Exception {
        String b = "----album" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("--" + b + "\r\nContent-Disposition: form-data; name=\"image\"; filename=\"p.jpg\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(image);
        body.writeBytes(("\r\n--" + b + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/analyze")).timeout(Duration.ofMinutes(2))
            .header("Content-Type", "multipart/form-data; boundary=" + b).header("X-Worker-Token", token)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("analyze " + r.statusCode() + ": " + r.body());
        return json.readTree(r.body());
    }

    @Override
    public float[] embedText(String text) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/embed-text")).timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json").header("X-Worker-Token", token)
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("text", text)))).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("embed-text " + r.statusCode());
        JsonNode e = json.readTree(r.body()).get("embedding");
        float[] out = new float[e.size()];
        for (int i = 0; i < out.length; i++) out[i] = (float) e.get(i).asDouble();
        return out;
    }
}
