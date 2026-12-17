package fm.heterodyne.app.usb

import org.junit.Assert.*
import org.junit.Test

class SdrAttachmentTest {
    @Test fun requiresOneCandidateAndCurrentParkedConsent() {
        val gate = SdrAttachment()
        gate.observe(listOf("a", "b"))
        assertNull(gate.offer)
        assertFalse(gate.allows("a"))
        gate.observe(listOf("a"))
        val offer = requireNotNull(gate.offer)
        assertFalse(gate.allows("a"))
        assertFalse(gate.confirm(offer, false))
        assertFalse(gate.confirm(null, true))
        assertTrue(gate.confirm(offer, true))
        assertTrue(gate.allows("a"))
        assertFalse(gate.allows("b"))
        assertFalse(gate.confirm(offer, true))
    }

    @Test fun detachmentWithReusedPathAndAmbiguityRevokeOldConsent() {
        val gate = SdrAttachment()
        gate.observe(listOf("same"))
        val original = requireNotNull(gate.offer)
        assertTrue(gate.confirm(original, true))
        gate.observe(listOf("same"))
        assertTrue(gate.allows("same"))
        gate.invalidate()
        assertFalse(gate.allows("same"))
        gate.observe(listOf("same"))
        assertFalse(gate.confirm(original, true))
        val current = requireNotNull(gate.offer)
        assertTrue(gate.confirm(current, true))
        gate.observe(listOf("same", "other"))
        assertFalse(gate.allows("same"))
        gate.observe(listOf("other"))
        assertFalse(gate.confirm(current, true))
        assertFalse(gate.allows("other"))
    }
}
