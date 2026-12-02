package pan.alexander.tordnscrypt.vpn.service;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.VPN_SERVICE_ENABLED;
import static pan.alexander.tordnscrypt.vpn.service.ServiceVPN.EXTRA_COMMAND;
import static pan.alexander.tordnscrypt.vpn.service.ServiceVPN.EXTRA_REASON;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.HandlerThread;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import pan.alexander.tordnscrypt.utils.enums.VPNCommand;
import pan.alexander.tordnscrypt.utils.enums.VPNReason;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;

/** Exercises descriptor ownership, the production queue, cleanup retries and reload sequencing. */
@RunWith(AndroidJUnit4.class)
public final class ServiceVPNHandlerTest {
    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue("Handler did not reach checkpoint", latch.await(5, TimeUnit.SECONDS));
    }

    private static final class Backend implements NativeTunnel.Backend {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch exit = new CountDownLatch(1);
        final AtomicInteger destroyed = new AtomicInteger();
        volatile Thread worker;
        volatile boolean uidCachesPresent;
        @Override public long initialize() { return 42; }
        @Override public void start(long context) {}
        @Override public void stop(long context) {}
        @Override public void clear(long context, boolean preserveUidCaches) {
            assertTrue("Cleared before worker exit", worker == null || !worker.isAlive());
            if (!preserveUidCaches) uidCachesPresent = false;
        }
        @Override public void destroy(long context) { clear(context, false); destroyed.incrementAndGet(); }
        void run(long context) {
            worker = Thread.currentThread();
            entered.countDown();
            try { exit.await(); }
            catch (InterruptedException error) { throw new AssertionError(error); }
        }
        void release() throws InterruptedException {
            exit.countDown();
            if (worker != null) {
                worker.join(5000);
                assertFalse(worker.isAlive());
            }
        }
    }

    private static final class TestService extends ServiceVPN {
        final Backend backend = new Backend();
        final NativeTunnel owner = new NativeTunnel(backend, 20);
        final BlockingQueue<Boolean> registrations = new LinkedBlockingQueue<>();
        final BlockingQueue<Long> failures = new LinkedBlockingQueue<>();
        volatile long commandGeneration;
        ServiceVPNHandler commandHandler;
        TestService(Context context) {
            attachBaseContext(context);
            // Suppress UI reporting after a deliberately failed start.
            handler = () -> new Handler(Looper.getMainLooper()) {
                @Override public void dispatchMessage(android.os.Message message) {}
            };
        }
        @Override VpnPreferenceHolder prepareNativeSettings() { owner.prepare(); return null; }
        @Override void withNativeOwnership(Runnable operation) { owner.withOwnership(operation); }
        @Override long cancelNativeRetry() {
            commandGeneration = owner.cancelPendingRetry();
            return commandGeneration;
        }
        @Override void nativeStartFailed(long generation) { failures.add(generation); }
        @Override public boolean isNetworkAvailable() { return false; }
        @Override boolean retryAfterNativeCleanup(NativeTunnel.ShutdownTimeoutException timeout,
                                                  long generation, Runnable retry) {
            boolean registered = owner.retryAfterCleanup(timeout, generation,
                    action -> commandHandler.post(action), retry);
            registrations.add(registered);
            return registered;
        }
        @Override boolean isNativeRunning() { return owner.isRunning(); }
        @Override void stopNative() { owner.stop(); }
        @Override void stopNativeForReload() { owner.stopForReload(); }
        void blockWorker() throws InterruptedException {
            owner.start(() -> {}, backend::run);
            await(backend.entered);
        }
        void awaitRetry() throws InterruptedException {
            assertEquals("Timeout was not registered for retry", Boolean.TRUE,
                    registrations.poll(5, TimeUnit.SECONDS));
        }
    }

    private static final class TestHandler extends ServiceVPNHandler {
        final TestService service;
        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger reloads = new AtomicInteger();
        final AtomicInteger blocks = new AtomicInteger();
        final AtomicInteger unblocks = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch reloaded = new CountDownLatch(1);
        final CountDownLatch unblocked = new CountDownLatch(1);
        final CountDownLatch stopped = new CountDownLatch(1);
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger networkState = new AtomicInteger();
        final BlockingQueue<Integer> preparedStates = new LinkedBlockingQueue<>();
        final CountDownLatch reloadPaused = new CountDownLatch(1);
        volatile CountDownLatch reloadGate;
        volatile Thread restartThread;
        volatile boolean failStartup;
        volatile boolean networkPolicyChanged;
        TestHandler(Looper looper, TestService service, SharedPreferences preferences) {
            super(looper, service);
            this.service = service;
            defaultSharedPreferences = () -> preferences;
        }
        @Override void startPrepared(VpnPreferenceHolder preferences) {
            if (failStartup)
                throw new IllegalArgumentException("Regression startup failure");
            service.owner.start(() -> {}, context -> {});
            starts.incrementAndGet();
            restartThread = Thread.currentThread();
            started.countDown();
        }
        @Override boolean shouldFixTTL() { return true; }
        @Override boolean connectivityChangesPolicy() { return networkPolicyChanged; }
        @Override ReloadPlan prepareReload(VpnPreferenceHolder preferences) {
            preparedStates.add(networkState.get());
            return null;
        }
        @Override String blockTethering() {
            events.add("block");
            blocks.incrementAndGet();
            return "tun-test";
        }
        @Override void restartVpn(ReloadPlan plan, VpnPreferenceHolder preferences) {
            CountDownLatch gate = reloadGate;
            if (gate != null) {
                reloadGate = null;
                reloadPaused.countDown();
                try { await(gate); }
                catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            service.owner.start(() -> {}, context -> {});
            events.add("restart");
            reloads.incrementAndGet();
            restartThread = Thread.currentThread();
            reloaded.countDown();
        }
        @Override void allowTethering(String oldInterface) {
            assertEquals("tun-test", oldInterface);
            events.add("unblock");
            unblocks.incrementAndGet();
            unblocked.countDown();
        }
        @Override void stop() { service.owner.stop(); stopped.countDown(); }
        void barrier() throws InterruptedException {
            CountDownLatch delivered = new CountDownLatch(1);
            assertTrue(post(delivered::countDown));
            await(delivered);
        }
        void afterConnectivityWindow() throws InterruptedException {
            CountDownLatch delivered = new CountDownLatch(1);
            assertTrue(postDelayed(delivered::countDown, CONNECTIVITY_RELOAD_DELAY_MS + 200));
            await(delivered);
        }
    }

    private static final class PausedHandler implements AutoCloseable {
        private final CountDownLatch release = new CountDownLatch(1);

        PausedHandler(Handler handler) throws InterruptedException {
            CountDownLatch entered = new CountDownLatch(1);
            try {
                assertTrue(handler.post(() -> {
                    entered.countDown();
                    try { await(release); }
                    catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(error);
                    }
                }));
                await(entered);
            } catch (InterruptedException | AssertionError error) {
                close();
                throw error;
            }
        }

        @Override public void close() { release.countDown(); }
    }

    private static final class Fixture implements AutoCloseable {
        final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences preferences = context.getSharedPreferences("handler-regression", 0);
        final HandlerThread thread = new HandlerThread("VPN handler regression");
        final BlockingQueue<Intent> serviceRequests = new LinkedBlockingQueue<>();
        final TestService service = new TestService(new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return preferences;
            }
            @Override public ComponentName startService(Intent intent) {
                serviceRequests.add(new Intent(intent));
                handler.queue(intent);
                return intent.getComponent();
            }
        });
        final TestHandler handler;
        Fixture() {
            assertTrue(preferences.edit().clear().putBoolean(VPN_SERVICE_ENABLED, true).commit());
            thread.start();
            handler = new TestHandler(thread.getLooper(), service, preferences);
            service.commandHandler = handler;
        }
        void queue(VPNCommand command) {
            Intent intent = new Intent().putExtra(EXTRA_COMMAND, command);
            handler.queue(intent);
        }
        void connectivity(int state) {
            handler.networkState.set(state);
            handler.queue(new Intent().putExtra(EXTRA_COMMAND, VPNCommand.RELOAD)
                    .putExtra(EXTRA_REASON, VPNReason.NETWORK_AVAILABLE));
        }
        @Override public void close() throws InterruptedException {
            service.owner.retire();
            service.backend.release();
            handler.removeCallbacksAndMessages(null);
            thread.quit();
            thread.join(5000);
            assertFalse("Handler leaked", thread.isAlive());
            service.owner.close();
            assertTrue(preferences.edit().clear().commit());
        }
    }

    @Test public void internetConfirmationsCoalesceAndRespectStop() throws Exception {
        ModulesStatus status = ModulesStatus.getInstance();
        OperationMode savedMode = status.getMode();
        ModuleState savedDnsState = status.getDnsCryptState();
        try (Fixture fixture = new Fixture()) {
            status.setMode(OperationMode.VPN_MODE);
            status.setDnsCryptState(ModuleState.RUNNING);
            fixture.connectivity(1);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                fixture.service.onConnectionChecked(true);
                fixture.service.onConnectionChecked(true);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            fixture.handler.barrier();
            assertEquals("Confirmation must retain the pending quiet window", 0,
                    fixture.handler.reloads.get());
            assertEquals(1, fixture.serviceRequests.size());
            assertEquals(VPNReason.INTERNET_AVAILABLE,
                    ServiceVPN.getReason(fixture.serviceRequests.remove()));
            fixture.connectivity(2);
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(2), fixture.handler.preparedStates.poll());

            fixture.queue(VPNCommand.STOP);
            long generation = fixture.service.commandGeneration;
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                fixture.service.onConnectionChecked(false);
                fixture.service.onConnectionChecked(true);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(1, fixture.serviceRequests.size());
            assertEquals("Confirmation must not cancel the accepted stop", generation,
                    fixture.service.commandGeneration);
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
        } finally {
            status.setMode(savedMode);
            status.setDnsCryptState(savedDnsState);
        }
    }

    @Test public void networkPolicyChangesBypassConnectivityDelay() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.handler.networkPolicyChanged = true;
            fixture.connectivity(1);
            fixture.handler.barrier();
            assertEquals(1, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(1), fixture.handler.preparedStates.poll());
        }
    }

    @Test public void stopCancelsImmediateConnectivityReload() throws Exception {
        try (Fixture fixture = new Fixture()) {
            try (PausedHandler ignored = new PausedHandler(fixture.handler)) {
                fixture.handler.networkPolicyChanged = true;
                fixture.connectivity(1);
                fixture.queue(VPNCommand.STOP);
                long generation = fixture.service.commandGeneration;
                fixture.connectivity(2);
                assertEquals(generation, fixture.service.commandGeneration);
            }
            fixture.handler.barrier();
            assertEquals("STOP must cancel connectivity work even when it is immediate", 0,
                    fixture.handler.reloads.get());
            await(fixture.handler.stopped);
            assertTrue(fixture.handler.preparedStates.isEmpty());
            assertFalse(fixture.service.owner.isRunning());
        }
    }

    @Test public void laterConnectivityCannotDelayAnImmediateConnectivityReload() throws Exception {
        try (Fixture fixture = new Fixture()) {
            try (PausedHandler ignored = new PausedHandler(fixture.handler)) {
                fixture.handler.networkPolicyChanged = true;
                fixture.connectivity(1);
                fixture.handler.networkPolicyChanged = false;
                fixture.connectivity(2);
            }
            fixture.handler.barrier();
            assertEquals(1, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(2), fixture.handler.preparedStates.poll());
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
        }
    }

    @Test public void connectivityReasonsShareQuietWindow() throws Exception {
        try (Fixture fixture = new Fixture()) {
            VPNReason[] reasons = {VPNReason.NETWORK_AVAILABLE, VPNReason.LINK_PROPERTIES_CHANGED,
                    VPNReason.CONNECTED_STATE_CHANGED, VPNReason.INTERNET_AVAILABLE};
            for (int i = 0; i < reasons.length; i++) {
                fixture.handler.networkState.set(i);
                fixture.handler.queue(new Intent().putExtra(EXTRA_COMMAND, VPNCommand.RELOAD)
                        .putExtra(EXTRA_REASON, reasons[i]));
                fixture.handler.barrier();
                assertEquals("Reason must retain the quiet window: " + reasons[i], 0,
                        fixture.handler.reloads.get());
            }
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(reasons.length - 1), fixture.handler.preparedStates.poll());
            assertTrue(fixture.handler.preparedStates.isEmpty());
        }
    }

    @Test public void otherReloadReasonsRemainImmediate() throws Exception {
        for (VPNReason reason : VPNReason.values()) {
            if (reason == VPNReason.NETWORK_AVAILABLE || reason == VPNReason.LINK_PROPERTIES_CHANGED
                    || reason == VPNReason.CONNECTED_STATE_CHANGED || reason == VPNReason.INTERNET_AVAILABLE) {
                continue;
            }
            try (Fixture fixture = new Fixture()) {
                fixture.handler.queue(new Intent().putExtra(EXTRA_COMMAND, VPNCommand.RELOAD)
                        .putExtra(EXTRA_REASON, reason));
                fixture.handler.barrier();
                assertEquals("Reason must remain immediate: " + reason, 1,
                        fixture.handler.reloads.get());
            }
        }
    }

    @Test public void missingAndInvalidReasonsRemainImmediate() throws Exception {
        Intent[] requests = {new Intent(),
                new Intent().putExtra(EXTRA_REASON, "Network available"),
                new Intent().putExtra(EXTRA_REASON, VPNCommand.RELOAD),
                new Intent().putExtra(EXTRA_REASON, 42)};
        for (Intent request : requests) {
            try (Fixture fixture = new Fixture()) {
                assertEquals(VPNReason.UNKNOWN, ServiceVPN.getReason(request));
                fixture.handler.queue(request.putExtra(EXTRA_COMMAND, VPNCommand.RELOAD));
                fixture.handler.barrier();
                assertEquals(1, fixture.handler.reloads.get());
            }
        }
    }

    @Test public void enumReasonsSurviveIntentParcelingForEveryCommand() {
        for (VPNCommand command : VPNCommand.values()) {
            for (VPNReason reason : VPNReason.values()) {
                Intent intent = new Intent().putExtra(EXTRA_COMMAND, command).putExtra(EXTRA_REASON, reason);
                Parcel parcel = Parcel.obtain();
                try {
                    intent.writeToParcel(parcel, 0);
                    parcel.setDataPosition(0);
                    Intent delivered = Intent.CREATOR.createFromParcel(parcel);
                    delivered.setExtrasClassLoader(VPNReason.class.getClassLoader());
                    assertEquals(reason, ServiceVPN.getReason(delivered));
                } finally {
                    parcel.recycle();
                }
            }
        }
    }

    @Test public void connectivityReasonDoesNotDelayExplicitStart() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.handler.queue(new Intent().putExtra(EXTRA_COMMAND, VPNCommand.START)
                    .putExtra(EXTRA_REASON, VPNReason.NETWORK_AVAILABLE));
            fixture.handler.barrier();
            assertEquals(1, fixture.handler.starts.get());
            assertEquals(0, fixture.handler.reloads.get());
        }
    }

    @Test public void connectivityBurstReloadsOnceUsingLatestState() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.connectivity(1);
            fixture.handler.barrier();
            assertEquals("Connectivity must wait for the burst to settle", 0, fixture.handler.reloads.get());
            fixture.connectivity(2);
            fixture.connectivity(3);
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(3), fixture.handler.preparedStates.poll());
            assertTrue(fixture.handler.preparedStates.isEmpty());
        }
    }

    @Test public void immediatePolicyReloadSupersedesConnectivityDelay() throws Exception {
        try (Fixture fixture = new Fixture()) {
            try (PausedHandler ignored = new PausedHandler(fixture.handler)) {
                fixture.connectivity(1);
                fixture.queue(VPNCommand.RELOAD);
                fixture.connectivity(2);
            }
            fixture.handler.barrier();
            assertEquals("Policy reload must not inherit the connectivity delay", 1, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(2), fixture.handler.preparedStates.poll());
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
        }
    }

    @Test public void stopCancelsConnectivityAndIgnoresLateNotifications() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.connectivity(1);
            fixture.queue(VPNCommand.STOP);
            long generation = fixture.service.commandGeneration;
            fixture.connectivity(2);
            assertEquals(generation, fixture.service.commandGeneration);
            fixture.handler.afterConnectivityWindow();
            assertEquals(0, fixture.handler.reloads.get());
            assertTrue(fixture.handler.hasMessages(VPNCommand.STOP.ordinal())
                    || fixture.handler.stopped.getCount() == 0);
            fixture.queue(VPNCommand.START);
            await(fixture.handler.started);
            fixture.connectivity(3);
            fixture.handler.afterConnectivityWindow();
            assertEquals(1, fixture.handler.reloads.get());
        }
    }

    @Test public void connectivityDuringReloadProducesOneLatestFollowup() throws Exception {
        try (Fixture fixture = new Fixture()) {
            CountDownLatch release = new CountDownLatch(1);
            fixture.handler.reloadGate = release;
            try {
                fixture.connectivity(1);
                await(fixture.handler.reloadPaused);
                fixture.connectivity(2);
                fixture.connectivity(3);
                fixture.connectivity(4);
            } finally {
                release.countDown();
            }
            fixture.handler.afterConnectivityWindow();
            assertEquals(2, fixture.handler.reloads.get());
            assertEquals(Integer.valueOf(1), fixture.handler.preparedStates.poll());
            assertEquals(Integer.valueOf(4), fixture.handler.preparedStates.poll());
            assertTrue(fixture.handler.preparedStates.isEmpty());
        }
    }

    @Test public void continuousConnectivityHasABoundedDelay() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.connectivity(0);
            for (int i = 1; i <= 12; i++) {
                int state = i;
                assertTrue(fixture.handler.postDelayed(() -> fixture.connectivity(state), i * 500L));
            }
            Integer prepared = fixture.handler.preparedStates.poll(7, TimeUnit.SECONDS);
            assertNotNull("Continuous notifications postponed recovery indefinitely", prepared);
            assertTrue("Recovery must happen before the notifications finish", prepared < 12);
            fixture.handler.barrier();
            assertEquals(1, fixture.handler.reloads.get());
        }
    }

    private static final class DescriptorHandler extends ServiceVPNHandler {
        RuntimeException networkFailure;

        DescriptorHandler(Fixture fixture) {
            super(fixture.thread.getLooper(), fixture.service);
        }

        @Override void setUnderlyingNetwork() {
            if (networkFailure != null) {
                throw networkFailure;
            }
        }
    }

    private static ServiceVPN.Builder descriptorBuilder(ServiceVPN service,
                                                        ParcelFileDescriptor descriptor) {
        return service.new Builder() {
            @Override public ParcelFileDescriptor establish() { return descriptor; }
        };
    }

    private static void assertClosed(ParcelFileDescriptor descriptor) {
        try {
            descriptor.getFd();
            fail("Startup failure left the VPN descriptor open");
        } catch (IllegalStateException expected) {
            // ParcelFileDescriptor rejects access after close.
        }
    }

    @Test public void networkSetupFailureClosesEstablishedDescriptor() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor read = pipe[0]; ParcelFileDescriptor write = pipe[1]) {
                DescriptorHandler handler = new DescriptorHandler(fixture);
                handler.networkFailure = new IllegalStateException("Network setup failed");
                assertNull(handler.startVPN(descriptorBuilder(fixture.service, read)));
                assertClosed(read);
            }
        }
    }

    @Test public void networkSecurityFailureClosesDescriptorAndPropagates() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor read = pipe[0]; ParcelFileDescriptor write = pipe[1]) {
                DescriptorHandler handler = new DescriptorHandler(fixture);
                SecurityException failure = new SecurityException("VPN permission revoked");
                handler.networkFailure = failure;
                try {
                    handler.startVPN(descriptorBuilder(fixture.service, read));
                    fail("SecurityException was swallowed");
                } catch (SecurityException expected) {
                    assertSame(failure, expected);
                }
                assertClosed(read);
            }
        }
    }

    @Test public void successfulSetupTransfersOpenDescriptorToCaller() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor read = pipe[0]; ParcelFileDescriptor write = pipe[1]) {
                DescriptorHandler handler = new DescriptorHandler(fixture);
                assertSame(read, handler.startVPN(descriptorBuilder(fixture.service, read)));
                assertTrue("Successful startup closed the VPN descriptor", read.getFd() >= 0);
            }
        }
    }

    @Test public void failedEstablishmentReturnsNull() throws Exception {
        try (Fixture fixture = new Fixture()) {
            DescriptorHandler handler = new DescriptorHandler(fixture);
            assertNull(handler.startVPN(descriptorBuilder(fixture.service, null)));
        }
    }

    @Test public void reloadTimeoutRetriesOnHandlerAndBalancesTethering() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.service.blockWorker();
            fixture.service.backend.uidCachesPresent = true;
            fixture.queue(VPNCommand.RELOAD);
            fixture.service.awaitRetry();
            assertEquals(0, fixture.handler.blocks.get());
            assertEquals(0, fixture.handler.reloads.get());
            fixture.service.backend.release();
            await(fixture.handler.reloaded);
            await(fixture.handler.unblocked);
            fixture.handler.barrier();
            assertSame(fixture.thread, fixture.handler.restartThread);
            assertEquals(1, fixture.handler.reloads.get());
            assertEquals(1, fixture.handler.blocks.get());
            assertEquals(1, fixture.handler.unblocks.get());
            assertTrue("Cleanup retry was treated as terminal", fixture.service.failures.isEmpty());
            assertArrayEquals(new String[]{"block", "restart", "unblock"}, fixture.handler.events.toArray());
            assertFalse(fixture.service.reloading);
            assertTrue(fixture.service.backend.uidCachesPresent);
        }
    }

    @Test public void nativeCleanupBindsBothCacheModesAndDestroysContext() throws Exception {
        try (Fixture fixture = new Fixture()) {
            Method initialize = ServiceVPN.class.getDeclaredMethod("jni_init", int.class);
            Method clear = ServiceVPN.class.getDeclaredMethod("jni_clear", long.class, boolean.class);
            Method destroy = ServiceVPN.class.getDeclaredMethod("jni_done", long.class);
            initialize.setAccessible(true); clear.setAccessible(true); destroy.setAccessible(true);
            long context = (long) initialize.invoke(fixture.service, android.os.Build.VERSION.SDK_INT);
            assertNotEquals(0L, context);
            try {
                clear.invoke(fixture.service, context, true);
                clear.invoke(fixture.service, context, false);
            } finally {
                destroy.invoke(fixture.service, context);
            }
        }
    }

    @Test public void startTimeoutRetriesAfterPreviousOwnerCleanup() throws Exception {
        Backend previousBackend = new Backend();
        NativeTunnel previous = new NativeTunnel(previousBackend, 20);
        try (Fixture fixture = new Fixture()) {
            previous.start(() -> {}, previousBackend::run);
            await(previousBackend.entered);
            fixture.queue(VPNCommand.START);
            fixture.service.awaitRetry();
            assertEquals(0, fixture.handler.starts.get());
            assertEquals(0, previousBackend.destroyed.get());
            previousBackend.release();
            await(fixture.handler.started);
            fixture.handler.barrier();
            assertEquals(1, previousBackend.destroyed.get());
            assertEquals(1, fixture.handler.starts.get());
            assertSame(fixture.thread, fixture.handler.restartThread);
        } finally {
            previousBackend.release();
            previous.close();
        }
    }

    @Test public void queuedStopCancelsReloadBeforeDelayedStopExecutes() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.service.blockWorker();
            fixture.queue(VPNCommand.RELOAD);
            fixture.service.awaitRetry();
            fixture.queue(VPNCommand.STOP);
            fixture.service.backend.release();
            await(fixture.handler.stopped);
            fixture.handler.barrier();
            assertEquals(0, fixture.handler.reloads.get());
            assertEquals(0, fixture.handler.blocks.get());
            assertEquals(0, fixture.handler.unblocks.get());
        }
    }

    @Test public void queuedStartSupersedesTimedOutReload() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.service.blockWorker();
            fixture.queue(VPNCommand.RELOAD);
            fixture.service.awaitRetry();
            fixture.queue(VPNCommand.START);
            fixture.service.awaitRetry();
            fixture.service.backend.release();
            await(fixture.handler.started);
            fixture.handler.barrier();
            assertEquals(1, fixture.handler.starts.get());
            assertEquals(0, fixture.handler.reloads.get());
            assertEquals(0, fixture.handler.blocks.get());
        }
    }

    @Test public void terminalStartupFailureNotifiesServiceWithCommandGeneration() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.handler.failStartup = true;
            fixture.queue(VPNCommand.START);
            Long generation = fixture.service.failures.poll(5, TimeUnit.SECONDS);
            assertNotNull("Startup failure did not reach service recovery state", generation);
            assertEquals(fixture.service.commandGeneration, generation.longValue());
            fixture.handler.barrier();
            assertEquals(0, fixture.handler.starts.get());
            assertTrue(fixture.service.registrations.isEmpty());
        }
    }
}
