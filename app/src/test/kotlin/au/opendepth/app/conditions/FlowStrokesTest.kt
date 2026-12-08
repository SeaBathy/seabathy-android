package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Test

class FlowStrokesTest {

    @Test
    fun `a segment is a solid core with a one pixel fade either side, reaching half its width past each end`() {
        val strokes = FlowStrokes(4)
        strokes.add(10f, 20f, 30f, 20f, width = 3f, alpha = 200)
        assertEquals(1, strokes.size)
        assertEquals(16, strokes.vertexCount)
        assertEquals(18, strokes.indexCount)
        val v = strokes.vertices
        // Start end, pushed back 1.5 px: outer, core, core, outer across the line (y), 2 and 1 px out.
        val xs = (0 until 4).map { v[it * 2] }
        val ys = (0 until 4).map { v[it * 2 + 1] }
        xs.forEach { assertEquals(8.5f, it, 1e-5f) }
        assertEquals(listOf(22f, 21f, 19f, 18f), ys)
        // Far end, 1.5 px past (30, 20).
        (4 until 8).forEach { assertEquals(31.5f, v[it * 2], 1e-5f) }
        val clear = 0x00FFFFFF
        val solid = (200 shl 24) or 0xFFFFFF
        assertEquals(listOf(clear, solid, solid, clear, clear, solid, solid, clear), strokes.colors.take(8))
        assertEquals(listOf<Short>(0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6), strokes.indices.take(18))
    }

    @Test
    fun `later segments use their own vertices, and no-length or extra segments are left out`() {
        val strokes = FlowStrokes(2)
        strokes.add(0f, 0f, 0f, 0f, 2f, 255)
        assertEquals(0, strokes.size)
        strokes.add(0f, 0f, 0f, 10f, 2f, 255)
        strokes.add(5f, 5f, 8f, 9f, 2f, 255)
        strokes.add(1f, 1f, 2f, 2f, 2f, 255)
        assertEquals(2, strokes.size)
        assertEquals(8, strokes.indices[18].toInt())
        // A vertical line: across it is x.
        assertEquals(-1.5f, strokes.vertices[0], 1e-5f)
        assertEquals(1.5f, strokes.vertices[6], 1e-5f)
        assertEquals(-1f, strokes.vertices[1], 1e-5f)
        strokes.clear()
        assertEquals(0, strokes.indexCount)
    }

    @Test
    fun `capacity stops at what 16-bit indices can number`() {
        assertEquals(FlowStrokes.MAX_SEGMENTS, FlowStrokes(1_000_000).capacity)
        val strokes = FlowStrokes(FlowStrokes.MAX_SEGMENTS)
        assertEquals(65_535, strokes.indices.maxOf { it.toInt() and 0xFFFF })
    }
}
