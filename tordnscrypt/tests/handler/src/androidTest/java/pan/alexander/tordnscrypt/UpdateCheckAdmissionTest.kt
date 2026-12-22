package pan.alexander.tordnscrypt

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.dialogs.NewUpdateDialogFragment
import pan.alexander.tordnscrypt.dialogs.progressDialogs.CheckUpdatesDialog
import pan.alexander.tordnscrypt.settings.SettingsActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class UpdateCheckAdmissionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun runningCheckRejectsManualAndAutomaticRequests() {
        val job = Job()
        val fragment = fragmentWithTask(job)
        try {
            fragment.checkNewVer(context, true)
            fragment.checkNewVer(context, false)
            assertSame(job, fragment.updateCheckTask)
            assertTrue(job.isActive)
        } finally {
            job.cancel()
        }
    }

    @Test fun completedCheckAllowsAnotherAttempt() {
        val job = Job().apply { complete() }
        assertAdmitted(fragmentWithTask(job))
    }

    @Test fun failedCheckAllowsAnotherAttempt() {
        val job = Job().apply { completeExceptionally(IllegalStateException("Check failed")) }
        assertAdmitted(fragmentWithTask(job))
    }

    @Test fun cancelledCheckAllowsAnotherAttemptAfterCleanup() {
        val job = Job().apply { cancel() }
        assertTrue(job.isCompleted)
        assertAdmitted(fragmentWithTask(job))
    }

    @Test fun cancellationDoesNotAdmitAnotherCheckUntilCleanupFinishes() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val job = CoroutineScope(Dispatchers.IO).launch {
            withContext(NonCancellable) {
                entered.countDown()
                assertTrue("Cleanup was not released", release.await(10, TimeUnit.SECONDS))
            }
        }
        val fragment = fragmentWithTask(job)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val cancel = TopFragment::class.java.getDeclaredMethod("cancelCheckUpdatesTask")
                .apply { isAccessible = true }
            cancel.invoke(fragment)
            assertTrue(job.isCancelled)
            assertFalse(job.isCompleted)
            assertSame(job, fragment.updateCheckTask)
            fragment.checkNewVer(context, true)
            fragment.checkNewVer(context, false)
        } finally {
            release.countDown()
            job.cancel()
            withTimeout(5_000) { job.join() }
        }
        assertAdmitted(fragment)
    }

    @Test fun staleDownloadResultLeavesReplacementCheckUntouched() {
        checkResultCallback(download = true, replaceCheck = true)
    }

    @Test fun staleMessageLeavesReplacementCheckUntouched() {
        checkResultCallback(download = false, replaceCheck = true)
    }

    @Test fun currentDownloadResultClosesProgressAndShowsResult() {
        checkResultCallback(download = true, replaceCheck = false)
    }

    @Test fun currentMessageClosesProgressAndShowsResult() {
        checkResultCallback(download = false, replaceCheck = false)
    }

    private fun checkResultCallback(download: Boolean, replaceCheck: Boolean) {
        val original = Job()
        val replacement = Job()
        try {
            ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java)).use { scenario ->
                lateinit var fragment: TopFragment
                lateinit var progress: CheckUpdatesDialog
                scenario.onActivity { activity ->
                    fragment = TopFragment()
                    // Create dependencies without starting TopFragment's app/module lifecycle.
                    activity.supportFragmentManager.beginTransaction()
                        .add(fragment, "update-check-host")
                        .setMaxLifecycle(fragment, Lifecycle.State.CREATED)
                        .commitNow()
                    TopFragment::class.java.getDeclaredField("handler").apply {
                        isAccessible = true
                        set(fragment, Handler(Looper.getMainLooper()))
                    }
                    fragment.updateCheckTask = original
                    if (download) {
                        fragment.downloadUpdate("test.apk", "test-update", "Update available", "test-hash")
                    } else {
                        fragment.showUpdateMessage(activity, "Check finished")
                    }
                    if (replaceCheck) {
                        original.complete()
                        fragment.updateCheckTask = replacement
                    }
                    progress = CheckUpdatesDialog()
                    progress.checkUpdatesTask = fragment.updateCheckTask
                    activity.supportFragmentManager.beginTransaction()
                        .add(progress, "checkUpdatesDialog")
                        .setMaxLifecycle(progress, Lifecycle.State.CREATED)
                        .commitNow()
                    fragment.checkUpdatesDialog = progress
                    fragment.preferenceRepository.get().setStringPreference("LastUpdateResult", "current-check")
                }
                // Include the delayed message callback, not just immediate progress removal.
                SystemClock.sleep(600)
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    val manager = activity.supportFragmentManager
                    manager.executePendingTransactions()
                    val resultTag = if (download) {
                        NewUpdateDialogFragment.TAG_NOT_FRAG
                    } else {
                        "NotificationDialogFragment"
                    }
                    if (replaceCheck) {
                        assertTrue(replacement.isActive)
                        assertSame(replacement, fragment.updateCheckTask)
                        assertSame(progress, fragment.checkUpdatesDialog)
                        assertTrue(progress.isAdded)
                        assertNull(manager.findFragmentByTag(resultTag))
                        assertEquals("current-check", fragment.preferenceRepository.get()
                            .getStringPreference("LastUpdateResult"))
                    } else {
                        assertTrue(original.isCancelled)
                        assertFalse(progress.isAdded)
                        assertNull(fragment.checkUpdatesDialog)
                        assertNotNull(manager.findFragmentByTag(resultTag))
                        if (download) {
                            assertEquals(context.getString(R.string.update_found), fragment.preferenceRepository.get()
                                .getStringPreference("LastUpdateResult"))
                        }
                    }
                }
            }
        } finally {
            original.cancel()
            replacement.cancel()
        }
    }

    private fun fragmentWithTask(job: Job) = TopFragment().apply {
        updateCheckTask = job
        // Stop admitted requests before dependencies or network work are initialized.
        pathVars = Lazy { throw RequestAdmitted() }
    }

    private fun assertAdmitted(fragment: TopFragment) {
        assertThrows(RequestAdmitted::class.java) {
            fragment.checkNewVer(context, false)
        }
    }

    private class RequestAdmitted : RuntimeException()
}
