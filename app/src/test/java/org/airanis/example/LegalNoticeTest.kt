package org.airanis.example

import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.AiranisConfig
import org.airanis.core.ui.LegalNotice
import org.airanis.core.ui.ServerActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class LegalNoticeTest {
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val generic = AiranisConfig(gatewayUrl = "", oidcIssuer = "", oidcClientId = "airanis-android", redirectUri = "x://oauth2redirect")

    @org.junit.After fun back() { Airanis.reconfigure(generic.copy(gatewayUrl = "https://api.example.org")) }

    @Test fun aGenericAppShowsItOnce() {
        Airanis.init(app, generic.copy(serverChoice = true))
        assertTrue(LegalNotice.needed(app))
        val a = Robolectric.buildActivity(ServerActivity::class.java).setup()
        val first = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(first.isShowing)
        a.pause().resume()
        assertTrue(ShadowDialog.getShownDialogs().size == 1)              // not stacked when the app comes back
        first.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(LegalNotice.needed(app))
        a.pause().resume()
        assertFalse(ShadowDialog.getLatestDialog().isShowing)
    }

    /** The screen is made again (rotation, dark theme) before the person accepted: the notice is still there to accept. */
    @Test fun aScreenMadeAgainStillShowsIt() {
        Airanis.init(app, generic.copy(serverChoice = true))
        app.getSharedPreferences("airanis_legal", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val a = Robolectric.buildActivity(ServerActivity::class.java).setup()
        val first = ShadowDialog.getLatestDialog()
        a.recreate()
        val again = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(again !== first && again.isShowing && again.ownerActivity === a.get())
        assertTrue(LegalNotice.needed(app))
    }

    @Test fun anAppBuiltForOneServerDoesNot() {
        Airanis.init(app, generic.copy(gatewayUrl = "https://api.example.org"))
        assertFalse(LegalNotice.needed(app))
    }
}
