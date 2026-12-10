package com.relaychat

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LauncherShortcutTest {
    @Test fun opensExistingAppTaskWithoutForwardingPayloadOrTaskClearingFlags() {
        for (action in listOf("com.relaychat.action.NEW_CHAT", "com.relaychat.action.OPEN_IMAGES")) {
            val incoming = Intent(action, Uri.parse("content://example/private"))
                .putExtra(Intent.EXTRA_TEXT, "private")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val activity = Robolectric.buildActivity(LauncherShortcutActivity::class.java, incoming).create().get()
            val launched = shadowOf(activity).nextStartedActivity
            assertEquals(MainActivity::class.java.name, launched.component?.className)
            assertEquals(action, launched.action)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP, launched.flags)
            assertNull(launched.data)
            assertNull(launched.extras)
            assertTrue(activity.isFinishing)
        }
    }

    @Test fun rejectsUnknownActionAndSkipsForwardingOnRecreation() {
        val unknown = Robolectric.buildActivity(LauncherShortcutActivity::class.java, Intent(Intent.ACTION_SEND))
            .create().get()
        assertNull(shadowOf(unknown).nextStartedActivity)
        val restored = Robolectric.buildActivity(LauncherShortcutActivity::class.java, Intent(LauncherShortcut.NEW_CHAT.action))
            .create(Bundle()).get()
        assertNull(shadowOf(restored).nextStartedActivity)
    }
}
