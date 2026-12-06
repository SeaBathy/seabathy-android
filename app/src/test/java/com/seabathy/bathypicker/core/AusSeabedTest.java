package com.seabathy.bathypicker.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.Assume;
import org.junit.Test;

/** Australia from AusSeabed when IMAS's server fails or refuses: the list, what a box gets, and (live) a real build. */
public class AusSeabedTest {

    private static AusSeabed.Sources sources() throws Exception {
        return AusSeabed.parse(new String(Files.readAllBytes(new File("src/main/assets/bathypicker/ausseabed.json").toPath()), StandardCharsets.UTF_8));
    }

    private static final double[] MONKEY_MIA = {113.70, -25.82, 113.78, -25.74};
    private static final double[] HOBART = {147.30, -43.10, 147.45, -42.95};

    @Test
    public void listHasTheNationalModelRegionalModelsAndSurveys() throws Exception {
        AusSeabed.Sources s = sources();
        assertTrue(s.wcs.startsWith("https://warehouse.ausseabed.gov.au/"));
        long bases = s.models.stream().filter(m -> "base".equals(m.g)).count();
        assertEquals(1, bases);
        assertTrue(s.models.stream().anyMatch(m -> "regional".equals(m.g) && m.res == 30));
        assertTrue(s.surveys.size() > 300);
        // GA's national 50 m compilation stays out (ship-track streaks and wrong values near the coast).
        assertFalse(s.models.stream().anyMatch(m -> m.name.contains("national multibeam compilation")));
    }

    @Test
    public void monkeyMiaGetsTheNationalModelUnderTheSharkBaySurvey() throws Exception {
        List<AusSeabed.Layer> got = AusSeabed.choose(sources(), MONKEY_MIA);
        assertEquals("base", got.get(0).g);
        assertTrue(got.stream().anyMatch(l -> l.url != null && l.url.contains("20170029S_SharkBay")));
        // Laid bottom first: models, then surveys coarsest first.
        double last = Double.MAX_VALUE;
        for (AusSeabed.Layer l : got) {
            if (!"surveys".equals(l.g)) continue;
            assertTrue(l.res <= last);
            last = l.res;
        }
    }

    @Test
    public void detailIsTenMetresUnlessTheSizeLimitNeedsCoarser() {
        assertEquals(10.0, AusSeabed.resolution(HOBART, 500.0 * 1048576), 0.01);
        assertTrue(AusSeabed.resolution(new double[]{146.0, -44.0, 147.0, -43.0}, 100.0 * 1048576) > 10);
    }

    private static Surveys catalogue() throws Exception {
        return Surveys.parse(new String(Files.readAllBytes(new File("src/main/assets/bathypicker/surveys.json").toPath()), StandardCharsets.UTF_8), "test");
    }

    private static AusSeabed.Layer byUrlEnd(AusSeabed.Sources s, String end) {
        for (AusSeabed.Layer l : s.surveys) if (l.url != null && l.url.endsWith(end)) return l;
        throw new AssertionError("no layer " + end);
    }

    @Test
    public void surveysTakeTheCataloguesShiftToSeaLevelSizeAndOverviews() throws Exception {
        AusSeabed.Sources s = sources();
        assertEquals(0.0, byUrlEnd(s, "bathy4452_01m.tif").shiftM, 0.0);
        AusSeabed.matchCatalogue(s, catalogue());
        AusSeabed.Layer bynoe = byUrlEnd(s, "bathy4452_01m.tif");
        assertEquals(1.33, bynoe.shiftM, 1e-9);
        assertEquals(1, bynoe.sign);
        assertTrue(bynoe.bytes > 0);
        assertEquals(0, bynoe.overviews);
        assertEquals(0.98, byUrlEnd(s, "Clarence_Strait_Bathymetry_2019_4m_20212201T2318.tif").shiftM, 1e-9);
        long shifted = s.surveys.stream().filter(l -> l.shiftM != 0).count();
        assertTrue("shifted " + shifted, shifted >= 10);
        // Models and map-server layers keep no shift.
        assertTrue(s.models.stream().allMatch(l -> l.shiftM == 0 && l.sign == 1));
    }

    @Test
    public void aShiftInTheListItselfIsReadAndChecked() {
        String json = "{\"wcs\":\"https://warehouse.ausseabed.gov.au/geoserver/ows\",\"models\":[],\"surveys\":["
                + "{\"k\":\"cog\",\"name\":\"a\",\"res\":1,\"bbox\":[150,-30,150.1,-29.9],\"url\":\"https://x/a.tif\",\"shift_m\":1.2,\"bytes\":5000,\"overviews\":0},"
                + "{\"k\":\"cog\",\"name\":\"b\",\"res\":1,\"bbox\":[150,-30,150.1,-29.9],\"url\":\"https://x/b.tif\",\"shift_m\":40}]}";
        AusSeabed.Sources s = AusSeabed.parse(json);
        assertEquals(1.2, s.surveys.get(0).shiftM, 1e-9);
        assertEquals(5000, s.surveys.get(0).bytes);
        assertEquals(0, s.surveys.get(0).overviews);
        assertEquals("a shift over 10 m is not believed", 0.0, s.surveys.get(1).shiftM, 0.0);
        assertEquals(-1, s.surveys.get(1).bytes);
    }

    @Test
    public void theDownloadCountsSurveyFilesWithoutOverviewsAtTheirOwnDetail() throws Exception {
        AusSeabed.Sources s = sources();
        AusSeabed.matchCatalogue(s, catalogue());
        double[] darwin = {130.80, -12.45, 130.90, -12.35};
        double est = AusSeabed.estBytes(darwin, 10);
        assertTrue(AusSeabed.downloadBytes(s, darwin, 10) > 5 * est);
        assertEquals(est * 4.7 + 50e6, AusSeabed.needBytes(darwin, 10), 1);
    }

    @Test
    public void surveyCellsFarBelowTheDepthsUnderThemAreDropped() {
        assertTrue("an undeclared fill value", Builder.falseDepth(-9999f, -20f));
        assertTrue("an empty cell averaged into an overview", Builder.falseDepth(-150f, -20f));
        assertTrue("deeper than any sea", Builder.falseDepth(-11500f, Builder.NODATA));
        assertFalse(Builder.falseDepth(-110f, -20f));
        assertFalse(Builder.falseDepth(-2500f, -2000f));
        assertFalse("nothing under it to compare", Builder.falseDepth(-3000f, Builder.NODATA));
        assertFalse("shallower than the model is always kept", Builder.falseDepth(-2f, -40f));
    }

    /** A real build from AusSeabed's servers. Run with -Dausseabed.live=true (it downloads a few megabytes). */
    @Test
    public void liveBuildsMonkeyMiaAndHobart() throws Exception {
        Assume.assumeTrue(Boolean.getBoolean("ausseabed.live") || "1".equals(System.getenv("AUSSEABED_LIVE")));
        AusSeabed.Sources src = sources();
        ExecutorService net = Executors.newFixedThreadPool(8);
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            for (double[] box : new double[][]{MONKEY_MIA, HOBART}) {
                File work = Files.createTempDirectory("aus").toFile();
                File out = new File(work, "out.tif");
                Job job = new Job();
                assertTrue(job.start());
                double res = AusSeabed.resolution(box, 500.0 * 1048576);
                AusSeabed.Prepared prep = AusSeabed.prepare(src, box, res, work, World.HTTP, net, job, null);
                Builder builder;
                try (RandomAccessFile raf = new RandomAccessFile(out, "rw")) {
                    builder = new Builder(prep.plan, job, new TileSource(net, 256L << 20), workers);
                    builder.workDir = work;
                    builder.run(raf.getChannel(), raf.getChannel());
                } finally {
                    prep.cleanup();
                }
                long surveyPx = 0;
                for (java.util.Map.Entry<String, Long> e : builder.layerPixels.entrySet()) {
                    AusSeabed.Layer l = prep.byId.get(e.getKey());
                    if (l != null && "surveys".equals(l.g)) surveyPx += e.getValue();
                }
                System.out.printf("%s: %d bytes at %s m, base %d px, survey %d px, layers %s, credit %s%n",
                        java.util.Arrays.toString(box), out.length(), res, builder.basePixels, surveyPx, builder.layerPixels,
                        AusSeabed.creditLine(prep, builder.layerPixels));
                assertTrue(out.length() > 100_000);
                assertTrue("the surveys gave nothing", surveyPx > 0);
            }
        } finally {
            net.shutdownNow();
            workers.shutdownNow();
        }
    }
}
