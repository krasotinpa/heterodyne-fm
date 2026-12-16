package fm.heterodyne.app.test

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import fm.heterodyne.app.MainActivity
import fm.heterodyne.app.StationsApplication
import fm.heterodyne.ui.contract.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GpsLockTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun oneVisitSurvivesRecreationButNotBackground() {
        val app = ui.activity.application as StationsApplication
        val scenario = ui.activityRule.scenario
        ui.waitUntil(15000) { app.radio.state.value.stations.loaded }
        ui.runOnIdle {
            app.radio.submit(RadioAction.EnterParking)
            app.radio.submit(RadioAction.ChangeSetting(SettingChange.GpsLock(true)))
            app.module.updateDriving(true)
        }
        val parking = ui.onNodeWithContentDescription("Стоянка")
        repeat(6) { parking.performClick() }
        ui.onNodeWithTag("efir-topbar").assertIsDisplayed()
        parking.performClick()
        ui.runOnIdle { assertEquals(ScreenMode.Parking, app.radio.state.value.mode) }
        scenario.recreate()
        ui.runOnIdle { assertEquals(ScreenMode.Parking, app.radio.state.value.mode) }
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        ui.onNodeWithTag("efir-topbar").assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(app.radio.state.value.settings.gpsLock)
            app.module.updateDriving(false)
            assertEquals(Admission.Accepted, app.radio.submit(RadioAction.EnterParking))
            val disable = RadioAction.ChangeSetting(SettingChange.GpsLock(false))
            assertEquals(Admission.Accepted, app.radio.submit(disable))
            assertFalse(app.radio.state.value.settings.gpsLock)
            assertEquals(Admission.Accepted, app.radio.submit(RadioAction.ExitParking))
        }
    }
}
