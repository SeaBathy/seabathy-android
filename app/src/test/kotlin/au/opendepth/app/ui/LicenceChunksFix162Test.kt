package au.opendepth.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicenceChunksFix162Test {

    private fun paragraphs(count: Int): String =
        (1..count).joinToString("\n\n") { n -> "Paragraph $n " + "x".repeat(n % 40 * 7) + "\nits second line" }

    @Test
    fun blocksAreWholeParagraphsThatJoinBackIntoTheText() {
        val text = paragraphs(300)
        val chunks = licenceChunks(text, target = 1_000)
        assertTrue(chunks.size > 10)
        // Each block ends at a blank line between paragraphs, which is left out.
        assertEquals(text, chunks.joinToString("\n\n"))
    }

    @Test
    fun everyBlockButTheLastIsAtLeastTheTarget() {
        val chunks = licenceChunks(paragraphs(300), target = 1_000)
        chunks.dropLast(1).forEach { assertTrue(it.length >= 1_000 - 1) }
    }

    @Test
    fun noBlockStartsOrEndsWithABlankLine() {
        val text = "\n\n  \nFirst\n\n\n\nSecond\n   \nThird\n\n"
        val chunks = licenceChunks(text, target = 3)
        chunks.forEach { chunk ->
            assertFalse(chunk.lines().first().isBlank())
            assertFalse(chunk.lines().last().isBlank())
        }
        assertEquals(listOf("First", "Second", "Third"), chunks)
    }

    @Test
    fun aParagraphLongerThanTheTargetStaysWhole() {
        val long = (1..50).joinToString("\n") { "line $it of one long paragraph" }
        val chunks = licenceChunks("Short\n\n$long\n\nAfter", target = 100)
        assertTrue(chunks.any { it.contains(long) })
    }

    @Test
    fun emptyTextHasNoBlocks() {
        assertEquals(emptyList<String>(), licenceChunks(""))
        assertEquals(emptyList<String>(), licenceChunks("\n \n\n"))
    }

    @Test
    fun theAppsLicenceFileIsSplitWithNothingLost() {
        val file = listOf(File("src/main/assets/licenses.txt"), File("app/src/main/assets/licenses.txt"))
            .firstOrNull { it.isFile } ?: return
        val text = file.readText()
        val chunks = licenceChunks(text)
        assertTrue(chunks.size > 20)
        assertEquals(
            text.lines().filter { it.isNotBlank() },
            chunks.flatMap { it.lines() }.filter { it.isNotBlank() }
        )
    }
}
