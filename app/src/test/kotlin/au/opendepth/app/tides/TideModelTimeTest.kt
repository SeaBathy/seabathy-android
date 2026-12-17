package au.opendepth.app.tides

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Open-Meteo labels the model's sea level 30 minutes early (hourly means stamped at half past,
 * cut down to the hour). Times are put right as they are read, and tides saved offline by older
 * builds, fitted on the early times, are moved to match.
 */
class TideModelTimeTest {

    private val hour = TideCurve.HOUR_MS
    private val half = 30 * 60_000L

    /** 2024-01-01 UTC: a real date, so the nodal cycle is where it really is. */
    private val start = 1_704_067_200_000L

    /** Longitude of the moon's node, radians (Meeus). */
    private fun node(t: Long): Double {
        val centuries = (t / 86_400_000.0 + 2440587.5 - 2451545.0) / 36525.0
        return Math.toRadians(125.0445479 - 1934.1362891 * centuries)
    }

    /** M2 1.2 m, S2 0.4 m, K1 0.35 m, O1 0.2 m, mean 0.3 m, lunar ones following the nodal cycle. */
    private fun truth(t: Long): Double {
        val h = (t - start) / 3_600_000.0
        val n = node(t)
        fun c(speed: Double, amp: Double, phaseDeg: Double, f: Double = 1.0, uDeg: Double = 0.0) =
            f * amp * cos(Math.toRadians(speed * h - phaseDeg + uDeg))
        return 0.3 +
            c(28.9841042, 1.2, 40.0, 1.0004 - 0.0373 * cos(n), -2.14 * sin(n)) +
            c(30.0, 0.4, 75.0) +
            c(15.0410686, 0.35, 200.0, 1.0060 + 0.1150 * cos(n), -8.86 * sin(n)) +
            c(13.9430356, 0.2, 10.0, 1.0089 + 0.1871 * cos(n), 10.80 * sin(n))
    }

    /** A marine API reply: unix seconds and heights (null for a gap), as Open-Meteo sends them. */
    private fun reply(timesSeconds: List<Long>, heights: List<Double?>): JsonObject = JsonObject().apply {
        addProperty("latitude", -21.1)
        addProperty("longitude", 149.25)
        add("hourly", JsonObject().apply {
            add("time", JsonArray().apply { timesSeconds.forEach { add(it) } })
            add("sea_level_height_msl", JsonArray().apply { heights.forEach { if (it == null) add(JsonNull.INSTANCE) else add(it) } })
        })
    }

    @Test
    fun `times on the hour are read 30 minutes later`() {
        val seconds = List(10) { start / 1000 + it * 3600L }
        val heights = List(10) { if (it == 4) null else it * 0.1 }
        val root = reply(seconds, heights)
        val read = parseModelHourly(root)
        assertEquals(MODEL_TIME_SHIFT_MS, read.shiftMs)
        assertEquals(half, MODEL_TIME_SHIFT_MS)
        val kept = (0 until 10).filter { it != 4 }
        assertArrayEquals(LongArray(kept.size) { start + kept[it] * hour + half }, read.timesMillis)
        for (i in kept.indices) assertEquals(kept[i] * 0.1, read.heightsM[i], 0.0)
        // The reply itself (what is cached) is left as it came.
        assertEquals(start / 1000, root.getAsJsonObject("hourly").getAsJsonArray("time")[0].asLong)
        // Read again, as a cached forecast is, it moves by the same 30 minutes, not twice.
        assertArrayEquals(read.timesMillis, parseModelHourly(JsonParser.parseString(root.toString()).asJsonObject).timesMillis)
    }

    @Test
    fun `times at half past are read as they are`() {
        // As Open-Meteo would send them if it gave the hourly means their own times.
        val seconds = List(10) { start / 1000 + 1800 + it * 3600L }
        val read = parseModelHourly(reply(seconds, List(10) { 0.5 }))
        assertEquals(0L, read.shiftMs)
        assertArrayEquals(LongArray(10) { start + half + it * hour }, read.timesMillis)
        assertEquals(0L, modelTimeShiftMs(longArrayOf(start, start + half)))
        assertEquals(MODEL_TIME_SHIFT_MS, modelTimeShiftMs(longArrayOf(start, start + hour)))
    }

    @Test(expected = TideStore.TooFarFromSea::class)
    fun `a reply with hardly any heights is too far from the sea`() {
        parseModelHourly(reply(List(10) { start / 1000 + it * 3600L }, List(10) { if (it < 5) 0.2 else null }))
    }

    private fun saved(harmonics: TideHarmonics, shiftMs: Long) = SavedTides(
        harmonics = harmonics,
        untilMillis = start + 400L * 24 * hour,
        requestLat = -21.1,
        requestLng = 149.25,
        modelLat = -21.083,
        modelLng = 149.25,
        savedMillis = start,
        timeShiftMs = shiftMs
    )

    /** The file an older build wrote: the same, without the time shift. */
    private fun olderFile(e: SavedTides): String =
        JsonParser.parseString(savedTidesJson(e)).asJsonObject.apply { remove("timeShiftMs") }.toString()

    private fun exampleHarmonics(epoch: Long): TideHarmonics {
        val n = TideHarmonics.CONSTITUENTS.size
        val cosines = DoubleArray(n)
        val sines = DoubleArray(n)
        fun set(name: String, amp: Double, phaseDeg: Double) {
            val i = TideHarmonics.CONSTITUENTS.indexOfFirst { it.name == name }
            cosines[i] = amp * cos(Math.toRadians(phaseDeg))
            sines[i] = amp * sin(Math.toRadians(phaseDeg))
        }
        set("M2", 1.2, 40.0); set("S2", 0.4, 75.0); set("K1", 0.35, 200.0); set("O1", 0.2, 10.0)
        return TideHarmonics(0.3, cosines, sines, epochMillis = epoch)
    }

    @Test
    fun `tides saved by an older build predict 30 minutes later than before`() {
        // Fitted on the early times: the epoch, one of the samples' times, is on the hour.
        val before = exampleHarmonics(start + 200 * hour)
        val (moved, rewrite) = readSavedTides(olderFile(saved(before, 0L)))
        assertTrue(rewrite)
        assertEquals(before.epochMillis + half, moved.harmonics.epochMillis)
        assertEquals(MODEL_TIME_SHIFT_MS, moved.timeShiftMs)
        // What the old file said for a time is now said for 30 minutes later; a month on, a year on.
        for (t in listOf(start, start + 700 * hour + 17 * 60_000L, start + 365L * 24 * hour + 5 * hour)) {
            assertEquals(before.heightAt(t), moved.harmonics.heightAt(t + half), 1e-3)
        }
        assertEquals(before.mean, moved.harmonics.mean, 0.0)
        // Found from hourly samples first, which now fall half an hour apart: a few mm either way.
        assertEquals(before.lowestAstronomical(start), moved.harmonics.lowestAstronomical(start), 0.005)

        // Written back, it reads the same and isn't moved again.
        val (again, rewriteAgain) = readSavedTides(savedTidesJson(moved))
        assertFalse(rewriteAgain)
        assertEquals(moved.harmonics.epochMillis, again.harmonics.epochMillis)
        assertEquals(moved.harmonics.heightAt(start + 50 * hour), again.harmonics.heightAt(start + 50 * hour), 1e-12)
    }

    @Test
    fun `tides saved now are read back unchanged`() {
        // Fitted on times put right: the epoch is at half past.
        val now = saved(exampleHarmonics(start + 200 * hour + half), MODEL_TIME_SHIFT_MS)
        val (read, rewrite) = readSavedTides(savedTidesJson(now))
        assertFalse(rewrite)
        assertEquals(now.harmonics.epochMillis, read.harmonics.epochMillis)
        assertEquals(MODEL_TIME_SHIFT_MS, read.timeShiftMs)
        assertEquals(now.untilMillis, read.untilMillis)
        assertEquals(now.harmonics.heightAt(start + 77 * hour), read.harmonics.heightAt(start + 77 * hour), 1e-12)
        // An older build's file fitted on half-past times (had Open-Meteo put them right) isn't moved.
        val (halfPast, _) = readSavedTides(olderFile(now))
        assertEquals(now.harmonics.epochMillis, halfPast.harmonics.epochMillis)
        assertEquals(0L, halfPast.timeShiftMs)
    }

    @Test
    fun `a forecast and saved tides from an older build join without a step`() {
        // A year of the model as an older build downloaded it: heights 30 minutes late for their labels.
        val labels = LongArray(24 * 365) { start + it * hour }
        val oldFit = TideHarmonics.fit(labels, DoubleArray(labels.size) { truth(labels[it] + half) })
        assertEquals(0L, Math.floorMod(oldFit.epochMillis, hour))
        val migrated = readSavedTides(olderFile(saved(oldFit, 0L))).first.harmonics

        // Today's forecast, as downloaded: ten days on the hour, with 5 cm of weather on top.
        val first = start + 370L * 24 * hour
        val seconds = List(240) { first / 1000 + it * 3600L }
        val read = parseModelHourly(reply(seconds, seconds.map { truth(it * 1000 + half) + 0.05 }))
        val raw = TideCurve(read.timesMillis, read.heightsM)

        // Over the forecast the saved tides now agree with it but for the weather; unmoved, by up to 0.3 m.
        var worstMoved = 0.0
        var worstOld = 0.0
        for (t in read.timesMillis) {
            worstMoved = maxOf(worstMoved, abs(raw.heightAt(t)!! - 0.05 - migrated.heightAt(t)))
            worstOld = maxOf(worstOld, abs(raw.heightAt(t)!! - 0.05 - oldFit.heightAt(t)))
        }
        assertTrue("moved $worstMoved", worstMoved < 0.005)
        assertTrue("not moved $worstOld", worstOld > 0.15)

        val now = first + 24 * hour
        val joined = joinedCurve(raw, migrated, untilMillis = now + 30L * 24 * hour, nowMillis = now)
        // The joined hours are the forecast's own: it goes through every one of its samples.
        for (t in read.timesMillis) assertEquals(raw.heightAt(t)!!, joined.heightAt(t)!!, 1e-12)
        // Across the seam the gap to the true tide eases from the weather's 5 cm to nothing, with no step.
        val end = read.timesMillis.last()
        var previous = joined.heightAt(end - 6 * hour)!! - truth(end - 6 * hour)
        var t = end - 6 * hour + 60_000L
        while (t <= end + 30 * hour) {
            val gap = joined.heightAt(t)!! - truth(t)
            assertTrue("step of ${gap - previous} at ${(t - end) / 60_000} min", abs(gap - previous) < 0.001)
            assertTrue("gap $gap", gap > -0.01 && gap < 0.06)
            previous = gap
            t += 60_000L
        }
        assertEquals(0.0, joined.heightAt(end + 25 * hour)!! - truth(end + 25 * hour), 0.005)
    }
}
