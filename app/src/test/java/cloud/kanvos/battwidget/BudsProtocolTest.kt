package cloud.kanvos.battwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BudsProtocolTest {
    private fun frame(id: Int, payload: ByteArray): ByteArray {
        val size = 1 + payload.size + 2
        val crc = BudsProtocol.crc16(byteArrayOf(id.toByte()) + payload)
        return byteArrayOf(0xFD.toByte(), (size and 0xFF).toByte(), (size shr 8).toByte(), id.toByte()) +
            payload + byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte(), 0xDD.toByte())
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun crcResidueIsZero() {
        // właściwość CRC, na której opiera się dekoder GalaxyBudsClient
        val data = bytes(0x60, 1, 80, 78)
        val crc = BudsProtocol.crc16(data)
        assertEquals(0, BudsProtocol.crc16(data + bytes(crc shr 8, crc and 0xFF)))
    }

    @Test fun parsesStatusSplitAcrossChunksWithGarbage() {
        val f = frame(0x60, bytes(1, 80, 78, 1, 0, 0x11, 45, 0x11))
        val stream = bytes(0x00, 0x42) + f + frame(0x61, bytes(3, 2, 55, 54, 1, 0, 0x11, 60, 0, 0))
        val p = BudsProtocol.Parser()
        val out = p.feed(stream.copyOfRange(0, 7), 7) + p.feed(stream.copyOfRange(7, stream.size), stream.size - 7)
        assertEquals(2, out.size)
        assertTrue(out.all { it.crcOk })

        val a = BudsProtocol.battery(out[0])!!
        assertEquals(listOf(80, 78, 45), listOf(a.left, a.right, a.case))
        assertEquals(true, a.leftCharging); assertEquals(false, a.rightCharging); assertEquals(true, a.caseCharging)

        val b = BudsProtocol.battery(out[1])!!
        assertEquals(listOf(55, 54, 60), listOf(b.left, b.right, b.case))
    }
}
