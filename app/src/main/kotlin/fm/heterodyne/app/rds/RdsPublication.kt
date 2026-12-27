package fm.heterodyne.app.rds

import fm.heterodyne.app.receiver.ReceiverRds

internal data class ProgrammeFields(val ps: String?, val radioText: String?, val lastGroupMillis: Long, val pi: Int)

/** A synchronizer may lose its bit lock before the owner's deadline for a complete, confirmed field. */
internal class RdsPublication {
    private val assembly = RdsText()
    @Volatile private var published: ProgrammeFields? = null

    fun group(a: Int?, b: Int?, c: Int?, d: Int?, now: Long) {
        val previous = at(now)
        val versionB = b != null && b and 0x800 != 0
        if (versionB && a != null && c != null && a != c) return
        val programme = a ?: c?.takeIf { versionB } ?: return
        val complete = a != null && b != null && c != null && d != null
        if (previous == null || programme != assembly.pi) {
            assembly.clear()
            published = null
            // A checked PI can revoke the old programme before a full group establishes the new one.
            if (!complete) return
        }
        if (b == null) return
        assembly.group(a, b, c, d)
        published = ProgrammeFields(assembly.ps, assembly.rt, if (complete) now else checkNotNull(previous).lastGroupMillis, programme)
    }

    fun lostSync() = assembly.discardIncomplete()

    fun at(now: Long): ProgrammeFields? = published?.takeIf { now - it.lastGroupMillis in 0 until ReceiverRds.TIMEOUT_MILLIS }
}
