package pan.alexander.tordnscrypt.iptables

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.REFRESH_RULES
import pan.alexander.tordnscrypt.utils.root.RootCommands

@RunWith(AndroidJUnit4::class)
class IptablesCommandResultHandlerTest {
    private class Fixture : AutoCloseable {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val receiver = IptablesCommandResultHandler()
        val intents = mutableListOf<Intent>()
        private val status = ModulesStatus.getInstance()
        private val oldRequested = updateRequested()
        private val oldMode = status.mode
        private val preferences = instrumentation.targetContext
            .getSharedPreferences("iptables-retry-test", Context.MODE_PRIVATE)
        val context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) = preferences
            override fun startService(intent: Intent): ComponentName? {
                intents.add(intent)
                return intent.component
            }
            override fun startForegroundService(intent: Intent) = startService(intent)
        }

        init {
            preferences.edit().clear().putBoolean(REFRESH_RULES, true).commit()
            status.setIptablesRulesUpdateRequested(false)
            status.mode = OperationMode.ROOT_MODE
        }

        fun complete(request: Long, vararg output: String) {
            instrumentation.runOnMainSync {
                receiver.completeRequest(request, context, RootCommands(output.toList()))
            }
        }

        fun retry(): Runnable? = IptablesCommandResultHandler::class.java.getDeclaredField("retry").let {
            it.isAccessible = true
            it.get(receiver) as Runnable?
        }

        fun updateRequested(): Boolean = ModulesStatus::class.java
            .getDeclaredMethod("isIptablesRulesUpdateRequested").let {
                it.isAccessible = true
                it.invoke(status) as Boolean
            }

        fun runRetry(retry: Runnable) = instrumentation.runOnMainSync { retry.run() }

        override fun close() {
            instrumentation.runOnMainSync { receiver.close() }
            status.setIptablesRulesUpdateRequested(oldRequested)
            status.mode = oldMode
            preferences.edit().clear().commit()
        }
    }

    @Test fun waitsForAllSubmissionsButIgnoresObsoleteErrors() {
        Fixture().use { f ->
            val first = f.receiver.beginRequest()
            val latest = f.receiver.beginRequest()
            f.complete(latest)
            assertTrue(f.receiver.hasPendingWork())
            f.complete(first, "try again")
            assertFalse(f.receiver.hasPendingWork())
            assertNull(f.retry())
            assertFalse(f.receiver.lastIptablesCommandsReturnError)
        }
    }

    @Test fun currentFailureKeepsRetryPendingUntilRulesAreRequested() {
        Fixture().use { f ->
            f.complete(f.receiver.beginRequest(), "Exit code=4")
            assertTrue(f.receiver.hasPendingWork())
            assertTrue(f.receiver.lastIptablesCommandsReturnError)
            f.runRetry(requireNotNull(f.retry()))
            assertTrue(f.updateRequested())
            assertEquals(1, f.intents.size)
            assertFalse(f.receiver.hasPendingWork())
        }
    }

    @Test fun newRulesCancelEvenAnAlreadyDequeuedRetry() {
        Fixture().use { f ->
            f.complete(f.receiver.beginRequest(), "try again")
            val oldRetry = requireNotNull(f.retry())
            val latest = f.receiver.beginRequest()
            assertNull(f.retry())
            f.runRetry(oldRetry)
            assertTrue(f.intents.isEmpty())
            f.complete(latest)
            assertFalse(f.receiver.hasPendingWork())
        }
    }

    @Test fun closeDiscardsRetryAndLateCompletionWithoutStartingService() {
        Fixture().use { f ->
            f.complete(f.receiver.beginRequest(), "try again")
            val oldRetry = requireNotNull(f.retry())
            val latest = f.receiver.beginRequest()
            f.receiver.close()
            f.runRetry(oldRetry)
            f.complete(latest, "try again")
            assertTrue(f.intents.isEmpty())
            assertFalse(f.receiver.hasPendingWork())
            assertEquals(-1L, f.receiver.beginRequest())
        }
    }

    @Test fun repeatedFailureDoesNotCreateAnEndlessRetryLoop() {
        Fixture().use { f ->
            f.complete(f.receiver.beginRequest(), "try again")
            f.runRetry(requireNotNull(f.retry()))
            f.complete(f.receiver.beginRequest(), "try again")
            assertFalse(f.receiver.hasPendingWork())
            assertNull(f.retry())
        }
    }

    @Test fun rejectedSubmissionReleasesPendingRequestAndUsesExistingRetryPolicy() {
        Fixture().use { f ->
            val request = f.receiver.beginRequest()
            f.instrumentation.runOnMainSync { f.receiver.completeRequest(request, f.context, null) }
            assertTrue(f.receiver.lastIptablesCommandsReturnError)
            assertNotNull(f.retry())
            f.complete(request)
            assertNotNull(f.retry())
        }
    }

    @Test fun partialSuccessDoesNotHideAnEarlierFullUpdateFailure() {
        Fixture().use { f ->
            val full = f.receiver.beginRequest(true)
            val partial = f.receiver.beginRequest(false)
            f.complete(full, "Exit code=4")
            val retry = requireNotNull(f.retry())
            f.complete(partial)
            assertTrue(f.receiver.lastIptablesCommandsReturnError)
            assertSame(retry, f.retry())
            assertTrue(f.receiver.hasPendingWork())
            f.runRetry(retry)
            assertTrue(f.updateRequested())
        }
    }

    @Test fun partialSubmissionDoesNotCancelRecoveryButFullReplacementDoes() {
        Fixture().use { f ->
            f.complete(f.receiver.beginRequest(), "try again")
            val retry = requireNotNull(f.retry())
            f.complete(f.receiver.beginRequest(false))
            assertSame(retry, f.retry())
            assertTrue(f.receiver.lastIptablesCommandsReturnError)
            val replacement = f.receiver.beginRequest(true)
            assertNull(f.retry())
            f.runRetry(retry)
            assertTrue(f.intents.isEmpty())
            f.complete(replacement)
            assertFalse(f.receiver.lastIptablesCommandsReturnError)
            assertFalse(f.receiver.hasPendingWork())
        }
    }

    @Test fun fullSuccessDoesNotHideFailureOfANewerPartialUpdate() {
        Fixture().use { f ->
            val full = f.receiver.beginRequest(true)
            val partial = f.receiver.beginRequest(false)
            f.complete(partial, "try again")
            val retry = requireNotNull(f.retry())
            f.complete(full)
            assertTrue(f.receiver.lastIptablesCommandsReturnError)
            assertSame(retry, f.retry())
        }
    }

    @Test fun retryAfterModeSwitchRequestsRootCleanupInsteadOfNewModeRules() {
        for (mode in listOf(OperationMode.VPN_MODE, OperationMode.PROXY_MODE)) {
            Fixture().use { f ->
                f.complete(f.receiver.beginRequest(), "try again")
                ModulesStatus.getInstance().mode = mode
                f.runRetry(requireNotNull(f.retry()))
                assertEquals(1, f.intents.size)
                assertEquals("pan.alexander.tordnscrypt.action.CLEAR_IPTABLES_RULES", f.intents.single().action)
                assertFalse(f.updateRequested())
                assertTrue(f.receiver.hasPendingWork())
                f.complete(f.receiver.beginRequest(true))
                assertFalse(f.receiver.hasPendingWork())
            }
        }
    }
}
