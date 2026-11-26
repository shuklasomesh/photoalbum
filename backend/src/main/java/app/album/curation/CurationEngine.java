package app.album.curation;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Pure, deterministic album curation: photos + analysis + host overrides -> draft.
 * No I/O, so every rule is unit-tested. All thresholds live in {@link Params}; the evaluation
 * harness (eval/curation) measures them against photographer selections — tune there, not by taste.
 *
 * Pipeline: quality score -> set aside (blurry / eyes closed / exposure) -> near-duplicate groups ->
 * chapters (time gaps + visual change) -> per-chapter quota -> best pick with variety (MMR) -> layout.
 */
public final class CurationEngine {

    public record Moment(String id, double score) {}
    public record Swatch(String hex, double weight) {}

    /** timeKnown = real EXIF capture time. False for WhatsApp-forwarded photos (EXIF stripped): time is then upload time. */
    public record Photo(UUID id, Instant time, boolean timeKnown, int width, int height, float[] embedding, long phash,
                        double sharpness, Double faceSharpness, double brightness, double clippedDark, double clippedBright,
                        int faces, int eyesChecked, int eyesClosed, double aesthetic, List<Moment> moments, List<Swatch> palette) {
        boolean landscape() { return width >= height; }
        double subjectSharpness() { return faceSharpness != null ? faceSharpness : sharpness; }
    }

    public record Params(double blurAbsFloor, double blurBelowMedian, double darkBrightness, double brightBrightness,
                         double clippedDarkMax, double clippedBrightMax, int eyesClosedMaxFaces, double eyesClosedFrac,
                         int phashMaxBits, double dupCosine, double dupCosineTight, long dupWindowSeconds,
                         long chapterGapMinutes, long softGapMinutes, double chapterVisualBreak, int minChapter, int maxChapters,
                         double mmrLambda, int minPicks, int maxPicks, double picksPerSqrt) {
        public static Params defaults() {
            return new Params(1.15, 0.75, 0.12, 0.92, 0.45, 0.35, 4, 0.5,
                10, 0.97, 0.93, 120,
                25, 5, 0.55, 3, 8,
                0.7, 12, 60, 4.0);
        }
    }

    public record Pick(UUID assetId, double score, List<String> reasons) {}
    public record Chapter(String id, String moment, String title, String titleHi, Instant start, Instant end,
                          List<UUID> photos, List<Pick> picks, UUID hero) {}
    public record SetAside(UUID assetId, String reason, UUID duplicateOf) {}
    public record Item(UUID assetId, String slot) {}
    public record Page(String type, String template, String chapterId, List<Item> items) {}
    public record Theme(String paper, String ink, String accent, List<String> swatches) {}
    public record Stats(int total, int kept, int picked, int setAside, int duplicates, int blurry, int eyesClosed, int exposure, int chapters) {}
    public record Draft(String algorithm, Stats stats, Theme theme, UUID cover, List<Chapter> chapters, List<Page> pages, List<SetAside> setAside) {}

    public static final String ALGORITHM = "curate-v1";

    /** Chapter titles for SigLIP moment ids. Old ids (from earlier analyses) still map to neutral titles. */
    static final Map<String, String[]> TITLES = Map.ofEntries(
        Map.entry("cake", new String[] {"Cake time", ""}), Map.entry("ceremony", new String[] {"The ceremony", ""}),
        Map.entry("details", new String[] {"Little details", ""}), Map.entry("dance", new String[] {"Dance floor", ""}),
        Map.entry("group", new String[] {"Everyone together", ""}), Map.entry("portrait", new String[] {"Portraits", ""}),
        Map.entry("couple", new String[] {"The two of them", ""}), Map.entry("food", new String[] {"The food", ""}),
        Map.entry("decor", new String[] {"The setting", ""}), Map.entry("kids", new String[] {"The kids", ""}),
        Map.entry("speech", new String[] {"Speeches & toasts", ""}), Map.entry("stage", new String[] {"On stage", ""}),
        Map.entry("gifts", new String[] {"Gifts", ""}), Map.entry("venue", new String[] {"The place", ""}),
        // legacy ids from the first analysis model prompts
        Map.entry("haldi", new String[] {"The ceremony", ""}), Map.entry("mehendi", new String[] {"Little details", ""}),
        Map.entry("pooja", new String[] {"The ceremony", ""}));

    private final Params p;

    public CurationEngine(Params p) { this.p = p; }

    public Draft run(List<Photo> input, Set<UUID> forceInclude, Set<UUID> forceExclude) {
        List<Photo> photos = new ArrayList<>(input);
        photos.sort(Comparator.comparing(Photo::time).thenComparing(Photo::id));
        Map<UUID, Photo> byId = new HashMap<>();
        for (Photo ph : photos) byId.put(ph.id(), ph);
        if (photos.isEmpty()) {
            return new Draft(ALGORITHM, new Stats(0, 0, 0, 0, 0, 0, 0, 0, 0), theme(List.of()), null, List.of(), List.of(), List.of());
        }

        // ---- quality (album-relative sharpness so a dim hall is not "all blurry") ----
        double[] sharp = photos.stream().mapToDouble(Photo::subjectSharpness).sorted().toArray();
        double median = sharp[sharp.length / 2];
        double[] aest = photos.stream().mapToDouble(Photo::aesthetic).sorted().toArray();
        Map<UUID, Double> quality = new HashMap<>(), aestPct = new HashMap<>();
        for (Photo ph : photos) {
            double sp = pct(sharp, ph.subjectSharpness());
            double exposure = 1.0 - Math.min(1, Math.max(0, Math.abs(ph.brightness() - 0.5) - 0.25) * 3) - Math.min(0.5, ph.clippedDark() + ph.clippedBright());
            double eyes = ph.eyesChecked() > 0 ? 1.0 - (double) ph.eyesClosed() / ph.eyesChecked() : 1.0;
            quality.put(ph.id(), 0.5 * sp + 0.2 * Math.max(0, exposure) + 0.3 * eyes);
            aestPct.put(ph.id(), pct(aest, ph.aesthetic()));
        }

        // ---- set aside: technical problems ----
        Map<UUID, SetAside> aside = new LinkedHashMap<>();
        for (Photo ph : photos) {
            if (forceInclude.contains(ph.id())) continue;
            if (forceExclude.contains(ph.id())) { aside.put(ph.id(), new SetAside(ph.id(), "removed_by_you", null)); continue; }
            double s = ph.subjectSharpness();
            // Exposure first: a dark photo also has low contrast, so it would otherwise be mislabelled "blurry".
            if (ph.brightness() < p.darkBrightness() || ph.clippedDark() > p.clippedDarkMax()) aside.put(ph.id(), new SetAside(ph.id(), "too_dark", null));
            else if (ph.brightness() > p.brightBrightness() || ph.clippedBright() > p.clippedBrightMax()) aside.put(ph.id(), new SetAside(ph.id(), "too_bright", null));
            else if (s < p.blurAbsFloor() || s < median - p.blurBelowMedian()) aside.put(ph.id(), new SetAside(ph.id(), "blurry", null));
            else if (ph.eyesChecked() > 0 && ph.faces() <= p.eyesClosedMaxFaces() && (double) ph.eyesClosed() / ph.eyesChecked() >= p.eyesClosedFrac())
                aside.put(ph.id(), new SetAside(ph.id(), "eyes_closed", null));
        }

        // ---- near duplicates among the rest: union-find, keep the best of each group ----
        List<Photo> rest = photos.stream().filter(ph -> !aside.containsKey(ph.id())).toList();
        int[] parent = new int[rest.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        for (int i = 0; i < rest.size(); i++) {
            for (int j = i + 1; j < rest.size() && j <= i + 40; j++) {
                Photo a = rest.get(i), b = rest.get(j);
                long dt = Math.abs(Duration.between(a.time(), b.time()).getSeconds());
                double cos = cos(a.embedding(), b.embedding());
                boolean burst = a.timeKnown() && b.timeKnown() && cos >= p.dupCosineTight() && dt <= p.dupWindowSeconds();
                boolean dup = Long.bitCount(a.phash() ^ b.phash()) <= p.phashMaxBits() || cos >= p.dupCosine() || burst;
                if (dup) union(parent, i, j);
            }
        }
        Map<Integer, List<Photo>> groups = new LinkedHashMap<>();
        for (int i = 0; i < rest.size(); i++) groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(rest.get(i));
        List<Photo> kept = new ArrayList<>();
        for (List<Photo> g : groups.values()) {
            Photo best = g.stream().max(Comparator.<Photo>comparingDouble(ph -> forceInclude.contains(ph.id()) ? 9 : 0)
                .thenComparingDouble(ph -> quality.get(ph.id()) + 0.3 * aestPct.get(ph.id())).thenComparing(Photo::id)).orElseThrow();
            kept.add(best);
            for (Photo ph : g) {
                if (ph == best) continue;
                if (forceInclude.contains(ph.id())) kept.add(ph);
                else aside.put(ph.id(), new SetAside(ph.id(), "duplicate", best.id()));
            }
        }
        kept.sort(Comparator.comparing(Photo::time).thenComparing(Photo::id));

        // ---- chapters: time segmentation for dated photos; undated (WhatsApp) photos go by what they show ----
        List<List<Photo>> chapters = new ArrayList<>();
        List<Photo> cur = new ArrayList<>();
        float[] centroid = null;
        for (Photo ph : kept) {
            if (!ph.timeKnown()) continue;
            if (!cur.isEmpty()) {
                long gap = Duration.between(cur.get(cur.size() - 1).time(), ph.time()).toMinutes();
                boolean visualBreak = cos(centroid, ph.embedding()) < p.chapterVisualBreak();
                if (gap > p.chapterGapMinutes() || (gap > p.softGapMinutes() && visualBreak)) { chapters.add(cur); cur = new ArrayList<>(); centroid = null; }
            }
            cur.add(ph);
            centroid = centroid(cur);
        }
        if (!cur.isEmpty()) chapters.add(cur);
        List<Photo> undated = new ArrayList<>();
        for (Photo ph : kept) {
            if (ph.timeKnown()) continue;
            int best = -1;
            double bestSim = p.chapterVisualBreak() + 0.05;
            for (int i = 0; i < chapters.size(); i++) {
                double sim = cos(centroid(chapters.get(i)), ph.embedding());
                if (sim >= bestSim) { bestSim = sim; best = i; }
            }
            if (best >= 0) chapters.get(best).add(ph); else undated.add(ph);
        }
        chapters.addAll(visualClusters(undated));
        mergeSmall(chapters);
        while (chapters.size() > p.maxChapters()) mergeMostSimilarNeighbours(chapters);

        // ---- picks: quota per chapter, MMR for variety ----
        int n = kept.size();
        int target = (int) Math.min(n, Math.max(Math.min(n, p.minPicks()), Math.min(p.maxPicks(), Math.round(p.picksPerSqrt() * Math.sqrt(n)))));
        int[] quota = quotas(chapters, target);
        List<Chapter> outChapters = new ArrayList<>();
        Set<String> usedTitles = new HashSet<>();
        int ci = 0;
        for (List<Photo> ch : chapters) {
            int q = Math.max(quota[ci], (int) ch.stream().filter(ph -> forceInclude.contains(ph.id())).count());
            List<Pick> picks = mmr(ch, q, quality, aestPct, forceInclude);
            String moment = topMoment(ch);
            String[] t = TITLES.getOrDefault(moment, new String[] {"Moments", ""});
            String title = t[0], hi = t[1];
            if (!usedTitles.add(title)) { title = "More " + title.toLowerCase(Locale.ROOT); }
            outChapters.add(new Chapter("c" + (ci + 1), moment, title, hi, ch.get(0).time(), ch.get(ch.size() - 1).time(),
                ch.stream().map(Photo::id).toList(), picks, picks.isEmpty() ? null : picks.get(0).assetId()));
            ci++;
        }

        List<Photo> picked = outChapters.stream().flatMap(c -> c.picks().stream()).map(pk -> byId.get(pk.assetId())).toList();
        UUID cover = picked.stream().max(Comparator.<Photo>comparingDouble(ph -> 0.6 * aestPct.get(ph.id()) + 0.4 * quality.get(ph.id())
            + (ph.landscape() ? 0.05 : 0) + (ph.faces() > 0 ? 0.1 : 0)).thenComparing(Photo::id)).map(Photo::id).orElse(null);
        List<Page> pages = layout(cover, outChapters, byId);

        int dups = (int) aside.values().stream().filter(a -> a.reason().equals("duplicate")).count();
        int blurry = (int) aside.values().stream().filter(a -> a.reason().equals("blurry")).count();
        int eyes = (int) aside.values().stream().filter(a -> a.reason().equals("eyes_closed")).count();
        int expo = (int) aside.values().stream().filter(a -> a.reason().startsWith("too_")).count();
        Stats stats = new Stats(photos.size(), kept.size(), picked.size(), aside.size(), dups, blurry, eyes, expo, outChapters.size());
        return new Draft(ALGORITHM, stats, theme(picked), cover, outChapters, pages, new ArrayList<>(aside.values()));
    }

    // ------------------------------------------------------------------ picking

    private List<Pick> mmr(List<Photo> ch, int q, Map<UUID, Double> quality, Map<UUID, Double> aestPct, Set<UUID> forced) {
        List<Photo> pool = new ArrayList<>(ch);
        List<Photo> chosen = new ArrayList<>();
        Map<UUID, Double> base = new HashMap<>();
        for (Photo ph : pool) {
            double people = ph.faces() == 0 ? 0 : Math.min(1, 0.5 + 0.1 * ph.faces());
            base.put(ph.id(), 0.55 * quality.get(ph.id()) + 0.30 * aestPct.get(ph.id()) + 0.15 * people);
        }
        for (Photo ph : pool) if (forced.contains(ph.id())) chosen.add(ph);
        pool.removeAll(chosen);
        while (chosen.size() < q && !pool.isEmpty()) {
            Photo best = null;
            double bestVal = -1e9;
            for (Photo ph : pool) {
                double sim = 0;
                for (Photo c : chosen) sim = Math.max(sim, cos(ph.embedding(), c.embedding()));
                double v = p.mmrLambda() * base.get(ph.id()) - (1 - p.mmrLambda()) * sim;
                if (v > bestVal || (v == bestVal && ph.id().compareTo(best.id()) < 0)) { bestVal = v; best = ph; }
            }
            chosen.add(best);
            pool.remove(best);
        }
        chosen.sort(Comparator.<Photo>comparingDouble(ph -> -base.get(ph.id())).thenComparing(Photo::id));
        List<Pick> out = new ArrayList<>();
        for (Photo ph : chosen) {
            List<String> reasons = new ArrayList<>();
            if (forced.contains(ph.id())) reasons.add("added_by_you");
            if (quality.get(ph.id()) > 0.75) reasons.add("sharp_and_well_exposed");
            if (aestPct.get(ph.id()) > 0.75) reasons.add("well_composed");
            if (ph.faces() > 0) reasons.add("people");
            out.add(new Pick(ph.id(), Math.round(base.get(ph.id()) * 1000) / 1000.0, reasons));
        }
        return out;
    }

    private int[] quotas(List<List<Photo>> chapters, int target) {
        int total = chapters.stream().mapToInt(List::size).sum();
        int[] q = new int[chapters.size()];
        int assigned = 0;
        double[] frac = new double[q.length];
        for (int i = 0; i < q.length; i++) {
            double exact = (double) target * chapters.get(i).size() / Math.max(1, total);
            q[i] = Math.max(1, Math.min(chapters.get(i).size(), (int) Math.floor(exact)));
            frac[i] = exact - Math.floor(exact);
            assigned += q[i];
        }
        while (assigned < target) {
            int best = -1;
            for (int i = 0; i < q.length; i++) if (q[i] < chapters.get(i).size() && (best < 0 || frac[i] > frac[best])) best = i;
            if (best < 0) break;
            q[best]++; frac[best] -= 1; assigned++;
        }
        return q;
    }

    // ------------------------------------------------------------------ layout

    /** Cover, then per chapter: an opener (title + hero) and photo pages with varied templates. */
    private List<Page> layout(UUID cover, List<Chapter> chapters, Map<UUID, Photo> byId) {
        List<Page> pages = new ArrayList<>();
        if (cover != null) pages.add(new Page("cover", "cover", null, List.of(new Item(cover, "hero"))));
        for (Chapter c : chapters) {
            List<UUID> ids = new ArrayList<>(c.picks().stream().map(Pick::assetId).toList());
            ids.remove(cover);
            if (ids.isEmpty()) continue;
            UUID hero = ids.remove(0);
            pages.add(new Page("chapter", "opener", c.id(), List.of(new Item(hero, "hero"))));
            int k = 0;
            while (!ids.isEmpty()) {
                int left = ids.size();
                String tpl;
                int take;
                if (left >= 4 && k % 3 == 2) { tpl = "quad"; take = 4; }
                else if (left >= 3) { tpl = "trio"; take = 3; }
                else if (left == 2) { tpl = "duo"; take = 2; }
                else { tpl = "full"; take = 1; }
                List<UUID> chunk = new ArrayList<>(ids.subList(0, take));
                ids.subList(0, take).clear();
                if (tpl.equals("trio")) chunk.sort(Comparator.comparing((UUID id) -> !byId.get(id).landscape())); // landscape gets the big slot
                List<Item> items = new ArrayList<>();
                for (int i = 0; i < chunk.size(); i++) items.add(new Item(chunk.get(i), tpl.equals("trio") && i == 0 ? "big" : "s" + i));
                pages.add(new Page("photos", tpl, c.id(), items));
                k++;
            }
        }
        return pages;
    }

    /** Theme from the picked photos' own colours: soft paper tint, deep ink, the most vivid colour as accent. */
    static Theme theme(List<Photo> picked) {
        Map<String, Double> w = new HashMap<>();
        for (Photo ph : picked) for (Swatch s : ph.palette()) w.merge(quantize(s.hex()), s.weight(), Double::sum);
        List<String> top = w.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .limit(5).map(Map.Entry::getKey).toList();
        if (top.isEmpty()) return new Theme("#fafafa", "#0a0a0b", "#7c3aed", List.of());
        double[] dom = hsl(top.get(0));
        String accent = top.stream().max(Comparator.comparingDouble((String h) -> hsl(h)[1] * (1 - Math.abs(hsl(h)[2] - 0.5) * 2))).orElse(top.get(0));
        double[] a = hsl(accent);
        if (a[1] < 0.25) accent = "#7c3aed"; // a grey album still gets the brand accent
        else accent = hex(a[0], Math.min(0.85, Math.max(0.55, a[1])), 0.45);
        return new Theme(hex(dom[0], 0.35, 0.96), hex(dom[0], 0.25, 0.14), accent, top);
    }

    // ------------------------------------------------------------------ helpers

    /** Deterministic average-link clustering on embeddings (for photos without a usable capture time). */
    private List<List<Photo>> visualClusters(List<Photo> ps) {
        List<List<Photo>> cl = new ArrayList<>();
        for (Photo ph : ps) cl.add(new ArrayList<>(List.of(ph)));
        while (cl.size() > 1) {
            int bi = -1, bj = -1;
            double best = p.chapterVisualBreak();
            for (int i = 0; i < cl.size(); i++) for (int j = i + 1; j < cl.size(); j++) {
                double sim = cos(centroid(cl.get(i)), centroid(cl.get(j)));
                if (sim > best) { best = sim; bi = i; bj = j; }
            }
            if (bi < 0) break;
            cl.get(bi).addAll(cl.remove(bj));
        }
        for (List<Photo> c : cl) c.sort(Comparator.comparing(Photo::time).thenComparing(Photo::id));
        cl.sort(Comparator.comparing((List<Photo> c) -> c.get(0).time()).thenComparing(c -> c.get(0).id()));
        return cl;
    }

    private void mergeSmall(List<List<Photo>> chapters) {
        boolean changed = true;
        while (changed && chapters.size() > 1) {
            changed = false;
            for (int i = 0; i < chapters.size(); i++) {
                if (chapters.get(i).size() >= p.minChapter()) continue;
                int j = i == 0 ? 1 : i == chapters.size() - 1 ? i - 1
                    : gapMinutes(chapters.get(i - 1), chapters.get(i)) <= gapMinutes(chapters.get(i), chapters.get(i + 1)) ? i - 1 : i + 1;
                merge(chapters, Math.min(i, j));
                changed = true;
                break;
            }
        }
    }

    private void mergeMostSimilarNeighbours(List<List<Photo>> chapters) {
        int best = 0;
        double bestSim = -2;
        for (int i = 0; i + 1 < chapters.size(); i++) {
            double s = cos(centroid(chapters.get(i)), centroid(chapters.get(i + 1)));
            if (s > bestSim) { bestSim = s; best = i; }
        }
        merge(chapters, best);
    }

    private static void merge(List<List<Photo>> chapters, int i) {
        List<Photo> m = new ArrayList<>(chapters.get(i));
        m.addAll(chapters.get(i + 1));
        chapters.set(i, m);
        chapters.remove(i + 1);
    }

    private static long gapMinutes(List<Photo> a, List<Photo> b) {
        return Math.abs(Duration.between(a.get(a.size() - 1).time(), b.get(0).time()).toMinutes());
    }

    private static String topMoment(List<Photo> ch) {
        Map<String, Double> sum = new TreeMap<>();
        for (Photo ph : ch) for (Moment m : ph.moments()) sum.merge(m.id(), m.score(), Double::sum);
        // Highest total score wins; ties go to the alphabetically first id (deterministic).
        Comparator<Map.Entry<String, Double>> byScore = Map.Entry.comparingByValue();
        Comparator<Map.Entry<String, Double>> byKeyDesc = (x, y) -> y.getKey().compareTo(x.getKey());
        return sum.entrySet().stream().max(byScore.thenComparing(byKeyDesc)).map(Map.Entry::getKey).orElse("moments");
    }

    static double cos(float[] a, float[] b) {
        if (a == null || b == null) return 0;
        double d = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]; }
        return na == 0 || nb == 0 ? 0 : d / Math.sqrt(na * nb);
    }

    private static float[] centroid(List<Photo> ps) {
        float[] c = new float[ps.get(0).embedding().length];
        for (Photo ph : ps) for (int i = 0; i < c.length; i++) c[i] += ph.embedding()[i];
        return c;
    }

    private static double pct(double[] sorted, double v) {
        int lo = 0, hi = sorted.length;
        while (lo < hi) { int mid = (lo + hi) >>> 1; if (sorted[mid] < v) lo = mid + 1; else hi = mid; }
        return sorted.length <= 1 ? 1.0 : (double) lo / (sorted.length - 1);
    }

    private static int find(int[] p, int i) { while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; } return i; }
    private static void union(int[] p, int a, int b) { int ra = find(p, a), rb = find(p, b); if (ra != rb) p[Math.max(ra, rb)] = Math.min(ra, rb); }

    private static String quantize(String hex) {
        int r = Integer.parseInt(hex.substring(1, 3), 16) / 32 * 32 + 16, g = Integer.parseInt(hex.substring(3, 5), 16) / 32 * 32 + 16,
            b = Integer.parseInt(hex.substring(5, 7), 16) / 32 * 32 + 16;
        return String.format("#%02x%02x%02x", r, g, b);
    }

    static double[] hsl(String hex) {
        double r = Integer.parseInt(hex.substring(1, 3), 16) / 255.0, g = Integer.parseInt(hex.substring(3, 5), 16) / 255.0,
            b = Integer.parseInt(hex.substring(5, 7), 16) / 255.0;
        double max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), l = (max + min) / 2, h = 0, s = 0;
        if (max != min) {
            double d = max - min;
            s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
            h = max == r ? (g - b) / d + (g < b ? 6 : 0) : max == g ? (b - r) / d + 2 : (r - g) / d + 4;
            h /= 6;
        }
        return new double[] {h, s, l};
    }

    static String hex(double h, double s, double l) {
        double q = l < 0.5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
        return String.format("#%02x%02x%02x", (int) Math.round(hue(p, q, h + 1 / 3.0) * 255), (int) Math.round(hue(p, q, h) * 255),
            (int) Math.round(hue(p, q, h - 1 / 3.0) * 255));
    }

    private static double hue(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1 / 6.0) return p + (q - p) * 6 * t;
        if (t < 1 / 2.0) return q;
        if (t < 2 / 3.0) return p + (q - p) * (2 / 3.0 - t) * 6;
        return p;
    }
}
