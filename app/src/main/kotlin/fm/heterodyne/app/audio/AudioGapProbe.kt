package fm.heterodyne.app.audio

/** Optional bench measurement. Only the audio worker writes; read records after Stop joins it. */
internal class AudioGapProbe(capacity: Int, private val cpuTime: () -> Long) {
    enum class Phase {
        LOOP_START, READ, PREPARE, BUFFER_BEFORE, WRITE, AFTER_WRITE,
        BUFFER_AFTER, UNDERRUNS, SNAPSHOT, LOOP_END,
    }

    class Record(val startNs: Long, val endNs: Long, val wallNs: LongArray, val cpuNs: LongArray) {
        var pcm: FmPcmDiagnostics? = null
        var write: AudioWriteTiming? = null
    }

    private val limit = capacity
    private val saved = ArrayList<Record>(capacity)
    val records: List<Record> get() = saved
    var overflow = 0
        private set
    private val wall = LongArray(Phase.entries.size)
    private val cpu = LongArray(Phase.entries.size)
    private var enabled = false
    private var phase = Phase.LOOP_START
    private var start = 0L
    private var wallAt = 0L
    private var cpuAt = 0L

    fun reset() {
        saved.clear()
        overflow = 0
        enabled = false
    }

    fun nextRead(now: Long, playing: Boolean, exceeded: Boolean): Record? {
        val runningCpu = if (playing) cpuTime() else -1L
        val record = if (exceeded && saved.size < limit) {
            finishPhase(now, runningCpu)
            Record(start, now, wall.copyOf(), cpu.copyOf()).also(saved::add)
        } else {
            if (exceeded) overflow++
            null
        }
        enabled = playing
        if (enabled) {
            wall.fill(0L)
            cpu.fill(0L)
            start = now
            wallAt = now
            cpuAt = runningCpu
            phase = Phase.LOOP_START
        }
        return record
    }

    fun enter(next: Phase, now: Long) {
        if (!enabled) return
        finishPhase(now, cpuTime())
        phase = next
    }

    private fun finishPhase(now: Long, runningCpu: Long) {
        wall[phase.ordinal] = now - wallAt
        cpu[phase.ordinal] = if (cpuAt >= 0 && runningCpu >= cpuAt) runningCpu - cpuAt else -1
        wallAt = now
        cpuAt = runningCpu
    }
}
