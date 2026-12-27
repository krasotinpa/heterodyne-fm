package fm.heterodyne.app.sdr

internal data class SdrIqTune(
    val sourceKhz: Int,
    val confirmedKhz: Int,
    val startedMillis: Long,
    val confirmedMillis: Long,
    val epoch: Long = 0,
)

internal enum class SdrIqEnd { Stopped, UsbFailure, Retuned, SequenceGap }

/** Optional tap on an already-playing SDR. Called serially; never wait, write files or retain the mutable USB buffer. */
internal interface SdrIqObserver {
    fun tuned(tune: SdrIqTune)
    fun samples(sequence: Long, elapsedMillis: Long, iq: ByteArray): Boolean
    fun ended(reason: SdrIqEnd, elapsedMillis: Long, expected: Long? = null, actual: Long? = null)
}
