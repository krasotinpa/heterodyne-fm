package fm.heterodyne.app.rds

/** Finds the A/B/C (or C')/D offset sequence in serial MSB-first RDS bits. */
internal class RdsBlocks(private val group: (Int?, Int?, Int?, Int?, Int) -> Unit) {
    private var shift = 0
    private var bits = 0
    private var remaining = 0
    private var block = 0
    var locked = false; private set
    private var missed = 0
    private var clean = 0
    private val data = IntArray(4)

    fun bit(value: Int) {
        shift = ((shift shl 1) or value) and 0x3ffffff
        if (bits < 26 && ++bits < 26) return
        if (remaining == 0) { hunt(); return }
        if (--remaining != 0) return
        val offset = if (block == 2 && data[1] >= 0 && data[1] and 0x800 != 0) 0x350 else offsets[block]
        val error = syndrome(shift) xor offset
        data[block] = when {
            error == 0 -> { clean++; shift ushr 10 }
            locked && corrections[error] != 0 -> (shift xor corrections[error]) ushr 10
            else -> -1
        }
        if (!locked && data[block] < 0) { hunt(); return }
        if (++block == 4) {
            // A checked C' repeats PI. Contradictory programme identities invalidate this group.
            if (data[0] >= 0 && data[1] >= 0 && data[1] and 0x800 != 0 && data[2] >= 0 && data[0] != data[2]) data.fill(-1)
            val valid = data.count { it >= 0 }
            if (locked || valid == 4) {
                group(payload(0), payload(1), payload(2), payload(3), valid * 8 + clean)
            }
            missed = if (valid == 4) 0 else missed + 1
            locked = valid == 4 || locked && missed < 2
            block = 0
            clean = 0
            if (!locked) return
        }
        remaining = 26
    }

    private fun payload(index: Int): Int? = data[index].takeIf { it >= 0 }
    private fun hunt() {
        if (syndrome(shift) == offsets[0]) {
            data[0] = shift ushr 10
            block = 1
            clean = 1
            remaining = 26
        }
    }

    private companion object {
        val offsets = intArrayOf(0x0fc, 0x198, 0x168, 0x1b4)
        fun syndrome(word: Int): Int {
            var remainder = word
            for (bit in 25 downTo 10) {
                if (remainder and (1 shl bit) != 0) remainder = remainder xor (0x5b9 shl (bit - 10))
            }
            return remainder
        }
        // Conservative correction after acquisition. A lower quality phase cannot displace a cleaner copy.
        val corrections = IntArray(1024).apply {
            for (bit in 0 until 26) this[syndrome(1 shl bit)] = 1 shl bit
        }
    }
}
