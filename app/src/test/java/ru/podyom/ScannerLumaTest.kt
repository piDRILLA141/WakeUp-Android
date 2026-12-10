package ru.podyom

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.podyom.missions.copyScannerLuma

class ScannerLumaTest {
    @Test fun copiesPaddedRowsFromTheBufferPosition() {
        val source = ByteBuffer.wrap(byteArrayOf(99, 1, 2, 3, 0, 4, 5, 6)).apply { position(1) }
        val target = ByteArray(6)
        copyScannerLuma(source, width = 3, height = 2, rowStride = 4, pixelStride = 1, target)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), target)
        assertEquals(1, source.position())
    }

    @Test fun handlesNonContiguousPixels() {
        val source = ByteBuffer.wrap(byteArrayOf(99, 1, 0, 2, 0, 0, 3, 0, 4)).apply { position(1) }
        val target = ByteArray(4)
        copyScannerLuma(source, width = 2, height = 2, rowStride = 5, pixelStride = 2, target)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), target)
    }
}
