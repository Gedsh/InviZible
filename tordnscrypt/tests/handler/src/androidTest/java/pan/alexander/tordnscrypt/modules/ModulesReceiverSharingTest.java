package pan.alexander.tordnscrypt.modules;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.net.ConnectivityManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Unit;
import kotlinx.coroutines.CoroutineExceptionHandlerKt;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.ExecutorCoroutineDispatcher;
import kotlinx.coroutines.ExecutorsKt;
import kotlinx.coroutines.Job;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingInteractor;
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingRepository;
import pan.alexander.tordnscrypt.domain.internet_sharing.TetheringState;
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalIpv4Interface;
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalNetworkState;
import pan.alexander.tordnscrypt.domain.internet_sharing.HotspotState;
import pan.alexander.tordnscrypt.utils.ap.AndroidInternetSharingDataSource;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;
import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.WIFI_ACCESS_POINT_IS_ON;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.USB_MODEM_IS_ON;

@RunWith(AndroidJUnit4.class)
public final class ModulesReceiverSharingTest {
    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final OperationMode savedMode = status.getMode();
        final boolean savedUpdate = status.isIptablesRulesUpdateRequested();
        final AtomicReference<Thread> thread = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
            Thread created = new Thread(task, "sharing-regression");
            thread.set(created);
            return created;
        });
        final ExecutorCoroutineDispatcher dispatcher = ExecutorsKt.from(worker);
        final AtomicInteger serviceStarts = new AtomicInteger();
        final Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            @Override public ComponentName startService(Intent intent) {
                serviceStarts.incrementAndGet();
                return intent.getComponent();
            }
            @Override public ComponentName startForegroundService(Intent intent) {
                serviceStarts.incrementAndGet();
                return intent.getComponent();
            }
        };
        final Map<String, Boolean> flags = new HashMap<>();
        Runnable discovery = () -> {};
        List<String> tetherInterfaces;
        boolean usbOn;
        List<LocalIpv4Interface> usbInterfaces = Arrays.asList(
                new LocalIpv4Interface("rndis0", "192.168.42.1", 24));
        LocalIpv4Interface hotspot = new LocalIpv4Interface("ap0", "172.20.5.1", 28);
        AndroidInternetSharingDataSource source;
        final InternetSharingRepository repository = (InternetSharingRepository) Proxy.newProxyInstance(
                InternetSharingRepository.class.getClassLoader(), new Class<?>[]{InternetSharingRepository.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getLocalNetworkState":
                            List<LocalIpv4Interface> downstreams = new ArrayList<>();
                            if (hotspot != null) downstreams.add(hotspot);
                            if (usbOn) downstreams.addAll(usbInterfaces);
                            return new LocalNetworkState(HotspotState.UNKNOWN, hotspot, null,
                                    null, downstreams);
                        case "getTetheringState":
                            discovery.run();
                            return new TetheringState(hotspot, usbOn, false, "172.20.5.0/28",
                                    "192.168.42.0/24", "tun0", "ap0", "rndis0", "eth0");
                        case "setTetherInterfaceNames":
                            @SuppressWarnings("unchecked") List<String> names = (List<String>) args[0];
                            tetherInterfaces = names;
                            usbOn = names != null && names.contains("rndis0");
                            return null;
                        case "addListener": source.addListener((Runnable) args[0]); return null;
                        case "removeListener": source.removeListener((Runnable) args[0]); return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
        final InternetSharingInteractor interactor = new InternetSharingInteractor(repository);
        final PreferenceRepository preferences = (PreferenceRepository) Proxy.newProxyInstance(
                PreferenceRepository.class.getClassLoader(), new Class<?>[]{PreferenceRepository.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getBoolPreference")) return Boolean.TRUE.equals(flags.get(args[0]));
                    if (method.getName().equals("setBoolPreference")) flags.put((String) args[0], (Boolean) args[1]);
                    return null;
                });
        final CoroutineExecutor executor = new CoroutineExecutor(CoroutineScopeKt.CoroutineScope(dispatcher),
                CoroutineExceptionHandlerKt.CoroutineExceptionHandler((scope, error) -> {
                    failure.set(error);
                    return Unit.INSTANCE;
                }));
        final ModulesReceiver receiver = new ModulesReceiver(() -> preferences, null, null,
                interactor, executor, null, null, null, null, null, null);
        final Method check;

        Fixture() throws Exception {
            status.setMode(OperationMode.ROOT_MODE);
            flags.put(WIFI_ACCESS_POINT_IS_ON, true);
            status.setIptablesRulesUpdateRequested(false);
            Field contextField = ModulesReceiver.class.getDeclaredField("context");
            contextField.setAccessible(true);
            contextField.set(receiver, context);
            check = ModulesReceiver.class.getDeclaredMethod("checkInternetSharingState", Intent.class);
            check.setAccessible(true);
            startChecks();
        }

        void startChecks() throws Exception {
            Method start = ModulesReceiver.class.getDeclaredMethod("setSharingChecksActive", boolean.class);
            start.setAccessible(true);
            start.invoke(receiver, true);
        }

        Job signal() throws Exception {
            return signal(new Intent("android.net.wifi.WIFI_AP_STATE_CHANGED"));
        }

        Job signal(Intent intent) throws Exception {
            check.invoke(receiver, intent);
            return (Job) field(receiver, "checkTetheringTask");
        }

        void await(Job job) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!job.isCompleted() && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue("Sharing check did not finish", job.isCompleted());
            assertNull(failure.get());
        }

        void awaitDelay() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while ((thread.get() == null || thread.get().getState() != Thread.State.TIMED_WAITING)
                    && System.nanoTime() < deadline) Thread.sleep(10);
            assertNotNull(thread.get());
            assertEquals(Thread.State.TIMED_WAITING, thread.get().getState());
        }

        @Override public void close() throws Exception {
            receiver.unregisterReceivers();
            dispatcher.close();
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            status.setIptablesRulesUpdateRequested(savedUpdate);
            status.setMode(savedMode);
        }
    }

    @Test(timeout = 25000) public void usbStartSurvivesHotspotCallbackAndStopsWithEmptyList() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.hotspot = null;
            fixture.flags.put(WIFI_ACCESS_POINT_IS_ON, false);
            fixture.await(fixture.signal(new Intent("android.net.conn.TETHER_STATE_CHANGED")
                    .putExtra("tetherArray", new String[]{"rndis0"})));
            assertEquals(Arrays.asList("rndis0"), fixture.tetherInterfaces);
            assertTrue(fixture.flags.get(USB_MODEM_IS_ON));
            assertTrue(fixture.status.isIptablesRulesUpdateRequested());
            fixture.status.setIptablesRulesUpdateRequested(false);
            fixture.await(fixture.signal());
            assertEquals(Arrays.asList("rndis0"), fixture.tetherInterfaces);
            assertTrue(fixture.flags.get(USB_MODEM_IS_ON));
            assertFalse("Hotspot callback needlessly refreshed USB rules", fixture.status.isIptablesRulesUpdateRequested());
            fixture.await(fixture.signal(new Intent("android.net.conn.TETHER_STATE_CHANGED")
                    .putStringArrayListExtra("tetherArray", new ArrayList<>())));
            assertFalse(fixture.flags.get(USB_MODEM_IS_ON));
            assertTrue(fixture.status.isIptablesRulesUpdateRequested());
        }
    }

    @Test(timeout = 15000) public void legacyActiveArrayPreservesUsbInterface() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.await(fixture.signal(new Intent("android.net.conn.TETHER_STATE_CHANGED")
                    .putStringArrayListExtra("activeArray", new ArrayList<>(Arrays.asList("rndis0")))));
            assertEquals(Arrays.asList("rndis0"), fixture.tetherInterfaces);
            assertTrue(fixture.flags.get(USB_MODEM_IS_ON));
        }
    }

    @Test(timeout = 35000) public void changedHotspotSubnetRefreshesRulesEvenWhileHotspotRemainsOn() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.await(fixture.signal());
            assertTrue(fixture.status.isIptablesRulesUpdateRequested());
            fixture.status.setIptablesRulesUpdateRequested(false);
            fixture.await(fixture.signal());
            assertFalse("Unchanged hotspot needlessly refreshed rules", fixture.status.isIptablesRulesUpdateRequested());
            fixture.hotspot = new LocalIpv4Interface("ap0", "172.20.8.1", 27);
            fixture.await(fixture.signal());
            assertTrue(fixture.status.isIptablesRulesUpdateRequested());
            assertTrue(fixture.flags.get(WIFI_ACCESS_POINT_IS_ON));
        }
    }

    @Test(timeout = 35000) public void changedUsbAddressRefreshesRulesWithoutTogglingTethering() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.hotspot = null;
            fixture.flags.put(WIFI_ACCESS_POINT_IS_ON, false);
            fixture.usbOn = true;
            fixture.flags.put(USB_MODEM_IS_ON, true);
            fixture.await(fixture.signal());
            fixture.status.setIptablesRulesUpdateRequested(false);
            fixture.await(fixture.signal());
            assertFalse("Unchanged downstreams needlessly refreshed rules",
                    fixture.status.isIptablesRulesUpdateRequested());

            fixture.usbInterfaces = Arrays.asList(new LocalIpv4Interface("rndis0", "172.20.8.1", 27),
                    new LocalIpv4Interface("rndis0", "172.20.9.1", 27));
            fixture.await(fixture.signal());
            assertTrue("Changed USB address left DNS reply rules stale",
                    fixture.status.isIptablesRulesUpdateRequested());
            assertTrue(fixture.flags.get(USB_MODEM_IS_ON));

            fixture.status.setIptablesRulesUpdateRequested(false);
            java.util.Collections.reverse(fixture.usbInterfaces);
            fixture.await(fixture.signal());
            assertFalse("Interface enumeration order needlessly refreshed rules",
                    fixture.status.isIptablesRulesUpdateRequested());

            fixture.receiver.unregisterReceivers();
            fixture.startChecks();
            fixture.await(fixture.signal());
            assertTrue("Restarted observation retained its previous downstream snapshot",
                    fixture.status.isIptablesRulesUpdateRequested());
        }
    }

    @Test(timeout = 15000) public void cancelledCheckDoesNotPublishHotspotOff() throws Exception {
        try (Fixture fixture = new Fixture()) {
            Job job = fixture.signal();
            fixture.awaitDelay();
            job.cancel(null);
            fixture.await(job);
            assertTrue(fixture.flags.get(WIFI_ACCESS_POINT_IS_ON));
            assertFalse(fixture.status.isIptablesRulesUpdateRequested());
        }
    }

    @Test(timeout = 15000) public void unregisterDuringDelayCancelsCheckWithoutPublishing() throws Exception {
        try (Fixture fixture = new Fixture()) {
            Job job = fixture.signal();
            fixture.awaitDelay();
            fixture.receiver.unregisterReceivers();
            assertTrue("Unregistration left a sharing check alive", job.isCancelled());
            fixture.await(job);
            assertNull("Late callbacks must not schedule another check", fixture.signal());
            assertTrue(fixture.flags.get(WIFI_ACCESS_POINT_IS_ON));
            assertFalse(fixture.status.isIptablesRulesUpdateRequested());
            assertEquals(0, fixture.serviceStarts.get());
        }
    }

    @Test(timeout = 15000) public void failedNetworkUnregistrationStillReleasesSharing() throws Exception {
        try (Fixture fixture = new Fixture()) {
            AndroidInternetSharingDataSource repository = new AndroidInternetSharingDataSource(fixture.context);
            fixture.source = repository;
            Runnable listener = (Runnable) field(fixture.receiver, "sharingStateChanged");
            Field observing = ModulesReceiver.class.getDeclaredField("sharingObserverRegistered");
            observing.setAccessible(true);
            Field callback = ModulesReceiver.class.getDeclaredField("commonNetworkCallback");
            callback.setAccessible(true);
            try {
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> repository.addListener(listener));
                observing.set(fixture.receiver, true);
                // The real framework rejects unregistration of a callback that was never registered.
                callback.set(fixture.receiver, new ConnectivityManager.NetworkCallback());
                Job job = fixture.signal();
                fixture.awaitDelay();
                try {
                    fixture.receiver.unregisterReceivers();
                    fail("The unregistered network callback must exercise the failure path");
                } catch (IllegalArgumentException expected) {
                    assertTrue("Network cleanup failure left a sharing check alive", job.isCancelled());
                    fixture.await(job);
                    assertFalse((Boolean) field(fixture.receiver, "sharingChecksActive"));
                    assertFalse((Boolean) observing.get(fixture.receiver));
                    assertNull(field(repository, "receiver"));
                    assertNull(field(repository, "networkCallback"));
                    assertNull(field(repository, "session"));
                    assertNull("Late callbacks must not schedule another check", fixture.signal());
                    assertFalse(fixture.status.isIptablesRulesUpdateRequested());
                    assertEquals(0, fixture.serviceStarts.get());
                }
            } finally {
                callback.set(fixture.receiver, null);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> repository.removeListener(listener));
            }
        }
    }

    @Test(timeout = 25000) public void unregisterDuringDiscoveryDiscardsLateResult() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture()) {
            fixture.hotspot = null;
            fixture.discovery = () -> {
                entered.countDown();
                // Model a platform read that does not finish when interrupted.
                boolean finished = false;
                while (!finished) {
                    try {
                        release.await();
                        finished = true;
                    } catch (InterruptedException ignored) {}
                }
            };
            Job job = fixture.signal();
            try {
                assertTrue(entered.await(8, TimeUnit.SECONDS));
                fixture.receiver.unregisterReceivers();
                fixture.startChecks();
            } finally {
                release.countDown();
            }
            fixture.await(job);
            assertTrue(fixture.flags.get(WIFI_ACCESS_POINT_IS_ON));
            assertFalse(fixture.status.isIptablesRulesUpdateRequested());
            assertEquals(0, fixture.serviceStarts.get());
            fixture.discovery = () -> {};
            fixture.hotspot = new LocalIpv4Interface("ap0", "172.20.8.1", 27);
            fixture.await(fixture.signal());
            assertTrue("A new observation must still publish its result",
                    fixture.status.isIptablesRulesUpdateRequested());
        } finally {
            release.countDown();
        }
    }
}
