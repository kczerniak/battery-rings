package cloud.kanvos.battwidget

/**
 * Ramki protokołu SPP słuchawek Galaxy Buds (Buds+ i nowsze, w tym Buds2).
 * Opis protokołu na podstawie projektu GalaxyBudsClient (reverse engineering).
 *
 * [SOM 0xFD][nagłówek 2B LE: bity 0-9 = rozmiar, 0x1000 = typ, 0x2000 = fragment]
 * [ID 1B][payload: rozmiar-3 B][CRC16 2B LE][EOM 0xDD]
 * Rozmiar = ID + payload + CRC. Wariant "SMEP" używa 0xFC/0xCC.
 */
object BudsProtocol {
    const val MSG_STATUS_UPDATED = 0x60
    const val MSG_EXTENDED_STATUS_UPDATED = 0x61

    private const val SOM = 0xFD
    private const val EOM = 0xDD
    private const val SMEP_SOM = 0xFC
    private const val SMEP_EOM = 0xCC

    class Message(val id: Int, val payload: ByteArray, val crcOk: Boolean)

    data class Battery(
        val left: Int,
        val right: Int,
        val case: Int,
        val leftCharging: Boolean?,
        val rightCharging: Boolean?,
        val caseCharging: Boolean?,
    )

    /** Składa wiadomości z kawałków strumienia RFCOMM. */
    class Parser {
        private var buf = ByteArray(0)

        fun feed(data: ByteArray, len: Int): List<Message> {
            buf += data.copyOf(len)
            val out = mutableListOf<Message>()
            while (true) {
                // przewiń do początku ramki
                val start = buf.indexOfFirst { it.u() == SOM || it.u() == SMEP_SOM }
                if (start < 0) { buf = ByteArray(0); break }
                if (start > 0) buf = buf.copyOfRange(start, buf.size)
                if (buf.size < 3) break

                val header = buf[1].u() or (buf[2].u() shl 8)
                val size = header and 0x3FF
                val total = size + 4
                if (size < 3) { buf = buf.copyOfRange(1, buf.size); continue }
                if (buf.size < total) break

                val eom = buf[total - 1].u()
                val som = buf[0].u()
                val eomOk = (som == SOM && eom == EOM) || (som == SMEP_SOM && eom == SMEP_EOM)
                if (!eomOk) { buf = buf.copyOfRange(1, buf.size); continue }

                val id = buf[3].u()
                val payload = buf.copyOfRange(4, 4 + size - 3)
                val crcLo = buf[4 + size - 3].u()
                val crcHi = buf[4 + size - 2].u()
                val crc = crc16(byteArrayOf(id.toByte()) + payload)
                out += Message(id, payload, crc == (crcHi shl 8 or crcLo))
                buf = buf.copyOfRange(total, buf.size)
            }
            return out
        }
    }

    /** Bateria z wiadomości statusu, null jeśli to inna wiadomość. */
    fun battery(msg: Message): Battery? {
        val p = msg.payload
        return when (msg.id) {
            // [rev, L, R, coupled, main, placement, case, charging?]
            MSG_STATUS_UPDATED -> if (p.size < 7) null else {
                val chg = if (p.size >= 8) p[7].u() else null
                Battery(
                    left = p[1].u(), right = p[2].u(), case = p[6].u(),
                    leftCharging = chg?.let { it and 0x10 != 0 },
                    rightCharging = chg?.let { it and 0x04 != 0 },
                    caseCharging = chg?.let { it and 0x01 != 0 },
                )
            }
            // [rev, earType, L, R, coupled, main, placement, case, ...]
            MSG_EXTENDED_STATUS_UPDATED -> if (p.size < 8) null else Battery(
                left = p[2].u(), right = p[3].u(), case = p[7].u(),
                leftCharging = null, rightCharging = null, caseCharging = null,
            )
            else -> null
        }
    }

    /** CRC-16/CCITT (XMODEM): poly 0x1021, init 0. */
    fun crc16(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.u() shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
            }
        }
        return crc and 0xFFFF
    }

    fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it.u()) }

    private fun Byte.u() = toInt() and 0xFF
}
