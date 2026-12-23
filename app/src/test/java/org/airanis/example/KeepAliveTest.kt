package org.airanis.example

import androidx.test.core.app.ApplicationProvider
import org.airanis.core.KeepAliveService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An answer that ends before the service starts (local mode, an error at once): the service still goes to the
 *  foreground (Android closes the app otherwise), then stops itself. One that is still running keeps it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeepAliveTest {
    private val c get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun releasedBeforeStart() {
        KeepAliveService.hold(c); KeepAliveService.release(c)
        val s = Robolectric.buildService(KeepAliveService::class.java).create().startCommand(0, 1).get()
        // Robolectric forgets the notification once the foreground ends: that it ended says it was reached.
        assertTrue("in the foreground first, then out of it", shadowOf(s).isForegroundStopped)
        assertTrue("then stopped", shadowOf(s).isStoppedBySelf)
    }

    @Test fun heldWhileRunning() {
        KeepAliveService.hold(c)
        val s = Robolectric.buildService(KeepAliveService::class.java).create().startCommand(0, 1).get()
        assertNotNull("in the foreground", shadowOf(s).lastForegroundNotification)
        assertFalse(shadowOf(s).isStoppedBySelf)
        KeepAliveService.release(c)
        assertTrue("stopped by the last release", shadowOf(s).isStoppedBySelf)
    }
}
