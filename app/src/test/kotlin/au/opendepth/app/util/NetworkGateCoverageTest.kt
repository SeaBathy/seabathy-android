package au.opendepth.app.util

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every way the app reaches the internet goes through the offline test's gate: each OkHttp
 * client adds [NetworkGate.interceptor] where it is built, and each HttpURLConnection is
 * opened just after [NetworkGate.check]. A new client without it fails here.
 */
class NetworkGateCoverageTest {

    private val sources: List<File> = listOf(File("src/main/kotlin"), File("src/main/java"))
        .flatMap { root -> root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }

    @Test
    fun `the sources were found`() {
        assertTrue("run from the app module", sources.size > 100)
    }

    @Test
    fun `every OkHttp client is built with the gate`() {
        val missing = mutableListOf<String>()
        var seen = 0
        for (file in sources) {
            val lines = file.readLines()
            lines.forEachIndexed { i, line ->
                if (!line.contains("OkHttpClient.Builder()") && !Regex("""\bOkHttpClient\(\)""").containsMatchIn(line)) return@forEachIndexed
                if (file.name == "NetworkGate.kt") return@forEachIndexed
                seen++
                val following = lines.subList(i, minOf(lines.size, i + 6)).joinToString("\n")
                if (!following.contains("NetworkGate.interceptor")) missing += "${file.path}:${i + 1}"
            }
        }
        assertTrue("no OkHttp clients found", seen >= 8)
        assertTrue("OkHttp clients without NetworkGate.interceptor: $missing", missing.isEmpty())
    }

    @Test
    fun `every HttpURLConnection is checked first`() {
        val missing = mutableListOf<String>()
        var seen = 0
        for (file in sources) {
            val lines = file.readLines()
            lines.forEachIndexed { i, line ->
                if (!line.contains("openConnection(")) return@forEachIndexed
                seen++
                val before = lines.subList(maxOf(0, i - 3), i + 1).joinToString("\n")
                if (!before.contains("NetworkGate.check(")) missing += "${file.path}:${i + 1}"
            }
        }
        assertTrue("no connections found", seen >= 4)
        assertTrue("HttpURLConnections opened without NetworkGate.check: $missing", missing.isEmpty())
    }

    @Test
    fun `MapLibre is given the gated client`() {
        val text = File("src/main/kotlin/au/opendepth/app/map/LocalTileConnectivity.kt").readText()
        assertTrue(text.contains("HttpRequestUtil.setOkHttpClient(NetworkGate.mapLibreClient())"))
    }
}
