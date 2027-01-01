package fm.heterodyne.ui.sandbox

import fm.heterodyne.ui.contract.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScriptedRadioUiTest {
    @Test fun moduleScenarioDistinguishesTheRawReadingZeroAndExpiredData() {
        val scenario = Scenario.entries.single { it.title == "Уровень сигнала Модуля" }
        val session = SandboxSession().apply { start(scenario) }
        fun reading() = session.radio.state.value.tuning.reception
        assertTrue(Feature.SignalLevel in session.radio.state.value.receiver.features)
        assertEquals(8, reading()?.level)
        session.next()
        assertEquals(0, reading()?.level)
        session.next()
        assertEquals(8, reading()?.level)
        session.next()
        assertEquals(6, reading()?.rawByte7)
        session.next()
        assertEquals(0, reading()?.rawByte7)
        assertEquals(8, reading()?.level)
        session.next()
        assertEquals(0, reading()?.level)
        session.advanceBy(5_000)
        assertEquals(5, reading()?.ageSeconds)
        session.advanceBy(1)
        assertNull(reading())
        session.next()
        assertEquals(8, reading()?.level)
        session.radio.act(RadioAction.TuneFrequency(108000))
        assertNull(reading())
        session.start(scenario)
        session.radio.act(RadioAction.Seek(Direction.Up))
        assertNull(reading())
    }

    @Test fun citiesScenarioSwitchesTheDirectoryByIdWithoutRetuning() = runBlocking {
        val radio = ScriptedRadioUi(Scenario.Cities)
        val before = radio.state.value
        assertEquals(Admission.Accepted, radio.dispatch(RadioAction.SelectRegion("svetlyy-north")))
        val after = radio.state.value
        assertEquals("svetlyy-north", after.stations.activeRegionId)
        assertNotEquals(before.stations.catalog, after.stations.catalog)
        assertEquals(before.tuning, after.tuning)
        assertEquals(listOf("svetlyy-north"), after.stations.frequentIds)
        radio.failNextCityWrite()
        radio.dispatch(RadioAction.SelectRegion("svetlyy-south"))
        assertEquals(after.stations.copy(dataIssue = DataIssue.SaveFailed, regionSaveFailedId = "svetlyy-south"), radio.state.value.stations)
        radio.moving(true)
        assertTrue(radio.dispatch(RadioAction.SelectRegion("svetlyy-south")) is Admission.Rejected)
    }

    @Test fun deletingTheActiveRetiredCityLeavesOnlyFrequencyControlsInEfir() = runBlocking {
        val radio = ScriptedRadioUi(Scenario.Cities)
        assertEquals(Admission.Accepted, radio.dispatch(RadioAction.SelectRegion("retired")))
        assertEquals(Admission.Accepted, radio.dispatch(RadioAction.DeleteObsoleteRegion("retired")))
        radio.dispatch(RadioAction.ExitParking)
        val state = radio.state.value
        assertNull(state.stations.activeRegionId)
        assertTrue(state.stations.frequentIds.isEmpty())
        assertFalse(Control.ActivateSelection in state.enabled)
        assertFalse(Control.SelectStation in state.enabled)
        assertTrue(Control.TuneFrequency in state.enabled)
    }

    @Test fun workingReceiverStartsAndStopsWithoutChangingTheConfirmedStation() = runBlocking {
        val radio: RadioUi = ScriptedRadioUi(Scenario.Working)
        val station = StationView(90300, "Маяк стенда")
        assertEquals(station, radio.state.value.tuning.confirmed)
        assertEquals(Admission.Accepted, radio.dispatch(RadioAction.Start))
        assertEquals(PlaybackStatus.Playing, radio.state.value.playback.status)
        assertEquals(Admission.Accepted, radio.dispatch(RadioAction.Stop))
        assertEquals(PlaybackStatus.Stopped, radio.state.value.playback.status)
        assertEquals(station, radio.state.value.tuning.confirmed)
    }

    @Test fun missingReplyUsesTheScenarioClockAndKeepsTheLastConfirmation() = runBlocking {
        val radio = ScriptedRadioUi(Scenario.TuneTimeout)
        val state = { radio.state.value }
        assertEquals(101200, state().tuning.targetKhz)
        radio.advanceBy(300)
        assertEquals(TuningPhase.Idle, state().tuning.phase)
        radio.advanceBy(1)
        assertEquals(TuningPhase.Waiting, state().tuning.phase)
        radio.advanceBy(2698)
        assertEquals(TuningPhase.Waiting, state().tuning.phase)
        radio.advanceBy(1)
        assertEquals(TuningPhase.Unconfirmed, state().tuning.phase)
        assertEquals(90300, state().tuning.confirmed?.frequencyKhz)
        assertTrue(Control.CheckConnection in state().enabled)
        assertEquals(Admission.Accepted, radio.dispatch(RadioAction.CheckConnection))
        assertFalse(Control.CheckConnection in state().enabled)
        radio.advanceBy(3000)
        assertEquals(TuningPhase.Unresponsive, state().tuning.phase)
        assertEquals(90300, state().tuning.confirmed?.frequencyKhz)
    }

    @Test fun repeatSeekCannotExtendTheDeadlineOrChangeItsDirection() = runBlocking {
        val radio = ScriptedRadioUi(Scenario.Seek)
        radio.advanceBy(19_999)
        assertEquals(Admission.Rejected(RejectReason.Busy), radio.dispatch(RadioAction.Seek(Direction.Down)))
        assertEquals(Direction.Up, radio.state.value.tuning.pause?.direction)
        radio.advanceBy(1)
        assertEquals(TuningPhase.SeekIncomplete, radio.state.value.tuning.phase)
        assertNull(radio.state.value.tuning.pause)
    }

    @Test fun selectingAndRestartingDuringTransientLossKeepTheScriptedFocus() = runBlocking {
        val radio = ScriptedRadioUi(Scenario.Focus)
        radio.focus(FocusEffect.Muted)
        radio.dispatch(RadioAction.SelectStation("stand", StationRef.Catalog("101200")))
        assertEquals(PlaybackView(PlaybackStatus.Playing, FocusEffect.Muted), radio.state.value.playback)
        radio.dispatch(RadioAction.Stop)
        radio.dispatch(RadioAction.Start)
        assertEquals(FocusEffect.Muted, radio.state.value.playback.focus)
        radio.focus(FocusEffect.Normal)
        assertEquals(FocusEffect.Normal, radio.state.value.playback.focus)
    }
}
