package pan.alexander.tordnscrypt.utils.apps

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.SystemClock
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class AppIconLoaderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val inventory = InstalledAppsTestDependencies.inventory(context)

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun awaitImage(view: ImageView, color: Int? = null) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain {
                val bitmap = (view.drawable as? BitmapDrawable)?.bitmap
                ready = view.tag == null && bitmap != null && (color == null ||
                    bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) == color)
            }
            if (ready) {
                return
            }
            SystemClock.sleep(10)
        }
        fail("The requested icon was not displayed")
    }

    @Test fun iconsLoadOffMainAndAreReusedUntilInventoryChanges() {
        val loads = AtomicInteger()
        val loadedOnMain = AtomicBoolean()
        val loader = AppIconLoader(context, inventory, Dispatchers.IO) { _, _ ->
            loads.incrementAndGet()
            loadedOnMain.set(Looper.myLooper() == Looper.getMainLooper())
            ColorDrawable(Color.RED)
        }
        lateinit var first: ImageView
        lateinit var second: ImageView
        try {
            assertEquals(0, loads.get())
            onMain {
                first = ImageView(context)
                second = ImageView(context)
                loader.load(first, "example.app", 10001)
            }
            awaitImage(first, Color.RED)
            assertFalse(loadedOnMain.get())
            onMain { loader.load(second, "example.app", 10001) }
            awaitImage(second, Color.RED)
            assertEquals(1, loads.get())
            // The same package in another profile has a separate cache identity.
            onMain { loader.load(second, "example.app", 110001) }
            awaitImage(second, Color.RED)
            assertEquals(2, loads.get())
            inventory.get().invalidate()
            onMain { loader.load(first, "example.app", 10001) }
            awaitImage(first, Color.RED)
            assertEquals(3, loads.get())
            onMain { loader.clear(first) }
            awaitImage(second, Color.RED)
        } finally {
            onMain { loader.close() }
        }
    }

    @Test fun refreshingTheSameAppKeepsItsIconUntilTheReplacementIsReady() {
        for (invalidateInventory in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val loads = AtomicInteger()
            val loader = AppIconLoader(context, inventory, Dispatchers.IO) { _, _ ->
                if (loads.incrementAndGet() == 1) {
                    ColorDrawable(Color.RED)
                } else {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    ColorDrawable(Color.GREEN)
                }
            }
            lateinit var view: ImageView
            try {
                onMain {
                    view = ImageView(context)
                    loader.load(view, "example.app", 10001)
                }
                awaitImage(view, Color.RED)
                if (invalidateInventory) {
                    inventory.get().invalidate()
                }
                onMain {
                    val displayed = view.drawable
                    loader.clearCache()
                    loader.load(view, "example.app", 10001)
                    assertSame(displayed, view.drawable)
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                onMain {
                    val bitmap = (view.drawable as BitmapDrawable).bitmap
                    assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                }
                release.countDown()
                awaitImage(view, Color.GREEN)
                onMain {
                    val displayed = view.drawable
                    loader.load(view, "example.other", 10002)
                    assertNotSame(displayed, view.drawable)
                }
                awaitImage(view, Color.GREEN)
            } finally {
                release.countDown()
                onMain {
                    loader.close()
                    assertNull(view.drawable)
                }
            }
        }
    }

    @Test fun recycledRowRejectsThePreviousAppsLateIcon() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val loader = AppIconLoader(context, inventory, Dispatchers.IO) { pack, _ ->
            if (pack == "example.old") {
                entered.countDown()
                try {
                    check(release.await(10, TimeUnit.SECONDS))
                } finally {
                    returned.countDown()
                }
                ColorDrawable(Color.RED)
            } else {
                ColorDrawable(Color.GREEN)
            }
        }
        lateinit var view: ImageView
        try {
            onMain {
                view = ImageView(context)
                loader.load(view, "example.old", 10001)
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            onMain { loader.load(view, "example.new", 10002) }
            awaitImage(view, Color.GREEN)
            release.countDown()
            assertTrue(returned.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            awaitImage(view, Color.GREEN)
        } finally {
            release.countDown()
            onMain { loader.close() }
        }
    }

    @Test fun invalidationDuringLoadingRefreshesTheVisibleIcon() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val loads = AtomicInteger()
        val loader = AppIconLoader(context, inventory, Dispatchers.IO) { _, _ ->
            if (loads.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                ColorDrawable(Color.RED)
            } else {
                ColorDrawable(Color.GREEN)
            }
        }
        lateinit var view: ImageView
        try {
            onMain {
                view = ImageView(context)
                loader.load(view, "example.updated", 10001)
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            inventory.get().invalidate()
            release.countDown()
            awaitImage(view, Color.GREEN)
            assertEquals(2, loads.get())
        } finally {
            release.countDown()
            onMain { loader.close() }
        }
    }

    @Test fun closingTheScreenDiscardsPendingIconsAndPreventsNewWork() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val loads = AtomicInteger()
        val loader = AppIconLoader(context, inventory, Dispatchers.IO) { _, _ ->
            loads.incrementAndGet()
            entered.countDown()
            try {
                check(release.await(10, TimeUnit.SECONDS))
            } finally {
                returned.countDown()
            }
            ColorDrawable(Color.RED)
        }
        lateinit var view: ImageView
        try {
            onMain {
                view = ImageView(context)
                loader.load(view, "example.app", 10001)
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            onMain { loader.close() }
            release.countDown()
            assertTrue(returned.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            onMain {
                assertNull(view.drawable)
                loader.load(view, "example.other", 10002)
                assertNull(view.drawable)
            }
            assertEquals(1, loads.get())
        } finally {
            release.countDown()
            onMain { loader.close() }
        }
    }

    @Test fun failedIconUsesACachedFallback() {
        val loads = AtomicInteger()
        val loader = AppIconLoader(context, inventory, Dispatchers.IO) { _, _ ->
            loads.incrementAndGet()
            throw IllegalStateException("Icon unavailable")
        }
        lateinit var view: ImageView
        try {
            onMain {
                view = ImageView(context)
                loader.load(view, "example.missing", 10001)
            }
            awaitImage(view)
            onMain { loader.load(view, "example.missing", 10001) }
            awaitImage(view)
            assertEquals(1, loads.get())
        } finally {
            onMain { loader.close() }
        }
    }

    @Test fun realInstalledAndSyntheticIconsLoadAtRowSize() {
        val loader = AppIconLoader(context, inventory)
        lateinit var view: ImageView
        try {
            onMain {
                view = ImageView(context)
                loader.load(view, context.packageName, android.os.Process.myUid())
            }
            awaitImage(view)
            onMain {
                val bitmap = (view.drawable as BitmapDrawable).bitmap
                val size = (60 * context.resources.displayMetrics.density).toInt()
                assertTrue(kotlin.math.abs(bitmap.width - size) <= 1)
                assertEquals(bitmap.width, bitmap.height)
                loader.load(view, "uid -1", -1)
            }
            awaitImage(view)
        } finally {
            onMain { loader.close() }
        }
    }

    @Test fun renderedIconsAreEvictedWhenTheMemoryBudgetIsExceeded() {
        val loads = AtomicInteger()
        val loader = AppIconLoader(context, inventory, Dispatchers.IO) { _, _ ->
            loads.incrementAndGet()
            ColorDrawable(Color.RED)
        }
        lateinit var view: ImageView
        try {
            onMain {
                view = ImageView(context)
                loader.load(view, "example.first", 10001)
            }
            awaitImage(view, Color.RED)
            var bytes = 0
            onMain { bytes = (view.drawable as BitmapDrawable).bitmap.allocationByteCount }
            val count = 1024 * 1024 / bytes + 1
            for (index in 1..count) {
                onMain { loader.load(view, "example.other.$index", 10001 + index) }
                awaitImage(view, Color.RED)
            }
            val loaded = loads.get()
            onMain { loader.load(view, "example.first", 10001) }
            awaitImage(view, Color.RED)
            assertEquals("The oldest icon must have been evicted", loaded + 1, loads.get())
        } finally {
            onMain { loader.close() }
        }
    }
}
