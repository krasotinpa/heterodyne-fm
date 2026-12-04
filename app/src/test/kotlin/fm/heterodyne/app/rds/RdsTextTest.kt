package fm.heterodyne.app.rds

import org.junit.Assert.*
import org.junit.Test

class RdsTextTest {
    @Test fun missingAndRepeatedSegmentsNeverCompleteTheWrongProgrammeName() {
        val text = RdsText()
        fun ps(pi: Int, index: Int, value: Int?) = text.group(pi, index, null, value)
        ps(0x1234, 3, 0x4D20)
        ps(0x1234, 2, 0x2046)
        ps(0x1234, 2, 0x2046)
        ps(0x1234, 1, null)
        ps(0x1234, 0, 0x5445)
        assertNull(text.ps)
        ps(0x1234, 1, 0x5354)
        assertEquals("TEST FM ", text.ps)
        ps(0x1234, 0, 0x4E45)
        assertNull(text.ps)
        ps(0x4567, 0, 0x4E45)
        assertEquals(0x4567, text.pi)
        assertNull(text.ps)
        assertNull(text.rt)
    }

    @Test fun rtRequiresEveryPositionUpToTerminatorAndResetsOnToggleVersionAndPi() {
        val text = RdsText()
        text.group(1, 0x2001, 0x4F0D, null)
        text.group(1, 0x2000, null, 0x4C4C)
        assertNull(text.rt)
        text.group(1, 0x2000, 0x4845, null)
        assertEquals("HELLO", text.rt)
        text.group(1, 0x2010, 0x0D20, null)
        assertEquals("", text.rt)
        text.group(1, 0x2810, 1, 0x4869)
        assertNull(text.rt)
        text.group(1, 0x2811, 1, 0x0D20)
        assertEquals("Hi", text.rt)
        text.group(2, 0x2800, 2, 0x0D20)
        assertEquals(2, text.pi)
        assertNull(text.ps)
        assertEquals("", text.rt)
    }

    @Test fun fullLength2BAndConflictingPsRespectCheckedPositionsAndTheG0Alphabet() {
        val text = RdsText()
        for (address in 15 downTo 0) text.group(0x1001, 0x2800 + address, 0x1001, 0x4142)
        assertEquals("AB".repeat(16), text.rt)
        text.group(0x1001, 0x0800, 0x1002, 0x4344) // contradictory C' cannot supply an address
        for (address in 1..3) text.group(0x1001, address, 0, 0x2020)
        assertNull(text.ps)
        text.group(0x1001, 0x0800, 0x1001, 0x8024)
        assertEquals("á¤      ", text.ps)
        text.group(0x1001, 0x2802, 0x1001, 0x4344)
        assertNull(text.rt)
        assertEquals("á¤      ", text.ps)
    }

    @Test fun checkedPiClearsOldFieldsWithBadBAndVersionBRecoversPiFromCheckedCPrime() {
        val text = RdsText()
        for (address in 0..3) text.group(0x1001, address, 0, 0x4141)
        text.group(0x1001, 0x2000, 0x580d, null)
        assertEquals("AAAAAAAA", text.ps)
        assertEquals("X", text.rt)
        text.group(0x1002, null, null, null)
        assertEquals(0x1002, text.pi)
        assertNull(text.ps)
        assertNull(text.rt)
        for (address in 0..3) text.group(null, 0x0800 + address, 0x1003, 0x4242)
        text.group(null, 0x2800, 0x1003, 0x590d)
        assertEquals(0x1003, text.pi)
        assertEquals("BBBBBBBB", text.ps)
        assertEquals("Y", text.rt)
        text.group(0x1004, 0x0800, 0x1005, 0x4343)
        assertEquals(0x1003, text.pi)
    }

    @Test fun radiotextIgnoresRepeatedPaddingAfterTheFirstCheckedTerminator() {
        val text = RdsText()
        text.group(1, 0x2000, 0x4142, 0x4344)
        text.group(1, 0x2002, 0x7878, 0x7979)
        text.group(1, 0x2001, 0x450d, 0x7879)
        assertEquals("ABCDE", text.rt)
        text.group(1, 0x2001, 0x450d, 0x7a7a)
        text.group(1, 0x2002, 0x6f6f, 0x2020)
        assertEquals("ABCDE", text.rt)
        text.group(1, 0x2001, 0x4546, 0x470d)
        assertNull(text.rt)
        text.group(1, 0x2000, 0x4142, 0x4344)
        assertEquals("ABCDEFG", text.rt)
    }
}
