package fm.heterodyne.app.receiver

import fm.heterodyne.app.audio.AudioCounters
import fm.heterodyne.app.module.Band
import fm.heterodyne.app.module.ConnectionState
import fm.heterodyne.app.module.DeviceProfile
import fm.heterodyne.app.module.Direction
import fm.heterodyne.app.module.TransitionSnapshot
import fm.heterodyne.app.module.TransitionState
import fm.heterodyne.app.module.TuneResult

@JvmInline
value class ReceiverKind(val value: String) {
    init { require(value.matches(Regex("[a-z][a-z0-9-]*"))) }
    companion object { val Module = ReceiverKind("module") }
}

/** Accepted features stay fixed for the lifetime of a Receiver. */
class ReceiverCapabilities(
    val seek: Boolean,
    val cancelSeek: Boolean,
    val rds: Boolean,
    val signalLevel: Boolean,
    val stereo: Boolean,
    val fmQuality: Boolean = false,
)

/** Elapsed realtime, with an exclusive deadline chosen by the receiver. */
data class ReceiverReception(val level: Int, val snrDb: Double?, val measuredAtMillis: Long, val expiresAtMillis: Long,
    val rawByte7: Int? = null) {
    fun ageMillis(now: Long): Long? =
        if (now in measuredAtMillis until expiresAtMillis) now - measuredAtMillis else null
}

enum class PauseKind { Step, Seek }

/** Publication uses the receiver monotonic clock (Android elapsedRealtime in production). */
data class CommandPause(val kind: PauseKind, val direction: Direction, val durationMillis: Long, val remainingMillis: Long,
    val publishedAtMillis: Long = 0)

data class ConnectionProbe(val sentAt: Long, val revision: Long)

/** The adapter supplies complete fields for its current tuning epoch and PI.
 * lastGroupMillis uses Android elapsedRealtime and advances only on a valid group of that programme.
 */
data class ReceiverRds(val frequencyKhz: Int, val ps: String?, val radioText: String?, val lastGroupMillis: Long) {
    companion object { const val TIMEOUT_MILLIS = 30_000L }
}

/** Worker-owned receiver boundary. No frames or device commands cross it. */
interface Receiver {
    val kind: ReceiverKind
    val capabilities: ReceiverCapabilities
    val state: ConnectionState
    val snapshot: TransitionSnapshot
    val transitionState: TransitionState
    val stationRevision: Long
    val rds: ReceiverRds? get() = null
    val reception: ReceiverReception? get() = null
    val returnProbe: ConnectionProbe?
    val audioCounters: AudioCounters
    fun found(device: DeviceProfile)
    fun requestPermission(): Long?
    fun permissionResult(request: Long, granted: Boolean)
    fun select(nextBand: Band, frequencyKhz: Int, bandSettleMillis: Long = 0, signal: Boolean = true): TuneResult
    fun cancelSelection()
    fun step(direction: Direction): TuneResult
    fun seek(direction: Direction): TuneResult
    fun switchBand(): TuneResult
    fun checkConnection(): TuneResult
    fun playAudio(): Boolean
    fun stopAudio(): Boolean
    fun close()
}

/** Возможности Модуля, принятые для v1. */
val moduleCapabilities = ReceiverCapabilities(true, false, false, signalLevel = true, stereo = false)
