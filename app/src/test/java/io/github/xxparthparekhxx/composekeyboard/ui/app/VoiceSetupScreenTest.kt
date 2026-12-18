package io.github.xxparthparekhxx.composekeyboard.ui.app

import android.content.Context
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * U2: after the system stops showing the mic permission dialog, the setup
 * screen has to offer system settings instead of a button that does nothing.
 * R1R-7: but one denied-without-rationale result can be a dialog dismissed
 * with Back, so it must not switch on its own. The decisions are pure
 * functions and the record is a small SharedPreferences entry, so all of it
 * can be tested here; the dialog and the
 * settings jump themselves need a device (see the wave report).
 */
@RunWith(RobolectricTestRunner::class)
class VoiceSetupScreenTest {

    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun granted_showsNoPermissionButton() {
        assertEquals(VoiceMicAction.Allowed, micAction(hasMic = true, blocked = false))
        assertEquals(VoiceMicAction.Allowed, micAction(hasMic = true, blocked = true))
    }

    @Test
    fun notBlocked_asksWithTheSystemDialog() {
        assertEquals(VoiceMicAction.AllowMic, micAction(hasMic = false, blocked = false))
    }

    @Test
    fun blocked_opensAppSettings() {
        assertEquals(VoiceMicAction.OpenAppSettings, micAction(hasMic = false, blocked = true))
    }

    @Test
    fun freshInstall_dialogDismissedWithBack_stillAsksThroughTheDialog() {
        // Back on the first dialog returns denied with no rationale, the same
        // signal as a permanent denial; one such result must not claim that
        // Android won't ask again (R1R-7).
        val after = MicPermissionMemory().afterRequest(granted = false, rationaleAvailable = false)

        assertEquals(1, after.ambiguousDenials)
        assertEquals(VoiceMicAction.AllowMic, micAction(hasMic = false, blocked = after.blocked))
    }

    @Test
    fun secondDenialWithoutRationaleInARow_opensAppSettings() {
        val after = MicPermissionMemory()
            .afterRequest(granted = false, rationaleAvailable = false)
            .afterRequest(granted = false, rationaleAvailable = false)

        assertEquals(VoiceMicAction.OpenAppSettings, micAction(hasMic = false, blocked = after.blocked))
    }

    @Test
    fun deniedOnceThenForGood_opensAppSettings() {
        // A real denial leaves a rationale; the next denial without one is
        // the permanent one (Android 11+, or "Don't ask again" before it).
        val deniedOnce = MicPermissionMemory().afterRequest(granted = false, rationaleAvailable = true)
        assertEquals(VoiceMicAction.AllowMic, micAction(hasMic = false, blocked = deniedOnce.blocked))

        val deniedForGood = deniedOnce.afterRequest(granted = false, rationaleAvailable = false)
        assertEquals(VoiceMicAction.OpenAppSettings, micAction(hasMic = false, blocked = deniedForGood.blocked))
    }

    @Test
    fun rationaleOrGrantOnResume_clearsTheBlock() {
        val blocked = MicPermissionMemory(ambiguousDenials = 2, blocked = true)

        assertFalse(blocked.onResume(granted = false, rationaleAvailable = true).blocked)
        assertFalse(blocked.onResume(granted = true, rationaleAvailable = false).blocked)
        assertTrue(blocked.onResume(granted = false, rationaleAvailable = false).blocked)
        // A denial made elsewhere (CompanionApp's own launcher) is remembered.
        assertTrue(MicPermissionMemory().onResume(granted = false, rationaleAvailable = true).rationaleSeen)
    }

    @Test
    fun afterAGrantExpires_oneBackDismissStillAsksThroughTheDialog() {
        // R2R-4: a one-time grant expires (or auto-reset revokes it). Back on
        // the next dialog is ambiguous again and must not block on its own.
        val granted = MicPermissionMemory().afterRequest(granted = true, rationaleAvailable = false)
        val oneBack = granted.afterRequest(granted = false, rationaleAvailable = false)
        assertEquals(VoiceMicAction.AllowMic, micAction(hasMic = false, blocked = oneBack.blocked))

        val twoBacks = oneBack.afterRequest(granted = false, rationaleAvailable = false)
        assertEquals(VoiceMicAction.OpenAppSettings, micAction(hasMic = false, blocked = twoBacks.blocked))
    }

    @Test
    fun backFromSettingsWithoutAGrant_asksThroughTheDialogAgain() {
        // R2R-4: the user may have picked "Ask every time" there, which
        // resets the prompt but shows no grant and no rationale.
        val blocked = MicPermissionMemory(ambiguousDenials = 2, blocked = true)
        val back = blocked.afterOpeningSettings().onResume(granted = false, rationaleAvailable = false)
        assertEquals(VoiceMicAction.AllowMic, micAction(hasMic = false, blocked = back.blocked))

        // One ambiguous result is already counted, so a dead tap blocks again.
        val deadTap = back.afterRequest(granted = false, rationaleAvailable = false)
        assertEquals(VoiceMicAction.OpenAppSettings, micAction(hasMic = false, blocked = deadTap.blocked))
    }

    @Test
    fun resumeWithoutVisitingSettings_keepsTheBlock() {
        val blocked = MicPermissionMemory(ambiguousDenials = 2, blocked = true)
        assertTrue(blocked.onResume(granted = false, rationaleAvailable = false).blocked)
    }

    @Test
    fun record_legacyAskedFlag_loadsWithoutBlockingOnOneBack() {
        // Older builds stored mic_permission_asked=true after any result,
        // including a grant (R2R-4).
        context.getSharedPreferences("voice_setup_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("mic_permission_asked", true)
            .putBoolean("mic_permission_blocked", false)
            .commit()

        val loaded = MicPermissionRecord.load(context)
        val oneBack = loaded.afterRequest(granted = false, rationaleAvailable = false)
        assertEquals(VoiceMicAction.AllowMic, micAction(hasMic = false, blocked = oneBack.blocked))
    }

    @Test
    fun record_legacyBlockedFlag_staysBlocked() {
        context.getSharedPreferences("voice_setup_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("mic_permission_asked", true)
            .putBoolean("mic_permission_blocked", true)
            .commit()

        assertTrue(MicPermissionRecord.load(context).blocked)
    }

    @Test
    fun record_startsEmptyAndRoundTrips() {
        assertEquals(MicPermissionMemory(), MicPermissionRecord.load(context))

        val memory = MicPermissionMemory(ambiguousDenials = 2, rationaleSeen = false, blocked = true, sentToSettings = true)
        MicPermissionRecord.save(context, memory)

        assertEquals(memory, MicPermissionRecord.load(context))
    }

    @Test
    fun appSettingsIntent_opensThisAppsDetailsPage() {
        val intent = appSettingsIntent(context)

        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        assertEquals("package:${context.packageName}", intent.dataString)
    }
}
