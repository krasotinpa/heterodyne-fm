package fm.heterodyne.app.usb

/** Worker-owned. The offer is valid for one observed attachment, never persisted. */
internal class SdrAttachment {
    private var revision = 0L
    private var candidate: String? = null
    private var confirmed = false

    val offer: Long? get() = revision.takeIf { candidate != null && !confirmed }

    fun observe(candidates: List<String>) {
        val unique = candidates.singleOrNull()
        if (unique != candidate) {
            invalidate()
            candidate = unique
        }
    }

    fun confirm(token: Long?, parked: Boolean): Boolean {
        if (!parked || token == null || token != offer) return false
        confirmed = true
        return true
    }

    fun allows(id: String): Boolean = confirmed && candidate == id

    fun invalidate() {
        revision++
        candidate = null
        confirmed = false
    }
}
