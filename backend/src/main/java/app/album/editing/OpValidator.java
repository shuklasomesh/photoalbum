package app.album.editing;

import app.album.common.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Whitelist validation of edit operations. Only client-side, deterministic ops are accepted in M2.
 * AI nodes ("ai") are rejected until M4 adds the provider adapter, face guard and frozen outputs.
 */
public final class OpValidator {
    public static final int MAX_OPS = 50;
    private static final Set<String> PRESETS = Set.of(
        "none", "haldi", "mehendi", "sangeet", "diwali", "monsoon", "bombay", "chai", "rangoli", "noir", "pastel", "golden");
    private static final Map<String, double[]> ADJUST = Map.ofEntries(
        Map.entry("exposure", new double[] {-1, 1}), Map.entry("contrast", new double[] {-1, 1}),
        Map.entry("saturation", new double[] {-1, 1}), Map.entry("warmth", new double[] {-1, 1}),
        Map.entry("tint", new double[] {-1, 1}), Map.entry("highlights", new double[] {-1, 1}),
        Map.entry("shadows", new double[] {-1, 1}), Map.entry("fade", new double[] {0, 1}),
        Map.entry("vignette", new double[] {0, 1}), Map.entry("grain", new double[] {0, 1}),
        Map.entry("glow", new double[] {0, 1}), Map.entry("leak", new double[] {0, 1}),
        Map.entry("sharpen", new double[] {0, 1}));
    private static final Set<String> ASPECTS = Set.of("free", "1:1", "4:5", "3:2", "16:9", "9:16");

    private OpValidator() {}

    public static void validate(JsonNode ops) {
        if (ops == null || !ops.isArray()) throw bad("ops must be an array");
        if (ops.size() > MAX_OPS) throw bad("too many ops");
        boolean seenClientOp = false;
        for (JsonNode op : ops) {
            if (!op.isObject() || !op.path("type").isTextual()) throw bad("op needs a type");
            if (!"ai".equals(op.get("type").asText())) seenClientOp = true;
            switch (op.get("type").asText()) {
                case "filter" -> {
                    only(op, "type", "id", "strength");
                    if (!PRESETS.contains(op.path("id").asText())) throw bad("unknown filter");
                    range(op.get("strength"), 0, 1, "strength");
                }
                case "adjust" -> {
                    only(op, "type", "params");
                    JsonNode p = op.get("params");
                    if (p == null || !p.isObject()) throw bad("adjust needs params");
                    for (Iterator<String> it = p.fieldNames(); it.hasNext(); ) {
                        String k = it.next();
                        double[] r = ADJUST.get(k);
                        if (r == null) throw bad("unknown adjustment " + k);
                        range(p.get(k), r[0], r[1], k);
                    }
                }
                case "crop" -> {
                    only(op, "type", "aspect", "zoom", "x", "y", "rotate", "straighten", "flip");
                    if (!ASPECTS.contains(op.path("aspect").asText())) throw bad("unknown aspect");
                    range(op.get("zoom"), 1, 4, "zoom");
                    range(op.get("x"), -1, 1, "x");
                    range(op.get("y"), -1, 1, "y");
                    int rot = op.path("rotate").asInt(-1);
                    if (!op.path("rotate").isInt() || (rot != 0 && rot != 90 && rot != 180 && rot != 270)) throw bad("rotate must be 0/90/180/270");
                    range(op.get("straighten"), -45, 45, "straighten");
                    if (!op.path("flip").isBoolean()) throw bad("flip must be boolean");
                }
                case "ai" -> {
                    // AI nodes form the base image; client-side ops (filter/adjust/crop) apply on top.
                    if (seenClientOp) throw bad("ai ops must come before filter/adjust/crop");
                    only(op, "type", "task", "jobId");
                    if (!Set.of("remove", "cutout").contains(op.path("task").asText())) throw bad("unknown ai task");
                    if (!op.path("jobId").asText().matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")) throw bad("bad jobId");
                }
                default -> throw bad("unknown op type");
            }
        }
    }

    private static void only(JsonNode op, String... allowed) {
        Set<String> ok = Set.of(allowed);
        for (Iterator<String> it = op.fieldNames(); it.hasNext(); ) {
            String f = it.next();
            if (!ok.contains(f)) throw bad("unexpected field " + f);
        }
    }

    private static void range(JsonNode v, double lo, double hi, String name) {
        if (v == null || !v.isNumber() || v.asDouble() < lo || v.asDouble() > hi || Double.isNaN(v.asDouble())) {
            throw bad(name + " out of range");
        }
    }

    private static ApiException bad(String msg) {
        return new ApiException(HttpStatus.BAD_REQUEST, "invalid_ops", msg);
    }
}
