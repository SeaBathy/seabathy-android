package au.opendepth.app.diagnostics

import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The app starts the log as it starts (SeaBathyApp), and the chart screen calls init again:
 * the second call must change nothing, so a background start and the screen log to one file.
 */
class DiagnosticLogInitFix162Test {

    @get:Rule
    val temp = TemporaryFolder()

    /** The log is one per process: each test starts with none, and leaves none behind (its folder is deleted after). */
    private fun clearLog() {
        DiagnosticLog::class.java.getDeclaredField("logFile").apply { isAccessible = true }.set(DiagnosticLog, null)
    }

    @Before
    fun noLogBefore() {
        clearLog()
    }

    @After
    fun noLogAfter() {
        clearLog()
    }

    /** Just enough of a Context for init: its files folder, and no external storage. */
    private fun contextWith(dir: File) = object : ContextWrapper(null) {
        override fun getFilesDir(): File = dir
        override fun getExternalFilesDir(type: String?): File? = null
    }

    @Test
    fun `a second init keeps the first log file and lines go to it`() {
        val appDir = temp.newFolder("app")
        DiagnosticLog.init(contextWith(appDir))
        val first = DiagnosticLog.file()
        assertNotNull(first)
        assertEquals(File(appDir, "logs"), first!!.parentFile)

        DiagnosticLog.init(contextWith(temp.newFolder("again")))
        assertEquals(first, DiagnosticLog.file())

        DiagnosticLog.log("Fix162", "line from a background start")
        assertTrue(first.readText().contains("[Fix162] line from a background start"))
    }
}
