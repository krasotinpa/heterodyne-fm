package fm.heterodyne.app.audio

internal const val REFILL_NS = 45_000_000L
internal const val PRESSURE_FRAMES = 22_361L

internal inline fun b45tReadDue(now: Long, lastRead: Long, depth: Long, moved: Boolean, free: () -> Long): Long {
    val limit = lastRead + REFILL_NS
    if (!moved || depth <= 0L || depth >= PRESSURE_FRAMES || now >= limit) return now
    val available = free()
    if (depth <= 6_240L && available <= 24_000L) return limit
    val deficit = 7_200L - available
    if (deficit <= 0) return now
    val millis = ((deficit + 47L) / 48L).coerceIn(5L, 26L)
    return minOf(now + millis * 1_000_000L, limit)
}
