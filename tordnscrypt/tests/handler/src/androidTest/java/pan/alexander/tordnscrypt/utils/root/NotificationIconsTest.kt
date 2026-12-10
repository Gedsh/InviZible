package pan.alexander.tordnscrypt.utils.root

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.AUX_CHANNEL_ID
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.arp.ArpWarningNotification
import pan.alexander.tordnscrypt.arp.DNSRebindProtection
import pan.alexander.tordnscrypt.iptables.KillSwitchNotification
import pan.alexander.tordnscrypt.modules.ModulesService
import pan.alexander.tordnscrypt.modules.ModulesServiceNotificationManager
import pan.alexander.tordnscrypt.utils.privatedns.PrivateDnsProxyManager

@RunWith(AndroidJUnit4::class)
class NotificationIconsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val postedIds = mutableSetOf<Int>()
    private val createdChannels = mutableSetOf<String>()

    private class NotificationService(context: Context) : Service() {
        init { attachBaseContext(context) }
        override fun onBind(intent: Intent?) = null
    }

    @Before fun prepareChannels() {
        assumeTrue("Notifications must be enabled for the isolated test app",
            NotificationManagerCompat.from(context).areNotificationsEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            for (id in listOf(AUX_CHANNEL_ID, "InviZible", RootServiceNotificationManager.ROOT_CHANNEL_ID)) {
                if (manager.getNotificationChannel(id) == null) {
                    manager.createNotificationChannel(NotificationChannel(id, id, NotificationManager.IMPORTANCE_LOW))
                    createdChannels.add(id)
                }
            }
        }
    }

    @After fun cleanUp() {
        postedIds.forEach { manager.cancel(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createdChannels.forEach { manager.deleteNotificationChannel(it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun expectIcon(id: Int, expectedIcon: Int, post: () -> Unit) {
        postedIds.add(id)
        manager.cancel(id)
        post()
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            val notification = manager.activeNotifications.firstOrNull { it.id == id }?.notification
            if (notification != null) {
                assertEquals(expectedIcon, notification.icon)
                assertNotNull(notification.smallIcon.loadDrawable(context))
                return
            }
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Notification $id was not posted")
    }

    @Test fun arpWarningPostsWithVectorIcon() {
        expectIcon(910011, R.drawable.ic_arp_attack_notification) {
            ArpWarningNotification(context).send(R.string.notification_dns_rebinding_title,
                R.string.notification_internet_blocked_message, 910011)
        }
    }

    @Test fun dnsRebindingWarningPostsWithVectorIcon() {
        expectIcon(112, R.drawable.ic_arp_attack_notification) {
            DNSRebindProtection.sendNotification(context, "example.com")
        }
    }

    @Test fun killSwitchPostsWithVectorIcon() {
        expectIcon(102115, R.drawable.ic_arp_attack_notification) {
            KillSwitchNotification(context).send()
        }
    }

    @Test fun privateDnsWarningPostsWithVectorIcon() {
        expectIcon(910012, R.drawable.ic_aux_notification) {
            PrivateDnsProxyManager::class.java.getDeclaredMethod("sendNotification",
                Context::class.java, String::class.java, String::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(PrivateDnsProxyManager, context, "Notification icon test", "Test", 910012)
        }
    }

    @Test fun modulesNotificationPostsWithPngIcon() {
        expectIcon(ModulesService.DEFAULT_NOTIFICATION_ID, R.drawable.ic_service_notification) {
            ModulesServiceNotificationManager().updateNotification(context, "Notification icon test", "Test", 0)
        }
    }

    @Test fun rootNotificationPostsWithPngIcon() {
        expectIcon(RootServiceNotificationManager.DEFAULT_NOTIFICATION_ID, R.drawable.ic_service_notification) {
            RootServiceNotificationManager(NotificationService(context), manager).updateNotification(
                "Notification icon test", "Test", 50)
        }
    }
}
