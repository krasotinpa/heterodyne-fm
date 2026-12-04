package fm.heterodyne.app.rds

/** Complete decoded fields only. Publication policy belongs to the receiver acceptance decision. */
internal class RdsText {
    var pi: Int? = null; private set
    private val name = Segments(8)
    private val message = Segments(64, terminated = true)
    private var rtMode = -1
    val ps get() = name.complete(8)
    val rt get() = message.complete(if (rtMode and 0x800 == 0) 64 else 32)

    fun clear() {
        pi = null
        name.clear()
        message.clear()
        rtMode = -1
    }

    fun discardIncomplete() {
        if (ps == null) name.clear()
        if (rt == null) message.clear()
    }

    fun group(a: Int?, b: Int?, c: Int?, d: Int?) {
        val versionB = b != null && b and 0x800 != 0
        if (versionB && a != null && c != null && c != a) return
        val programme = a ?: c?.takeIf { versionB } ?: return
        if (pi != programme) {
            clear()
            pi = programme
        }
        if (b == null) return // A can identify a new programme even when its group type is unknown.
        when (b ushr 12) {
            0 -> name.put(2 * (b and 3), d)
            2 -> {
                val mode = b and 0x810 // version and text A/B flag
                if (mode != rtMode) {
                    message.clear()
                    rtMode = mode
                }
                val address = b and 15
                if (versionB) message.put(2 * address, d)
                else message.put(4 * address, c, d)
            }
        }
    }

    private class Segments(size: Int, private val terminated: Boolean = false) {
        private val bytes = IntArray(size) { -1 }
        private var last = bytes.lastIndex

        fun clear() {
            bytes.fill(-1)
            last = bytes.lastIndex
        }

        fun put(offset: Int, first: Int?, second: Int? = null) {
            fun octet(i: Int): Int? {
                val pair = (if (i < 2) first else second) ?: return null
                return if (i % 2 == 0) pair ushr 8 else pair and 255
            }
            val length = if (second == null) 2 else 4
            for (i in 0 until length) {
                val at = offset + i
                if (at > last) break
                val next = octet(i) ?: continue
                if (bytes[at] >= 0 && bytes[at] != next) {
                    clear()
                    break
                }
                if (terminated && next == 13) break
            }
            for (i in 0 until length) {
                val at = offset + i
                if (at > last) break
                val next = octet(i) ?: continue
                bytes[at] = next
                if (terminated && next == 13) {
                    last = at
                    break
                }
            }
        }

        fun complete(length: Int): String? = buildString {
            for (i in 0 until length) {
                val byte = bytes[i]
                if (byte < 0) return null
                if (terminated && byte == 13) break
                append(rdsChar(byte))
            }
        }
    }
}

// Basic RDS character set, EN 50067 Annex E. Attribution in assets/licenses/redsea-rds-g0.txt.
private const val EXTENDED = "áàéèíìóòúùÑÇŞβ¡Ĳâäêëîïôöûüñçşǧıĳªα©‰Ǧěňőπ€£$←↑→↓º¹²³±İńűµ¿÷°¼½¾§" +
    "ÁÀÉÈÍÌÓÒÚÙŘČŠŽÐĿÂÄÊËÎÏÔÖÛÜřčšžđŀÃÅÆŒŷÝÕØÞŊŔĆŚŹŦðãåæœŵýõøþŋŕćśźŧ "
private fun rdsChar(code: Int): Char = when (code) {
    10 -> '\n'
    13 -> '\r'
    31 -> '\u00ad'
    0x24 -> '¤'
    0x5e -> '―'
    0x60 -> '‖'
    0x7e -> '¯'
    in 32..126 -> code.toChar()
    in 128..255 -> EXTENDED[code - 128]
    else -> ' '
}
