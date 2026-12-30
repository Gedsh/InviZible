package pan.alexander.tordnscrypt.iptables

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.GSM_ON_REQUESTED
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ROOT_IS_AVAILABLE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.WIFI_ON_REQUESTED
import pan.alexander.tordnscrypt.utils.root.RootCommands
import java.lang.reflect.Proxy

/** Intercepts root dispatch; never changes device networking or opens a root shell. */
@RunWith(AndroidJUnit4::class)
class ModulesIptablesRulesShutdownTest {
    private class Fixture : AutoCloseable {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val appPreferences = App.instance.daggerComponent.getPreferenceRepository().get()
        private val originalRoot = appPreferences.getBoolPreference(ROOT_IS_AVAILABLE)
        val requests = mutableMapOf(WIFI_ON_REQUESTED to true, GSM_ON_REQUESTED to true)
        val intents = mutableListOf<Intent>()
        var reject = false
        private val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun startService(intent: Intent): android.content.ComponentName? {
                intents.add(intent)
                return if (reject) {
                    null
                } else {
                    intent.component
                }
            }

            override fun startForegroundService(intent: Intent) = startService(intent)
        }
        val handler = Handler(Looper.getMainLooper())
        val rules = ModulesIptablesRules(context)

        init {
            appPreferences.setBoolPreference(ROOT_IS_AVAILABLE, true)
            val repository = Proxy.newProxyInstance(
                PreferenceRepository::class.java.classLoader,
                arrayOf(PreferenceRepository::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "getBoolPreference" -> requests[args!![0] as String] ?: false
                    "setBoolPreference" -> {
                        requests[args!![0] as String] = args[1] as Boolean
                        null
                    }
                    else -> error("Unexpected preference call: ${method.name}")
                }
            } as PreferenceRepository
            rules.preferenceRepository = dagger.Lazy { repository }
            rules.handler = dagger.Lazy { handler }
        }

        fun schedule() = instrumentation.runOnMainSync {
            ModulesIptablesRules::class.java.getDeclaredMethod("enableInternetIfRequired").let {
                it.isAccessible = true
                it.invoke(rules)
            }
            task()?.let { handler.removeCallbacks(it) }
        }

        fun task(): Runnable? = ModulesIptablesRules::class.java
            .getDeclaredField("internetRestoreTask").let {
                it.isAccessible = true
                it.get(rules) as Runnable?
            }

        fun dispatch() = instrumentation.runOnMainSync {
            val task = requireNotNull(task())
            handler.removeCallbacks(task)
            task.run()
        }

        fun complete(index: Int, code: Int = 0, output: List<String>? = emptyList()) {
            val receiver = requireNotNull(IntentCompat.getParcelableExtra(
                intents[index], RootCommands.RESULT_RECEIVER, ResultReceiver::class.java
            ))
            val data = output?.let {
                Bundle().apply { putSerializable("CommandsResult", RootCommands(it)) }
            }
            receiver.send(code, data)
            instrumentation.waitForIdleSync()
        }

        override fun close() {
            instrumentation.runOnMainSync { rules.close() }
            appPreferences.setBoolPreference(ROOT_IS_AVAILABLE, originalRoot)
        }
    }

    @Test fun restorationRemainsPendingAcrossDelayAndExecution() {
        Fixture().use { f ->
            f.schedule()
            val task = requireNotNull(f.task())
            f.schedule()
            assertSame(task, f.task())
            assertTrue(f.rules.hasPendingRootWork())
            assertTrue(f.intents.isEmpty())
            f.dispatch()
            assertTrue(f.rules.hasPendingRootWork())
            val commands = requireNotNull(IntentCompat.getSerializableExtra(
                f.intents.single(), "Commands", RootCommands::class.java
            ))
            assertEquals(listOf("svc wifi enable", "svc data enable"), commands.commands)
            assertTrue(f.requests.values.all { it })
            f.complete(0)
            assertFalse(f.rules.hasPendingRootWork())
            assertTrue(f.requests.values.none { it })
        }
    }

    @Test fun failedOrCancelledRestorationRetainsRequestsForLater() {
        for (output in listOf(null, listOf("Exit code=1"))) {
            Fixture().use { f ->
                f.schedule()
                f.dispatch()
                val code = if (output == null) {
                    1
                } else {
                    0
                }
                f.complete(0, code, output)
                assertFalse(f.rules.hasPendingRootWork())
                assertTrue(f.requests.values.all { it })
                f.schedule()
                assertTrue(f.rules.hasPendingRootWork())
            }
        }
    }

    @Test fun rejectedDispatchReleasesPendingWorkWithoutLosingRequests() {
        Fixture().use { f ->
            f.reject = true
            f.schedule()
            f.dispatch()
            f.instrumentation.waitForIdleSync()
            assertFalse(f.rules.hasPendingRootWork())
            assertTrue(f.requests.values.all { it })
        }
    }

    @Test fun closingCancelsDelayedRestorationAndPreventsLateDispatch() {
        Fixture().use { f ->
            f.schedule()
            val task = requireNotNull(f.task())
            f.instrumentation.runOnMainSync {
                f.rules.close()
                task.run()
            }
            f.schedule()
            assertNull(f.task())
            assertTrue(f.intents.isEmpty())
            assertFalse(f.rules.hasPendingRootWork())
            assertTrue(f.requests.values.all { it })
        }
    }

    @Test fun restorationCompletionDoesNotHidePendingIptablesWork() {
        Fixture().use { f ->
            f.schedule()
            f.dispatch()
            f.rules.sendToRootExecService(listOf("test rules"), true)
            f.complete(0)
            assertTrue(f.rules.hasPendingRootWork())
            f.complete(1)
            assertFalse(f.rules.hasPendingRootWork())
        }
    }
}
