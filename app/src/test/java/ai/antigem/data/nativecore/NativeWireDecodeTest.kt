package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The versioned little-endian payloads decoded by the native bridges. */
class NativeWireDecodeTest {

    private fun buffer(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    @Test
    fun indexEntryWithTheMinimumFixedTailDecodes() {
        val path = "a"
        // after the path length: path + oid(20) + mode/size/mtime/nanos(16) + stage(1) = 38 bytes
        val buffer = buffer(8 + 4 + path.length + 20 + 16 + 1)
        buffer.putInt(0x4B4D4901) // INDEX_MAGIC
        buffer.putInt(1)
        buffer.putInt(path.length)
        buffer.put(path.toByteArray())
        buffer.put(ByteArray(20) { 7 })
        buffer.putInt(0x81A4) // 0o100644
        buffer.putInt(42)
        buffer.putInt(1000)
        buffer.putInt(500)
        buffer.put(0)
        val entries = NativeGit.decodeIndex(buffer.array())
        assertNotNull(entries)
        assertEquals(1, entries!!.size)
        assertEquals(path, entries[0].path)
        assertEquals(42, entries[0].size)
        assertEquals(0x81A4, entries[0].mode)
        assertEquals(1000, entries[0].mtimeSeconds)
        assertEquals(500, entries[0].mtimeNanos)
        assertEquals(0, entries[0].stage)
    }

    @Test
    fun indexPathLongerThanTheFixedTailIsRejected() {
        val buffer = buffer(8 + 4 + 1)
        buffer.putInt(0x4B4D4901) // INDEX_MAGIC
        buffer.putInt(1)
        buffer.putInt(1) // one path byte, but no room for oid/mode/size/mtime/stage
        buffer.put('a'.code.toByte())
        assertNull(NativeGit.decodeIndex(buffer.array()))
    }

    @Test
    fun summaryStepsUseTheMinimumTwentyFiveByteStride() {
        // 4 minimal steps: 12-byte header + 4 * 25 bytes, over the old /29 estimate but valid
        val steps = 4
        val buffer = buffer(12 + steps * 25)
        buffer.putInt(0x4B545301) // SUMMARIES_MAGIC
        buffer.putInt(2) // last user step index
        buffer.putInt(steps)
        repeat(steps) { i ->
            buffer.putInt(i)
            buffer.putInt(i)
            buffer.put(if (i == 2) 1.toByte() else 0.toByte())
            repeat(4) { buffer.putInt(0) }
        }
        val summaries = NativeTrajectory.decodeSummaries(buffer.array())
        assertNotNull(summaries)
        assertEquals(2, summaries!!.lastUserStepIndex)
        assertEquals(steps, summaries.steps.size)
        assertEquals(true, summaries.steps[2].isUser)
    }
}
