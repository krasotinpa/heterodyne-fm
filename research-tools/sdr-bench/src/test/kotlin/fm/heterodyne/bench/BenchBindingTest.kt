package fm.heterodyne.bench

import org.junit.Assert.*
import org.junit.Test

class BenchBindingTest {
    @Test fun requiresObservedAbsenceOneMatchingAttachmentAndExplicitSelection() {
        val binding = BenchBinding()
        assertFalse(binding.select(listOf("old"), true))
        assertFalse(binding.arm(listOf("old")))
        assertTrue(binding.arm(emptyList()))
        assertFalse(binding.select(listOf("one", "two"), true))
        assertNull(binding.selected)
        assertTrue(binding.arm(emptyList()))
        assertFalse(binding.select(listOf("wrong"), false))
        assertTrue(binding.arm(emptyList()))
        assertTrue(binding.select(listOf("new"), true))
        assertEquals("new", binding.selected)
        binding.detached("new")
        assertNull(binding.selected)
        assertFalse(binding.select(listOf("new"), true))
    }

    @Test fun emptySelectionEndsThisAttempt() {
        val binding = BenchBinding()
        assertTrue(binding.arm(emptyList()))
        assertFalse(binding.select(emptyList(), false))
        assertFalse(binding.armed)
        assertFalse(binding.select(listOf("arrived later"), true))
    }

    @Test fun oneAttemptPerBindingEvenAfterPermissionOrIdentityFailure() {
        val binding = BenchBinding()
        for ((seen, authorized) in listOf(listOf("other") to true, listOf("one") to false, listOf("one") to true)) {
            assertTrue(binding.arm(emptyList()))
            assertTrue(binding.select(listOf("one"), true))
            val ticket = binding.take(seen, authorized)
            assertEquals(authorized && seen == listOf("one"), ticket != null)
            assertNull(binding.take(listOf("one"), true))
            ticket?.let {
                assertTrue(it.active)
                binding.detached("one")
                assertFalse(it.active)
            }
        }
    }
}
