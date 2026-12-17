package pan.alexander.tordnscrypt.data.connection_records

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.domain.connection_records.entities.DnsRecord
import pan.alexander.tordnscrypt.vpn.service.ServiceVPN
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ConnectionRecordsGetterTest {
    private val name = ComponentName("test", ServiceVPN::class.java.name)

    private class TestService : ServiceVPN() {
        var clears = 0
        override fun clearDnsQueryRawRecords() {
            clears++
        }
    }

    private class BindingContext : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        val attempts = CopyOnWriteArrayList<ServiceConnection>()
        val released = CopyOnWriteArrayList<ServiceConnection>()
        val active = Collections.newSetFromMap(ConcurrentHashMap<ServiceConnection, Boolean>())
        var result = true
        var failure: RuntimeException? = null
        var entered: CountDownLatch? = null
        var proceed: CountDownLatch? = null

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            assertEquals(ServiceVPN::class.java.name, service.component?.className)
            assertEquals(Context.BIND_IMPORTANT, flags)
            attempts.add(conn)
            entered?.countDown()
            proceed?.let { check(it.await(5, TimeUnit.SECONDS)) }
            active.add(conn)
            failure?.let { throw it }
            return result
        }

        override fun unbindService(conn: ServiceConnection) {
            check(active.remove(conn)) { "Unbinding an unregistered connection" }
            released.add(conn)
        }
    }

    private fun service(address: String): TestService = TestService().apply {
        dnsQueryRawRecords[DnsRecord(1L, "example.com", "example.com", "", "", 0, address)] = 1L
    }

    @Test fun failedBindIsReleasedAndNextReadRecovers() {
        val context = BindingContext().apply { result = false }
        val getter = ConnectionRecordsGetter(context)
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        assertTrue(context.active.isEmpty())
        assertEquals(1, context.released.size)
        context.result = true
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        assertEquals(2, context.attempts.size)
        val service = service("192.0.2.1")
        context.attempts.last().onServiceConnected(name, service.VPNBinder())
        assertSame(service.dnsQueryRawRecords, getter.getConnectionRawRecords())
        getter.connectionRawRecordsNoMoreRequired()
        assertTrue(context.active.isEmpty())
    }

    @Test fun bindExceptionIsReleasedAndNextReadRetries() {
        val context = BindingContext().apply { failure = SecurityException("Unavailable service") }
        val getter = ConnectionRecordsGetter(context)
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        assertTrue(context.active.isEmpty())
        context.failure = null
        getter.getConnectionRawRecords()
        assertEquals(2, context.attempts.size)
        getter.connectionRawRecordsNoMoreRequired()
        assertEquals(2, context.released.size)
    }

    @Test fun pendingBindIsNotRepeatedAndClearUsesOnlyCurrentService() {
        val context = BindingContext()
        val getter = ConnectionRecordsGetter(context)
        repeat(3) { assertTrue(getter.getConnectionRawRecords().isEmpty()) }
        assertEquals(1, context.attempts.size)
        val service = service("192.0.2.1")
        context.attempts.single().onServiceConnected(name, service.VPNBinder())
        getter.clearConnectionRawRecords()
        assertEquals(1, service.clears)
        getter.connectionRawRecordsNoMoreRequired()
        getter.clearConnectionRawRecords()
        assertEquals(1, service.clears)
        getter.connectionRawRecordsNoMoreRequired()
        assertEquals(1, context.released.size)
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun disconnectRetainsRegistrationAndReconnectUsesNewService() {
        val context = BindingContext()
        val getter = ConnectionRecordsGetter(context)
        getter.getConnectionRawRecords()
        val connection = context.attempts.single()
        val first = service("192.0.2.1")
        connection.onServiceConnected(name, first.VPNBinder())
        connection.onServiceDisconnected(name)
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        assertEquals(1, context.attempts.size)
        val second = service("192.0.2.2")
        connection.onServiceConnected(name, second.VPNBinder())
        assertSame(second.dnsQueryRawRecords, getter.getConnectionRawRecords())
        connection.onServiceDisconnected(name)
        getter.connectionRawRecordsNoMoreRequired()
        assertTrue(context.active.isEmpty())
    }

    @SdkSuppress(maxSdkVersion = 25)
    @Test fun legacyDisconnectReleasesRegistrationAndRetries() {
        val context = BindingContext()
        val getter = ConnectionRecordsGetter(context)
        getter.getConnectionRawRecords()
        val old = context.attempts.single()
        old.onServiceDisconnected(name)
        assertTrue(context.active.isEmpty())
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        assertEquals(2, context.attempts.size)
        val service = service("192.0.2.2")
        old.onServiceConnected(name, service.VPNBinder())
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        context.attempts.last().onServiceConnected(name, service.VPNBinder())
        assertSame(service.dnsQueryRawRecords, getter.getConnectionRawRecords())
        getter.connectionRawRecordsNoMoreRequired()
        assertTrue(context.active.isEmpty())
    }

    @SdkSuppress(maxSdkVersion = 25)
    @Suppress("DEPRECATION") // Accessibility nodes still require recycling on these legacy APIs.
    @Test fun legacyServiceStopAndRestartCanReadAgain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val intent = Intent().setComponent(ComponentName(instrumentation.context.packageName,
            BindingTestService::class.java.name))
        val disconnected = CountDownLatch(1)
        val current = AtomicReference(service("192.0.2.1"))
        val connections = ConcurrentHashMap<ServiceConnection, ServiceConnection>()
        val context = object : ContextWrapper(target) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
                val delegate = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        conn.onServiceConnected(name, current.get().VPNBinder())
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        conn.onServiceDisconnected(name)
                        disconnected.countDown()
                    }
                }
                connections[conn] = delegate
                return target.bindService(intent, delegate, flags)
            }

            override fun unbindService(conn: ServiceConnection) {
                target.unbindService(checkNotNull(connections.remove(conn)))
            }
        }
        val getter = ConnectionRecordsGetter(context)
        fun awaitRecords() {
            val deadline = SystemClock.uptimeMillis() + 10000
            while (SystemClock.uptimeMillis() < deadline) {
                if (getter.getConnectionRawRecords() === current.get().dnsQueryRawRecords) {
                    return
                }
                SystemClock.sleep(25)
            }
            fail("Records did not reconnect after the real service lifecycle transition")
        }
        try {
            // Activate a freshly installed test APK before starting its service.
            target.startActivity(Intent().setComponent(ComponentName(instrumentation.context.packageName,
                "androidx.test.core.app.InstrumentationActivityInvoker\$EmptyActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val activityDeadline = SystemClock.uptimeMillis() + 10000
            var activityVisible = false
            while (!activityVisible && SystemClock.uptimeMillis() < activityDeadline) {
                val root = instrumentation.uiAutomation.rootInActiveWindow
                activityVisible = root?.packageName?.toString() == instrumentation.context.packageName
                root?.recycle()
                if (!activityVisible) {
                    SystemClock.sleep(25)
                }
            }
            assertTrue("Test package activity did not become visible", activityVisible)
            assertNotNull(target.startService(intent))
            awaitRecords()
            assertTrue(target.stopService(intent))
            assertTrue(disconnected.await(10, TimeUnit.SECONDS))
            current.set(service("192.0.2.2"))
            assertNotNull(target.startService(intent))
            awaitRecords()
        } finally {
            try {
                getter.connectionRawRecordsNoMoreRequired()
            } finally {
                try {
                    target.stopService(intent)
                } finally {
                    target.sendBroadcast(Intent(
                        "androidx.test.core.app.InstrumentationActivityInvoker.FINISH_EMPTY_ACTIVITIES"
                    ).setPackage(instrumentation.context.packageName))
                }
            }
        }
        assertTrue(connections.isEmpty())
    }

    @Test fun callbacksFromReleasedAttemptCannotReplaceOrClearNewService() {
        val context = BindingContext()
        val getter = ConnectionRecordsGetter(context)
        getter.getConnectionRawRecords()
        val old = context.attempts.single()
        getter.connectionRawRecordsNoMoreRequired()
        getter.getConnectionRawRecords()
        val current = context.attempts.last()
        assertNotSame(old, current)
        val first = service("192.0.2.1")
        old.onServiceConnected(name, first.VPNBinder())
        assertTrue(getter.getConnectionRawRecords().isEmpty())
        val second = service("192.0.2.2")
        current.onServiceConnected(name, second.VPNBinder())
        old.onServiceDisconnected(name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            old.onBindingDied(name)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            old.onNullBinding(name)
        }
        assertSame(second.dnsQueryRawRecords, getter.getConnectionRawRecords())
        getter.connectionRawRecordsNoMoreRequired()
        assertTrue(context.active.isEmpty())
    }

    @SdkSuppress(minSdkVersion = 26)
    @Test fun deadBindingIsReleasedAndCanRetry() = rejectedBinding { it.onBindingDied(name) }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun nullBindingIsReleasedAndCanRetry() = rejectedBinding { it.onNullBinding(name) }

    @Test fun unexpectedBinderIsReleasedAndCanRetry() = rejectedBinding {
        it.onServiceConnected(name, Binder())
    }

    private fun rejectedBinding(reject: (ServiceConnection) -> Unit) {
        val context = BindingContext()
        val getter = ConnectionRecordsGetter(context)
        getter.getConnectionRawRecords()
        reject(context.attempts.single())
        assertTrue(context.active.isEmpty())
        getter.getConnectionRawRecords()
        assertEquals(2, context.attempts.size)
        getter.connectionRawRecordsNoMoreRequired()
        assertEquals(2, context.released.size)
    }

    @Test fun cleanupWaitsForInFlightBindAndReleasesIt() {
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val context = BindingContext().apply {
            this.entered = entered
            this.proceed = proceed
        }
        val getter = ConnectionRecordsGetter(context)
        val failure = AtomicReference<Throwable>()
        val reading = Thread {
            try {
                getter.getConnectionRawRecords()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        val cleanupStarted = CountDownLatch(1)
        val cleanup = Thread {
            try {
                cleanupStarted.countDown()
                getter.connectionRawRecordsNoMoreRequired()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        try {
            reading.start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            cleanup.start()
            assertTrue(cleanupStarted.await(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (cleanup.isAlive && cleanup.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield()
            }
        } finally {
            proceed.countDown()
            reading.join(5000)
            cleanup.join(5000)
        }
        assertFalse(reading.isAlive)
        assertFalse(cleanup.isAlive)
        assertNull(failure.get())
        assertEquals(1, context.released.size)
        assertTrue(context.active.isEmpty())
    }
}
