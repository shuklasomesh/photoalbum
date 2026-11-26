package app.album.curation;

import static org.assertj.core.api.Assertions.assertThat;

import app.album.curation.CurationEngine.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CurationEngineTest {
    static final Instant T0 = Instant.parse("2026-03-09T12:00:00Z");
    final CurationEngine engine = new CurationEngine(Params.defaults());
    final Random rnd = new Random(42);
    int seq = 0;

    /** Embedding = a unit "scene" direction plus noise whose TOTAL length is `noise`.
     *  cos(two photos of one scene) ~ 1 / (1 + noise^2): noise 0.35 -> ~0.89 (similar, not duplicate). */
    float[] emb(int scene, double noise) {
        float[] e = new float[768];
        e[scene] = 1f;
        double perDim = noise / Math.sqrt(e.length);
        for (int i = 0; i < e.length; i++) e[i] += (float) (rnd.nextGaussian() * perDim);
        return e;
    }

    Photo photo(int minute, int scene, double noise, double sharp, String moment) {
        return photo(minute, scene, noise, sharp, moment, 0, 0, 0, 0.5, rnd.nextLong());
    }

    Photo photo(int minute, int scene, double noise, double sharp, String moment, int faces, int checked, int closed, double brightness, long phash) {
        seq++;
        return new Photo(new UUID(0, seq), T0.plusSeconds(minute * 60L + seq), true, seq % 3 == 0 ? 800 : 1200, seq % 3 == 0 ? 1200 : 800,
            emb(scene, noise), phash, sharp, null, brightness, 0.01, 0.01, faces, checked, closed, rnd.nextDouble() * 0.01,
            List.of(new Moment(moment, 0.12)), List.of(new Swatch("#c92a2a", 0.6), new Swatch("#f8f0e3", 0.4)));
    }

    Draft run(List<Photo> ps) { return engine.run(ps, Set.of(), Set.of()); }

    Set<UUID> picked(Draft d) {
        return d.chapters().stream().flatMap(c -> c.picks().stream()).map(Pick::assetId).collect(Collectors.toSet());
    }

    String reason(Draft d, UUID id) {
        return d.setAside().stream().filter(s -> s.assetId().equals(id)).map(SetAside::reason).findFirst().orElse(null);
    }

    List<Photo> filler(int n, int fromMinute, int scene, String moment) {
        List<Photo> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(photo(fromMinute + i, scene + i % 7, 0.6, 2.5 + rnd.nextDouble() * 0.3, moment));
        return l;
    }

    @Test
    void nearDuplicatesCollapseToTheSharpest() {
        List<Photo> ps = new ArrayList<>(filler(10, 0, 100, "cake"));
        long h = 0x0f0f0f0f0f0f0f0fL;
        Photo a = photo(20, 1, 0.01, 2.4, "cake", 0, 0, 0, 0.5, h);
        Photo b = photo(20, 1, 0.01, 2.9, "cake", 0, 0, 0, 0.5, h ^ 0b111);    // 3 bits away, sharper
        Photo c = photo(21, 1, 0.01, 2.6, "cake", 0, 0, 0, 0.5, h ^ 0b11);
        ps.addAll(List.of(a, b, c));
        Draft d = run(ps);
        assertThat(reason(d, a.id())).isEqualTo("duplicate");
        assertThat(reason(d, c.id())).isEqualTo("duplicate");
        assertThat(reason(d, b.id())).isNull();
        assertThat(d.setAside().stream().filter(s -> s.assetId().equals(a.id())).findFirst().get().duplicateOf()).isEqualTo(b.id());
        assertThat(d.stats().duplicates()).isEqualTo(2);
    }

    @Test
    void technicalRejectsWithReasons() {
        List<Photo> ps = new ArrayList<>(filler(20, 0, 100, "group"));
        Photo blurry = photo(3, 5, 0.6, 1.0, "group");
        Photo softish = photo(4, 6, 0.6, 1.6, "group");                       // far below the album median (~2.6)
        Photo blink = photo(5, 7, 0.6, 2.6, "portrait", 2, 2, 2, 0.5, rnd.nextLong());
        Photo crowdBlink = photo(6, 8, 0.6, 2.6, "group", 30, 10, 1, 0.5, rnd.nextLong()); // someone always blinks in a crowd
        Photo dark = photo(7, 9, 0.6, 2.6, "group", 0, 0, 0, 0.05, rnd.nextLong());
        ps.addAll(List.of(blurry, softish, blink, crowdBlink, dark));
        Draft d = run(ps);
        assertThat(reason(d, blurry.id())).isEqualTo("blurry");
        assertThat(reason(d, softish.id())).isEqualTo("blurry");
        assertThat(reason(d, blink.id())).isEqualTo("eyes_closed");
        assertThat(reason(d, crowdBlink.id())).isNull();
        assertThat(reason(d, dark.id())).isEqualTo("too_dark");
    }

    @Test
    void chaptersFollowTimeGapsAndGetTitles() {
        List<Photo> ps = new ArrayList<>(filler(15, 0, 100, "cake"));
        ps.addAll(filler(15, 180, 200, "dance"));                              // 3 hours later
        Draft d = run(ps);
        assertThat(d.chapters()).hasSize(2);
        assertThat(d.chapters().get(0).title()).isEqualTo("Cake time");
        assertThat(d.chapters().get(1).title()).isEqualTo("Dance floor");
    }

    @Test
    void tinyChaptersMergeAndChapterCountIsCapped() {
        List<Photo> ps = new ArrayList<>(filler(10, 0, 100, "cake"));
        ps.add(photo(100, 300, 0.6, 2.6, "food"));                             // lone photo between sessions
        ps.addAll(filler(10, 200, 200, "dance"));
        for (int k = 0; k < 12; k++) ps.addAll(filler(4, 400 + k * 60, 400 + k * 10, "group"));
        Draft d = run(ps);
        assertThat(d.chapters()).allSatisfy(c -> assertThat(c.photos().size()).isGreaterThanOrEqualTo(3));
        assertThat(d.chapters().size()).isLessThanOrEqualTo(8);
    }

    @Test
    void pickCountScalesWithAlbumSizeAndEveryChapterGetsOne() {
        List<Photo> ps = new ArrayList<>();
        for (int k = 0; k < 4; k++) ps.addAll(filler(25, k * 120, 100 + k * 50, "group"));
        Draft d = run(ps);
        assertThat(d.stats().kept()).isEqualTo(100);
        assertThat(d.stats().picked()).isEqualTo(40);                          // 4 * sqrt(100)
        assertThat(d.chapters()).allSatisfy(c -> assertThat(c.picks()).isNotEmpty());
        assertThat(run(filler(5, 0, 100, "cake")).stats().picked()).isEqualTo(5); // tiny album: keep everything good
    }

    @Test
    void picksPreferVarietyOverNearSameHighScorers() {
        List<Photo> ps = new ArrayList<>();
        List<Photo> sameScene = new ArrayList<>();
        for (int i = 0; i < 20; i++) { Photo p = photo(i, 10, 0.35, 2.9, "group"); sameScene.add(p); ps.add(p); }  // cos ~0.89: similar, sharp
        List<Photo> varied = new ArrayList<>();
        for (int i = 0; i < 20; i++) { Photo p = photo(20 + i, 30 + i, 0.3, 2.6, "group"); varied.add(p); ps.add(p); }
        Draft d = run(ps);
        assertThat(CurationEngine.cos(sameScene.get(0).embedding(), sameScene.get(1).embedding())).isBetween(0.8, 0.93);
        assertThat(d.stats().duplicates()).isZero();                           // similar is not duplicate
        Set<UUID> pk = picked(d);
        long fromSame = sameScene.stream().filter(p -> pk.contains(p.id())).count();
        long fromVaried = varied.stream().filter(p -> pk.contains(p.id())).count();
        assertThat(fromVaried).isGreaterThan(fromSame);
    }

    @Test
    void hostOverridesWin() {
        List<Photo> ps = new ArrayList<>(filler(30, 0, 100, "cake"));
        Photo blurry = photo(5, 3, 0.6, 0.9, "cake");
        ps.add(blurry);
        Draft before = run(ps);
        UUID best = before.chapters().get(0).picks().get(0).assetId();
        Draft after = engine.run(ps, Set.of(blurry.id()), Set.of(best));
        assertThat(picked(after)).contains(blurry.id()).doesNotContain(best);
        assertThat(reason(after, best)).isEqualTo("removed_by_you");
        assertThat(after.chapters().get(0).picks().stream().filter(p -> p.assetId().equals(blurry.id())).findFirst().get().reasons()).contains("added_by_you");
    }

    @Test
    void layoutPlacesEveryPickExactlyOnce() {
        List<Photo> ps = new ArrayList<>(filler(40, 0, 100, "cake"));
        ps.addAll(filler(30, 200, 300, "dance"));
        Draft d = run(ps);
        List<UUID> placed = d.pages().stream().flatMap(p -> p.items().stream()).map(Item::assetId).toList();
        assertThat(new HashSet<>(placed)).isEqualTo(picked(d));
        assertThat(placed).doesNotHaveDuplicates();
        assertThat(d.pages().get(0).type()).isEqualTo("cover");
        assertThat(d.pages().stream().map(Page::template).collect(Collectors.toSet())).contains("opener", "trio");
    }

    @Test
    void deterministicRegardlessOfInputOrder() {
        List<Photo> ps = new ArrayList<>(filler(30, 0, 100, "cake"));
        ps.addAll(filler(20, 200, 300, "dance"));
        Draft a = run(ps);
        List<Photo> shuffled = new ArrayList<>(ps);
        Collections.shuffle(shuffled, new Random(7));
        assertThat(run(shuffled)).isEqualTo(a);
    }

    /** WhatsApp reality: EXIF stripped, every photo "uploaded at the same minute". */
    Photo undated(int scene, double noise) {
        seq++;
        return new Photo(new UUID(0, seq), T0.plusSeconds(seq), false, 1200, 800, emb(scene, noise), rnd.nextLong(), 2.6, null, 0.5, 0.01, 0.01,
            0, 0, 0, 0.005, List.of(new Moment("group", 0.1)), List.of(new Swatch("#c92a2a", 1)));
    }

    @Test
    void undatedPhotosAreNotMergedAsBurstsAndChapterByContent() {
        List<Photo> ps = new ArrayList<>();
        for (int sc = 0; sc < 3; sc++) for (int i = 0; i < 10; i++) ps.add(undated(10 + sc * 100, 0.35));   // 3 scenes, similar shots (cos ~0.89)
        Draft d = run(ps);
        assertThat(d.stats().duplicates()).isZero();          // without real capture times, "similar" is not "burst duplicate"
        assertThat(d.chapters()).hasSize(3);                   // grouped by what they show, not by upload minute
    }

    @Test
    void darkPhotosAreCalledDarkNotBlurry() {
        List<Photo> ps = new ArrayList<>(filler(20, 0, 100, "group"));
        Photo darkLowContrast = photo(3, 5, 0.6, 1.2, "group", 0, 0, 0, 0.04, rnd.nextLong());
        ps.add(darkLowContrast);
        assertThat(reason(run(ps), darkLowContrast.id())).isEqualTo("too_dark");
    }

    @Test
    void themeComesFromThePhotos() {
        Draft d = run(filler(10, 0, 100, "cake"));
        double[] accent = CurationEngine.hsl(d.theme().accent());
        double[] paper = CurationEngine.hsl(d.theme().paper());
        assertThat(accent[0] < 0.05 || accent[0] > 0.95).isTrue();           // red photos -> red accent
        assertThat(paper[2]).isGreaterThan(0.9);                               // light paper
        assertThat(run(List.of()).stats().total()).isZero();
    }
}
