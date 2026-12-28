package pan.alexander.tordnscrypt.modules;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.VPN_SERVICE_ENABLED;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_DNS64;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_DNS64_PREFIX;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;
import android.os.Handler;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.core.content.IntentCompat;

import org.junit.Test;
import org.junit.Assume;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.lang.reflect.Constructor;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import kotlin.Unit;
import kotlinx.coroutines.CoroutineExceptionHandlerKt;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.ExecutorCoroutineDispatcher;
import kotlinx.coroutines.ExecutorsKt;

import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor;
import pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.utils.enums.VPNCommand;
import pan.alexander.tordnscrypt.utils.enums.VPNReason;
import pan.alexander.tordnscrypt.settings.PathVars;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;
import pan.alexander.tordnscrypt.utils.filemanager.FileManager;

/** Exercises the real network callback; only the opt-in live test registers it. */
@RunWith(AndroidJUnit4.class)
public final class ModulesReceiverLinkPropertiesTest {
    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final OperationMode savedMode = status.getMode();
        final ModuleState savedDnsState = status.getDnsCryptState();
        final ModuleState savedTorState = status.getTorState();
        final boolean savedMetered = status.isNetworkMetered();
        final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences preferences = target.getSharedPreferences("link-reload-regression", 0);
        final List<Runnable> scheduledWork = new ArrayList<>();
        boolean acceptScheduledWork = true;
        final Handler handler = new Handler(Looper.getMainLooper()) {
            @Override public boolean sendMessageAtTime(Message message, long uptimeMillis) {
                if (!acceptScheduledWork) return false;
                if (message.getCallback() != null) scheduledWork.add(message.getCallback());
                return super.sendMessageAtTime(message, uptimeMillis);
            }
        };
        final List<Intent> commands = new ArrayList<>();
        int networkChanges;
        int automaticChecks;
        int ordinaryChecks;
        boolean internetAvailable;
        boolean reportedNetworkAvailable;
        boolean networkAvailable;
        final Network network = network(60000);
        final ConnectivityManager.NetworkCallback callback;
        final ModulesReceiver receiver;
        ConnectivityManager liveConnectivity;
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final ExecutorCoroutineDispatcher dispatcher = ExecutorsKt.from(worker);
        final AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        final File configRoot = new File(target.getCacheDir(), "nat64-reconciliation-test");
        final File config = new File(configRoot, "app_data/dnscrypt-proxy/dnscrypt-proxy.toml");
        final Context context = new ContextWrapper(target) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return preferences;
            }

            @Override public ComponentName startService(Intent intent) {
                commands.add(new Intent(intent));
                return intent.getComponent();
            }
        };

        Fixture(boolean legacy, ConnectivityManager connectivity) throws Exception {
            assertTrue(preferences.edit().clear().putBoolean(VPN_SERVICE_ENABLED, true).commit());
            ConnectionCheckerInteractor checker = (ConnectionCheckerInteractor) Proxy.newProxyInstance(
                    ConnectionCheckerInteractor.class.getClassLoader(),
                    new Class<?>[]{ConnectionCheckerInteractor.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("checkInternetConnectionIfStale")) automaticChecks++;
                        if (method.getName().equals("checkInternetConnection")) ordinaryChecks++;
                        if (method.getName().equals("setInternetConnectionResult")) internetAvailable = (boolean) args[0];
                        if (method.getName().equals("getInternetConnectionResult")) return internetAvailable;
                        if (method.getName().equals("getNetworkConnectionResult")) return reportedNetworkAvailable;
                        if (method.getName().equals("onNetworkChanged")) networkChanges++;
                        if (method.getName().equals("setNetworkConnectionResult")) {
                            boolean available = (boolean) args[0];
                            if (networkAvailable != available) networkChanges++;
                            networkAvailable = available;
                        }
                        return method.getReturnType() == boolean.class ? false : null;
                    });
            Constructor<PathVars> constructor = PathVars.class.getDeclaredConstructor(Context.class);
            constructor.setAccessible(true);
            PathVars paths = constructor.newInstance(new ContextWrapper(target) {
                @Override public ApplicationInfo getApplicationInfo() {
                    ApplicationInfo info = new ApplicationInfo(super.getApplicationInfo());
                    info.dataDir = configRoot.getAbsolutePath();
                    return info;
                }
            });
            CoroutineExecutor executor = new CoroutineExecutor(
                    CoroutineScopeKt.CoroutineScope(dispatcher),
                    CoroutineExceptionHandlerKt.CoroutineExceptionHandler((coroutineContext, error) -> {
                        workerFailure.set(error);
                        return Unit.INSTANCE;
                    }));
            receiver = new ModulesReceiver(null, () -> preferences, () -> checker,
                    null, executor, () -> handler, null, null, () -> paths, null, null);
            Field contextField = ModulesReceiver.class.getDeclaredField("context");
            contextField.setAccessible(true);
            contextField.set(receiver, context);
            Method create = ModulesReceiver.class.getDeclaredMethod("createNetworkCallback",
                    ConnectivityManager.class, boolean.class);
            create.setAccessible(true);
            callback = (ConnectivityManager.NetworkCallback) create.invoke(receiver, connectivity, legacy);
            status.setMode(VPN_MODE);
            status.setDnsCryptState(RUNNING);
        }

        void deliver(LinkProperties properties) {
            run(() -> callback.onLinkPropertiesChanged(network, properties));
        }

        void makeNetworkActive() throws Exception {
            // A real manager rejects the synthetic network as inactive. The callback's existing
            // null-manager mode selects it, without changing the phone's actual connectivity.
            for (Field field : callback.getClass().getDeclaredFields()) {
                if (field.getType() == ConnectivityManager.class) {
                    field.setAccessible(true);
                    field.set(callback, null);
                    return;
                }
            }
            throw new AssertionError("Missing captured connectivity manager");
        }

        void run(Runnable action) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }

        void assertReloads(int count) {
            assertEquals(count, commands.size());
            for (Intent command : commands) {
                assertEquals(VPNCommand.RELOAD,
                        IntentCompat.getSerializableExtra(command, "Command", VPNCommand.class));
            }
        }

        void reconcile(String prefix) throws Exception {
            Method manage = callback.getClass().getDeclaredMethod("manageNat64AndDns",
                    String.class, List.class, List.class);
            manage.setAccessible(true);
            manage.invoke(callback, prefix, Collections.emptyList(), Collections.emptyList());
        }

        void executePending() throws Exception {
            assertEquals(1, scheduledWork.size());
            run(() -> {
                handler.removeCallbacksAndMessages(null);
                scheduledWork.remove(0).run();
            });
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertNull(workerFailure.get());
        }

        void seedPrefix(String prefix) {
            assertTrue(config.getParentFile().isDirectory() || config.getParentFile().mkdirs());
            assertTrue(FileManager.writeTextFileSynchronous(context, config.getAbsolutePath(),
                    Collections.singletonList("prefix = ['" + prefix + "']")));
            assertTrue(preferences.edit().putBoolean(DNSCRYPT_DNS64, true)
                    .putString(DNSCRYPT_DNS64_PREFIX, prefix).commit());
        }

        void registerLiveCallback(ConnectivityManager manager) {
            status.setDnsCryptState(ModuleState.STOPPED);
            status.setTorState(ModuleState.STOPPED);
            acceptScheduledWork = false;
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .build();
            run(() -> manager.registerNetworkCallback(request, callback, new Handler(Looper.getMainLooper())));
            liveConnectivity = manager;
        }

        void assertPrefix(String prefix) {
            assertEquals(prefix, preferences.getString(DNSCRYPT_DNS64_PREFIX, ""));
            assertTrue(preferences.getBoolean(DNSCRYPT_DNS64, false));
            assertEquals(Collections.singletonList("prefix = ['" + prefix + "']"),
                    FileManager.readTextFileSynchronous(context, config.getAbsolutePath()));
        }

        @Override public void close() {
            if (liveConnectivity != null) {
                run(() -> liveConnectivity.unregisterNetworkCallback(callback));
            }
            run(() -> handler.removeCallbacksAndMessages(null));
            dispatcher.close();
            status.setTorState(savedTorState);
            try {
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new AssertionError(error);
            }
            assertTrue(!config.exists() || config.delete());
            assertTrue(!config.getParentFile().exists() || config.getParentFile().delete());
            assertTrue(!configRoot.exists() || new File(configRoot, "app_data").delete());
            assertTrue(!configRoot.exists() || configRoot.delete());
            status.setMode(savedMode);
            status.setDnsCryptState(savedDnsState);
            status.setNetworkMetered(savedMetered);
            assertTrue(preferences.edit().clear().commit());
        }
    }

    @Test public void liveVpnModeMeteringFollowsPhysicalNetworks() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments()
                .getString("liveVpnMetering")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(manager);
        try (Fixture fixture = new Fixture(false, manager)) {
            fixture.registerLiveCallback(manager);
            awaitVpnMetering(fixture, manager, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportVpnStage("wifi_ready", manager);
            awaitVpnMetering(fixture, manager, NetworkCapabilities.TRANSPORT_CELLULAR, true);
            reportVpnStage("cellular_ready", manager);
            awaitVpnMetering(fixture, manager, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportVpnStage("wifi_returned", manager);
            awaitVpnMetering(fixture, manager, -1, true);
            reportVpnStage("network_lost", manager);
            awaitVpnMetering(fixture, manager, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportVpnStage("wifi_restored", manager);
        }
    }

    private static void awaitVpnMetering(Fixture fixture, ConnectivityManager manager,
                                        int transport, boolean metered) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(3);
        while (SystemClock.elapsedRealtime() < deadline) {
            NetworkCapabilities active = manager.getNetworkCapabilities(manager.getActiveNetwork());
            boolean activeVpn = active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
            boolean vpnPresent = false;
            boolean physicalInternet = false;
            boolean matchingPhysical = false;
            for (Network network : manager.getAllNetworks()) {
                NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                if (capabilities == null) {
                    continue;
                }
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    vpnPresent = true;
                } else if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    physicalInternet = true;
                    if (transport >= 0 && capabilities.hasTransport(transport)
                            && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                            && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != metered) {
                        matchingPhysical = true;
                    }
                }
            }
            boolean expectedNetwork = transport < 0
                    ? vpnPresent && !physicalInternet : activeVpn && matchingPhysical;
            if (expectedNetwork && fixture.status.isNetworkMetered() == metered) {
                return;
            }
            Thread.sleep(100);
        }
        fail("VPN mode did not reach physical transport=" + transport
                + " metered=" + metered + "; cached=" + fixture.status.isNetworkMetered());
    }

    private static void reportVpnStage(String stage, ConnectivityManager manager) {
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(manager.getActiveNetwork());
        Bundle status = new Bundle();
        status.putString("vpn_metering_stage", stage);
        status.putBoolean("vpn_unmetered", capabilities != null
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    @Test public void connectivityCallbacksRefreshMeteringAndLossDisablesLookups() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            boolean expected = true;
            fixture.status.setNetworkMetered(!expected);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities()));
            assertEquals(expected, fixture.status.isNetworkMetered());
            fixture.status.setNetworkMetered(false);
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.status.setNetworkMetered(!expected);
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            assertEquals(expected, fixture.status.isNetworkMetered());
        }
    }

    @Test public void unmeteredVpnDoesNotHideMeteredCellularNetwork() throws Exception {
        Network vpn = network(60001);
        Network cellular = network(60002);
        NetworkCapabilities vpnCapabilities = capabilities(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        NetworkCapabilities metered = capabilities(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        try (Fixture fixture = new Fixture(false, cm)) {
            fixture.status.setNetworkMetered(false);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(cellular, metered));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(vpn, vpnCapabilities));
            assertTrue(fixture.status.isNetworkMetered());
            Network wifi = network(60003);
            NetworkCapabilities unvalidatedWifi = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(wifi, unvalidatedWifi));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onAvailable(wifi));
            assertTrue(fixture.status.isNetworkMetered());
            NetworkCapabilities unmetered = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(wifi, unmetered));
            assertFalse(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(cellular, metered));
            assertFalse(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(wifi));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(cellular));
            assertTrue(fixture.status.isNetworkMetered());
        }
    }

    @Test public void secondaryCellularNetworkCannotClearPrimaryValidation() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            Network primary = network(60004);
            Network secondary = network(60005);
            Network wifi = network(60006);
            NetworkCapabilities primaryCapabilities = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            NetworkCapabilities secondaryCapabilities = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            NetworkCapabilities wifiCapabilities = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(primary, primaryCapabilities));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(wifi, wifiCapabilities));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(secondary, secondaryCapabilities));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(secondary));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(primary));
            assertFalse(fixture.status.isNetworkMetered());
        }
    }

    @Test public void physicalMeteringSelectionDoesNotOverrideRootDefault() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            NetworkCapabilities wifi = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, wifi));
            assertFalse(fixture.status.isNetworkMetered());
            fixture.status.setMode(OperationMode.ROOT_MODE);
            fixture.status.setNetworkMetered(true);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, wifi));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.status.setMode(VPN_MODE);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, wifi));
            assertFalse(fixture.status.isNetworkMetered());
        }
    }

    @Test public void satelliteMeteringFollowsCapabilitiesAndPreservesWifiPreference() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM);
        try (Fixture fixture = new Fixture(false, null)) {
            NetworkCapabilities satellite = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_SATELLITE)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, satellite));
            assertTrue(fixture.networkAvailable);
            assertFalse(fixture.status.isNetworkMetered());
            NetworkCapabilities meteredSatellite = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_SATELLITE)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, meteredSatellite));
            assertTrue(fixture.status.isNetworkMetered());
            Network wifi = network(60010);
            NetworkCapabilities wifiCapabilities = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(wifi, wifiCapabilities));
            assertFalse(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(wifi));
            assertTrue(fixture.networkAvailable);
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertFalse(fixture.networkAvailable);
        }
    }

    @Test public void satelliteCannotOverwriteCellularValidationOrMetering() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM);
        try (Fixture fixture = new Fixture(false, null)) {
            NetworkCapabilities cellular = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
            NetworkCapabilities satellite = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_SATELLITE)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            Network other = network(60011);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, cellular));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(other, satellite));
            assertTrue(fixture.status.isNetworkMetered());
            fixture.run(() -> fixture.callback.onLost(other));
            assertTrue(fixture.networkAvailable);
            assertTrue(fixture.status.isNetworkMetered());
            assertTrue(((java.util.Set<?>) field(fixture.callback, "validated"))
                    .contains(NetworkChecker.networkToId(cellular)));
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertFalse(fixture.networkAvailable);
        }
    }

    @Test public void satelliteServiceLossAndRecoveryReconcileConnectivity() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM);
        try (Fixture fixture = new Fixture(false, null)) {
            NetworkCapabilities internet = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_SATELLITE)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_MMS)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            NetworkCapabilities service = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_SATELLITE)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_MMS));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, internet));
            assertTrue(fixture.networkAvailable);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, service));
            assertFalse(fixture.networkAvailable);
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            assertFalse(fixture.networkAvailable);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, internet));
            assertTrue(fixture.networkAvailable);
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertFalse(fixture.networkAvailable);
        }
    }

    @Test public void imsOnlyCellularNetworkDoesNotEnableReverseLookups() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            Network ims = network(60007);
            NetworkCapabilities imsCapabilities = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_IMS)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(ims, imsCapabilities));
            assertTrue(fixture.status.isNetworkMetered());
            assertFalse(fixture.networkAvailable);
            fixture.run(() -> fixture.callback.onAvailable(ims));
            fixture.run(() -> fixture.callback.onLinkPropertiesChanged(ims, new LinkProperties()));
            assertFalse(fixture.networkAvailable);
            assertTrue(fixture.commands.isEmpty());
            assertEquals(0, fixture.networkChanges);
            assertTrue(((Map<?, ?>) field(fixture.callback, "networks")).isEmpty());
            fixture.run(() -> fixture.callback.onLost(ims));
            assertTrue(fixture.status.isNetworkMetered());
            assertTrue(((Map<?, ?>) field(fixture.callback, "capabilitiesByNetwork")).isEmpty());
        }
    }

    @Test public void cellularInternetLossAndRecoveryReconcileConnectivity() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            NetworkCapabilities internet = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_IMS)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            NetworkCapabilities ims = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_IMS)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, internet));
            assertTrue(fixture.networkAvailable);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, ims));
            assertFalse(fixture.networkAvailable);
            assertTrue(((Map<?, ?>) field(fixture.callback, "networks")).isEmpty());
            int commandsAfterLoss = fixture.commands.size();
            fixture.run(() -> fixture.callback.onLinkPropertiesChanged(fixture.network, new LinkProperties()));
            assertFalse(fixture.networkAvailable);
            assertEquals(commandsAfterLoss, fixture.commands.size());
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, internet));
            assertTrue(fixture.networkAvailable);
            assertTrue(fixture.commands.size() > commandsAfterLoss);
            assertEquals(1, ((Map<?, ?>) field(fixture.callback, "networks")).size());
        }
    }

    @Test public void imsChangesDoNotDisturbWifiOrKeepCellularConnected() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            Network imsNetwork = network(60008);
            NetworkCapabilities wifi = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            NetworkCapabilities ims = capabilities(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_IMS)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, wifi));
            assertTrue(fixture.networkAvailable);
            int changes = fixture.networkChanges;
            int commands = fixture.commands.size();
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(imsNetwork, ims));
            fixture.run(() -> fixture.callback.onAvailable(imsNetwork));
            assertTrue(fixture.networkAvailable);
            assertFalse(fixture.status.isNetworkMetered());
            assertEquals(changes, fixture.networkChanges);
            assertEquals(commands, fixture.commands.size());
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertFalse(fixture.networkAvailable);
            assertTrue(fixture.status.isNetworkMetered());
        }
    }

    @Test public void cellularWithoutInternetFlagRemainsAvailableAcrossCallbacks() throws Exception {
        int[] roles = {-1, NetworkCapabilities.NET_CAPABILITY_DUN, NetworkCapabilities.NET_CAPABILITY_FOTA};
        for (int role : roles) {
            try (Fixture fixture = new Fixture(false, null)) {
                NetworkRequest.Builder builder = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                if (role >= 0) {
                    builder.addCapability(role);
                }
                if (role == NetworkCapabilities.NET_CAPABILITY_DUN) {
                    builder.addCapability(NetworkCapabilities.NET_CAPABILITY_IMS);
                }
                NetworkCapabilities cellular = capabilities(builder);
                fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, cellular));
                assertTrue(fixture.networkAvailable);
                fixture.run(() -> fixture.callback.onAvailable(fixture.network));
                fixture.run(() -> fixture.callback.onLinkPropertiesChanged(fixture.network, new LinkProperties()));
                assertTrue(fixture.networkAvailable);
                assertEquals(1, ((Map<?, ?>) field(fixture.callback, "networks")).size());
                Network wifi = network(60009);
                fixture.run(() -> fixture.callback.onCapabilitiesChanged(wifi,
                        capabilities(NetworkCapabilities.TRANSPORT_WIFI)));
                fixture.run(() -> fixture.callback.onLost(wifi));
                assertTrue("Cellular network must remain available for role " + role, fixture.networkAvailable);
                fixture.run(() -> fixture.callback.onLost(fixture.network));
                assertFalse(fixture.networkAvailable);
            }
        }
    }

    @Test public void pendingNat64ReconciliationUsesLatestPrefix() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.seedPrefix("64:ff9b::/96");
            fixture.reconcile("2001:db8:1::/96");
            fixture.reconcile("2001:db8:2::/96");
            fixture.executePending();
            fixture.assertPrefix("2001:db8:2::/96");
        }
    }

    @Test public void unsupportedDns64PrefixCannotBeWrittenToConfig() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.seedPrefix("64:ff9b::/96");
            Method update = fixture.callback.getClass().getDeclaredMethod(
                    "updateDNSCryptNat64Prefix", boolean.class, String.class);
            update.setAccessible(true);
            for (String prefix : Arrays.asList("2001:db8::/80", "2001:db8::/128",
                    "192.0.2.0/32", "2001:db8::", "fe80::%wlan0/64")) {
                assertFalse(prefix, (boolean) update.invoke(fixture.callback, true, prefix));
                fixture.assertPrefix("64:ff9b::/96");
            }
        }
    }

    @Test public void nat64MetadataAcceptsOnlySupportedIpv6Prefixes() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
        try (Fixture fixture = new Fixture(false, null)) {
            Method get = fixture.callback.getClass().getDeclaredMethod("getNat64Prefix", LinkProperties.class);
            get.setAccessible(true);
            LinkProperties properties = properties();
            for (int mask : new int[]{32, 40, 48, 56, 64, 96}) {
                IpPrefix prefix = prefix("2001:db8::/" + mask);
                // Bypass Android versions that only permit /96 in their setter.
                setField(properties, "mNat64Prefix", prefix);
                assertEquals(prefix.toString(), get.invoke(fixture.callback, properties));
            }
            for (String value : Arrays.asList("2001:db8::/80", "2001:db8::/128", "192.0.2.0/32")) {
                setField(properties, "mNat64Prefix", prefix(value));
                assertEquals(value, "", get.invoke(fixture.callback, properties));
            }
        }
    }

    @Test public void unsupportedNat64MetadataDisablesOldPrefixWithoutRepeatedReloads() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.seedPrefix("64:ff9b::/96");
            LinkProperties properties = properties();
            setField(properties, "mNat64Prefix", prefix("2001:db8::/80"));
            fixture.deliver(properties);
            fixture.executePending();
            assertFalse(fixture.preferences.getBoolean(DNSCRYPT_DNS64, true));
            assertEquals(Collections.singletonList("#prefix = ['64:ff9b::/96']"),
                    FileManager.readTextFileSynchronous(fixture.context, fixture.config.getAbsolutePath()));
            int reloads = fixture.commands.size();
            setField(properties, "mNat64Prefix", prefix("2001:db8::/128"));
            fixture.deliver(properties);
            fixture.assertReloads(reloads);
            assertTrue(fixture.scheduledWork.isEmpty());
        }
    }

    @Test public void pendingNat64ReconciliationCanReturnToSavedPrefix() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.seedPrefix("64:ff9b::/96");
            fixture.reconcile("2001:db8:1::/96");
            fixture.reconcile("64:ff9b::/96");
            fixture.executePending();
            fixture.assertPrefix("64:ff9b::/96");
        }
    }

    @Test public void nat64HandoverDuringConfigIoUsesLatestPrefix() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.seedPrefix("64:ff9b::/96");
            Thread worker = fixture.worker.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            Field lockField = FileManager.class.getDeclaredField("reentrantLock");
            lockField.setAccessible(true);
            ReentrantLock fileLock = (ReentrantLock) lockField.get(null);
            fixture.reconcile("2001:db8:1::/96");
            fileLock.lock();
            try {
                fixture.run(() -> {
                    fixture.handler.removeCallbacksAndMessages(null);
                    fixture.scheduledWork.remove(0).run();
                });
                long deadline = SystemClock.uptimeMillis() + 5000;
                while (!fileLock.hasQueuedThread(worker) && SystemClock.uptimeMillis() < deadline) {
                    SystemClock.sleep(10);
                }
                assertTrue("Worker must reach config I/O", fileLock.hasQueuedThread(worker));
                fixture.reconcile("64:ff9b::/96");
                assertTrue("Only the active worker is needed", fixture.scheduledWork.isEmpty());
            } finally {
                fileLock.unlock();
            }
            fixture.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertNull(fixture.workerFailure.get());
            fixture.assertPrefix("64:ff9b::/96");
            assertNull(field(fixture.callback, "restartTask"));
        }
    }

    private static Network network(int id) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeInt(id);
            // Newer creators also read the private-DNS bypass flag; older ones ignore it.
            parcel.writeInt(0);
            parcel.setDataPosition(0);
            return Network.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    // These constructors and LinkProperties mutators exist on API 23, but were hidden
    // from the public SDK until API 29/30. Keep their reflective use in test fixtures.
    private static LinkProperties emptyProperties() {
        try {
            return LinkProperties.class.getConstructor().newInstance();
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Cannot construct LinkProperties fixture", error);
        }
    }

    private static NetworkCapabilities capabilities() {
        return capabilities(new NetworkRequest.Builder());
    }

    private static NetworkCapabilities capabilities(int transport) {
        NetworkRequest.Builder builder = new NetworkRequest.Builder().addTransportType(transport);
        if (transport == NetworkCapabilities.TRANSPORT_CELLULAR) {
            builder.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }
        return capabilities(builder);
    }

    @SuppressWarnings("deprecation")
    private static NetworkCapabilities capabilities(NetworkRequest.Builder builder) {
        Parcel parcel = Parcel.obtain();
        try {
            // API 23-27 include a Parcelable class header; API 28+ write capabilities directly.
            builder.build().writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                return parcel.readParcelable(NetworkCapabilities.class.getClassLoader());
            }
            return NetworkCapabilities.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static void setLinkAddresses(LinkProperties properties, Collection<LinkAddress> addresses) {
        updateProperties(properties, "setLinkAddresses", Collection.class, addresses);
    }

    private static void setDnsServers(LinkProperties properties, Collection<InetAddress> addresses) {
        updateProperties(properties, "setDnsServers", Collection.class, addresses);
    }

    private static void setInterfaceName(LinkProperties properties, String name) {
        updateProperties(properties, "setInterfaceName", String.class, name);
    }

    private static void setMtu(LinkProperties properties, int mtu) {
        updateProperties(properties, "setMtu", int.class, mtu);
    }

    private static void addRoute(LinkProperties properties, RouteInfo route) {
        updateProperties(properties, "addRoute", RouteInfo.class, route);
    }

    private static void updateProperties(LinkProperties properties, String method, Class<?> type, Object value) {
        try {
            LinkProperties.class.getMethod(method, type).invoke(properties, value);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Cannot update LinkProperties fixture: " + method, error);
        }
    }

    // These framework values have no public SDK constructors. Build isolated parcels;
    // older creators ignore the trailing lifetime/route-MTU fields added in newer releases.
    private static LinkAddress address(String value) throws Exception {
        String[] parts = value.split("/");
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeByteArray(InetAddress.getByName(parts[0]).getAddress());
            parcel.writeInt(Integer.parseInt(parts[1]));
            parcel.writeInt(0); // Address flags.
            parcel.writeInt(0); // Global scope.
            parcel.writeLong(Long.MAX_VALUE);
            parcel.writeLong(Long.MAX_VALUE);
            parcel.setDataPosition(0);
            return LinkAddress.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static IpPrefix prefix(String value) throws Exception {
        String[] parts = value.split("/");
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeByteArray(InetAddress.getByName(parts[0]).getAddress());
            parcel.writeInt(Integer.parseInt(parts[1]));
            parcel.setDataPosition(0);
            return IpPrefix.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static RouteInfo route(String value, String gateway) throws Exception {
        String[] parts = value.split("/");
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeByteArray(InetAddress.getByName(parts[0]).getAddress());
            parcel.writeInt(Integer.parseInt(parts[1]));
            parcel.setDataPosition(0);
            IpPrefix prefix = IpPrefix.CREATOR.createFromParcel(parcel);
            parcel.setDataSize(0);
            parcel.setDataPosition(0);
            parcel.writeParcelable(prefix, 0);
            parcel.writeByteArray(gateway == null ? null : InetAddress.getByName(gateway).getAddress());
            parcel.writeString("test0");
            parcel.writeInt(1); // RTN_UNICAST.
            parcel.writeInt(0); // Per-route MTU, where supported.
            parcel.setDataPosition(0);
            return RouteInfo.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static LinkProperties properties() throws Exception {
        LinkProperties properties = emptyProperties();
        setInterfaceName(properties, "test0");
        setLinkAddresses(properties, Arrays.asList(
                address("192.0.2.10/24"), address("2001:db8::10/64")));
        addRoute(properties, route("0.0.0.0/0", "192.0.2.1"));
        setDnsServers(properties, Collections.singletonList(InetAddress.getByName("192.0.2.53")));
        setMtu(properties, 1500);
        return properties;
    }

    @Test public void screenOnRequestsAutomaticChecksWithoutClaimingDelayedCheckSlot() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.status.setTorState(RUNNING);
            fixture.internetAvailable = true;
            fixture.reportedNetworkAvailable = true;
            Method screen = ModulesReceiver.class.getDeclaredMethod("interactiveStateChanged", Intent.class);
            screen.setAccessible(true);
            screen.invoke(fixture.receiver, new Intent(Intent.ACTION_SCREEN_ON));
            screen.invoke(fixture.receiver, new Intent(Intent.ACTION_SCREEN_ON));
            assertEquals(2, fixture.automaticChecks);
            assertEquals(0, fixture.ordinaryChecks);
            assertTrue(fixture.internetAvailable);
            assertFalse(((AtomicBoolean) field(fixture.receiver, "isCheckingInternetConnection")).get());
        }
    }

    @Test public void duplicateCapabilitiesCheckFreshnessOnlyWhenTimerRuns() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.status.setTorState(ModuleState.STOPPED);
            NetworkCapabilities capabilities = capabilities(NetworkCapabilities.TRANSPORT_WIFI);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.status.setTorState(RUNNING);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            assertEquals(1, fixture.scheduledWork.size());
            assertEquals(0, fixture.automaticChecks);
            fixture.internetAvailable = true;
            int ordinaryChecks = fixture.ordinaryChecks;
            fixture.executePending();
            assertEquals(1, fixture.automaticChecks);
            assertEquals(ordinaryChecks, fixture.ordinaryChecks);
            assertTrue(fixture.internetAvailable);
            assertFalse(((AtomicBoolean) field(fixture.receiver, "isCheckingInternetConnection")).get());
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            assertEquals(1, fixture.scheduledWork.size());
        }
    }

    @Test public void rejectedAutomaticCheckTimerReleasesSchedulingSlot() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.status.setTorState(ModuleState.STOPPED);
            NetworkCapabilities capabilities = capabilities(NetworkCapabilities.TRANSPORT_WIFI);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.status.setTorState(RUNNING);
            fixture.acceptScheduledWork = false;
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            assertTrue(fixture.scheduledWork.isEmpty());
            assertFalse(((AtomicBoolean) field(fixture.receiver, "isCheckingInternetConnection")).get());
            fixture.acceptScheduledWork = true;
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            assertEquals(1, fixture.scheduledWork.size());
        }
    }

    @Test public void recoveryAndLossReloadsHaveExpectedReasons() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            fixture.deliver(properties());
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertEquals(3, fixture.commands.size());
            assertEquals(VPNReason.NETWORK_AVAILABLE,
                    IntentCompat.getSerializableExtra(fixture.commands.get(0), "Reason", VPNReason.class));
            assertEquals(VPNReason.LINK_PROPERTIES_CHANGED,
                    IntentCompat.getSerializableExtra(fixture.commands.get(1), "Reason", VPNReason.class));
            assertEquals(VPNReason.NETWORK_LOST,
                    IntentCompat.getSerializableExtra(fixture.commands.get(2), "Reason", VPNReason.class));
        }
    }

    @Test public void legacyDuplicatesAndAddressReorderingDoNotReload() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.deliver(properties());
            int changes = fixture.networkChanges;
            assertTrue(changes > 0);
            fixture.deliver(properties());
            LinkProperties reordered = properties();
            List<LinkAddress> addresses = new ArrayList<>(reordered.getLinkAddresses());
            Collections.reverse(addresses);
            setLinkAddresses(reordered, addresses);
            fixture.deliver(reordered);
            fixture.assertReloads(1);
            assertEquals(changes, fixture.networkChanges);
        }
    }

    @Test public void modernHandoverResetsProbeBackoffWithoutRepeatedCapabilityResets() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.deliver(properties());
            int changes = fixture.networkChanges;
            Network other = network(60001);
            NetworkCapabilities capabilities = capabilities();
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(other, capabilities));
            assertTrue(fixture.networkChanges > changes);
            changes = fixture.networkChanges;
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(other, capabilities));
            assertEquals(changes, fixture.networkChanges);
        }
    }

    @Test public void vpnFilteringUsesNotVpnCapabilityFromCallback() throws Exception {
        for (boolean vpnTransport : new boolean[]{false, true}) {
            for (boolean notVpn : new boolean[]{false, true}) {
                try (Fixture fixture = new Fixture(false, null)) {
                    NetworkRequest.Builder builder = new NetworkRequest.Builder();
                    if (vpnTransport) builder.addTransportType(NetworkCapabilities.TRANSPORT_VPN);
                    if (!notVpn) builder.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
                    NetworkCapabilities supplied = capabilities(builder);
                    assertEquals(notVpn, supplied.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN));
                    assertEquals(vpnTransport, supplied.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
                    fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, supplied));
                    assertEquals("Availability must follow NOT_VPN, regardless of transport",
                            notVpn, fixture.networkAvailable);
                    assertEquals(!notVpn, ((Map<?, ?>) field(fixture.callback, "networks")).isEmpty());
                    assertEquals(!notVpn, fixture.networkChanges == 0);
                    assertTrue(fixture.commands.isEmpty());
                }
            }
        }
    }

    @Test public void losingSecondaryNetworkDoesNotResetProbeBackoff() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            Network other = network(60001);
            NetworkCapabilities mobile = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR);
            NetworkCapabilities wifi = capabilities(NetworkCapabilities.TRANSPORT_WIFI);
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, mobile));
            fixture.run(() -> fixture.callback.onAvailable(other));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(other, wifi));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, mobile));
            int changes = fixture.networkChanges;
            fixture.run(() -> fixture.callback.onLost(other));
            assertTrue(fixture.networkAvailable);
            assertEquals(changes, fixture.networkChanges);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, mobile));
            assertEquals(changes, fixture.networkChanges);
        }
    }

    @Test public void losingLastNetworkStillResetsProbeBackoff() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            int changes = fixture.networkChanges;
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertFalse(fixture.networkAvailable);
            assertTrue(fixture.networkChanges > changes);
        }
    }

    @Test public void lossUsesCachedTransportWhenPlatformCapabilitiesAreGone() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(connectivity);
        try (Fixture fixture = new Fixture(false, connectivity)) {
            assertNull(connectivity.getNetworkCapabilities(fixture.network));
            NetworkCapabilities mobile = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR);
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, mobile));
            @SuppressWarnings("unchecked")
            Map<Network, Integer> networks = (Map<Network, Integer>) field(fixture.callback, "networks");
            assertEquals(Integer.valueOf(NetworkChecker.networkToId(mobile)), networks.get(fixture.network));
            // Link callbacks with a failed platform lookup must retain the known transport.
            fixture.deliver(properties());
            assertEquals(Integer.valueOf(NetworkChecker.networkToId(mobile)), networks.get(fixture.network));
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertTrue(networks.isEmpty());
            assertFalse(fixture.networkAvailable);
            int changes = fixture.networkChanges;
            int commands = fixture.commands.size();
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertEquals(changes, fixture.networkChanges);
            assertEquals(commands, fixture.commands.size());
        }
    }

    @Test public void firstEmptyLegacyCallbackStillReloadsOnce() throws Exception {
        for (boolean legacy : new boolean[]{true, false}) {
            try (Fixture fixture = new Fixture(legacy, null)) {
                fixture.deliver(emptyProperties());
                fixture.deliver(emptyProperties());
                // First discovery changes the DNS baseline from null to an empty list in both modes.
                fixture.assertReloads(1);
            }
        }
    }

    @Test public void legacyAddressChangesUseAnIndependentSnapshot() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            LinkProperties properties = properties();
            fixture.deliver(properties);
            setLinkAddresses(properties, Collections.singletonList(address("192.0.2.11/24")));
            fixture.deliver(properties);
            fixture.deliver(properties);
            fixture.assertReloads(2);
        }
    }

    @Test public void legacyRoutesInterfaceAndMtuChangesReload() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            LinkProperties properties = properties();
            fixture.deliver(properties);
            addRoute(properties, route("2001:db8:1::/64", null));
            fixture.deliver(properties);
            setMtu(properties, 1400);
            fixture.deliver(properties);
            setInterfaceName(properties, "test1");
            fixture.deliver(properties);
            fixture.deliver(properties);
            fixture.assertReloads(4);
        }
    }

    @Test public void legacyAddressPrefixChangeReloads() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            LinkProperties properties = properties();
            fixture.deliver(properties);
            setLinkAddresses(properties, Arrays.asList(
                    address("192.0.2.10/25"), address("2001:db8::10/64")));
            fixture.deliver(properties);
            fixture.deliver(properties);
            fixture.assertReloads(2);
        }
    }

    @Test public void dnsAndNat64ChangesStillReloadInBothModes() throws Exception {
        for (boolean legacy : new boolean[]{true, false}) {
            try (Fixture fixture = new Fixture(legacy, null)) {
                LinkProperties properties = properties();
                fixture.deliver(properties);
                LinkProperties changed = properties();
                setDnsServers(changed, Collections.singletonList(InetAddress.getByName("192.0.2.54")));
                fixture.deliver(changed);
                @SuppressWarnings("unchecked")
                Map<Integer, String> prefixes = (Map<Integer, String>) field(fixture.callback, "networkToNat64");
                // Model the previously observed prefix disappearing, including the pre-API-30 parser path.
                fixture.run(() -> prefixes.put(NetworkChecker.networkToId(null, fixture.network), "64:ff9b::/96"));
                fixture.deliver(changed);
                fixture.deliver(changed);
                fixture.assertReloads(3);
            }
        }
    }

    @Test public void inactiveLegacyNetworkDoesNotReload() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(connectivity);
        try (Fixture fixture = new Fixture(true, connectivity)) {
            Field active = fixture.callback.getClass().getDeclaredField("activeNetwork");
            active.setAccessible(true);
            active.setInt(fixture.callback, -1);
            @SuppressWarnings("unchecked") Map<Network, Integer> networks =
                    (Map<Network, Integer>) field(fixture.callback, "networks");
            fixture.run(() -> networks.put(network(60001), -1));
            fixture.deliver(properties());
            LinkProperties changed = properties();
            setMtu(changed, 1400);
            fixture.deliver(changed);
            fixture.assertReloads(0);
        }
    }

    @Test public void availabilityBeforeActivationKeepsResolverRecoveryPending() throws Exception {
        checkAvailabilityBeforeActivation(true);
    }

    @Test public void linkCallbackAfterActivationKeepsResolverRecoveryPending() throws Exception {
        checkAvailabilityBeforeActivation(false);
    }

    private void checkAvailabilityBeforeActivation(boolean capabilitiesFirst) throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(connectivity);
        try (Fixture fixture = new Fixture(true, connectivity)) {
            fixture.seedPrefix("64:ff9b::/96");
            Network previous = network(60001);
            LinkProperties previousLinks = properties();
            setDnsServers(previousLinks, Collections.singletonList(InetAddress.getByName("192.0.2.54")));
            setField(fixture.callback, "lastRecoveredNetwork", previous);
            setField(fixture.callback, "lastRecoveredLinks", previousLinks);
            NetworkCapabilities capabilities = capabilities();
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.deliver(properties());
            int beforeActivation = fixture.commands.size();
            // Discard the unrelated startup timer so only recovery after activation is observed.
            fixture.run(() -> {
                fixture.handler.removeCallbacksAndMessages(null);
                fixture.scheduledWork.clear();
            });
            setField(fixture.callback, "restartTask", null);
            setField(fixture.callback, "dnsChanged", false);
            fixture.makeNetworkActive();
            if (capabilitiesFirst) {
                fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            } else {
                fixture.deliver(properties());
            }
            fixture.assertReloads(beforeActivation + 1);
            fixture.deliver(properties());
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.assertReloads(beforeActivation + 1);
            fixture.executePending();
            assertFalse(fixture.preferences.getBoolean(DNSCRYPT_DNS64, true));
            assertEquals(Collections.singletonList("#prefix = ['64:ff9b::/96']"),
                    FileManager.readTextFileSynchronous(fixture.context, fixture.config.getAbsolutePath()));
            assertEquals(fixture.network, field(fixture.callback, "lastRecoveredNetwork"));
        }
    }

    @Test public void lossClearsSnapshotAndReconnectStillReloads() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.deliver(properties());
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            assertTrue(((Map<?, ?>) field(fixture.callback, "legacyLinks")).isEmpty());
            assertNull(field(fixture.callback, "lastRecoveredNetwork"));
            assertNull(field(fixture.callback, "lastRecoveredLinks"));
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            fixture.deliver(properties());
            fixture.deliver(properties());
            fixture.assertReloads(4); // First link, lost, available, first link after reconnect.
        }
    }

    @Test public void snapshotsBelongToActualNetworks() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            Network other = network(60001);
            LinkProperties changed = properties();
            setMtu(changed, 1400);
            fixture.deliver(properties());
            fixture.run(() -> fixture.callback.onLinkPropertiesChanged(other, changed));
            fixture.deliver(properties());
            fixture.assertReloads(3); // Each callback selects its network when no manager is supplied.
            assertEquals(2, ((Map<?, ?>) field(fixture.callback, "legacyLinks")).size());
        }
    }

    @Test public void knownNetworkHandoverReloadsWithUnchangedLinks() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            Network other = network(60001);
            LinkProperties properties = properties();
            fixture.deliver(properties);
            fixture.run(() -> fixture.callback.onLinkPropertiesChanged(other, properties));
            fixture.assertReloads(2);
            // Both networks already have snapshots. No available/lost event accompanies the switch.
            fixture.deliver(properties);
            fixture.deliver(properties);
            fixture.assertReloads(3);
        }
    }

    @Test public void capabilitiesHandoverReloadsOnceWithoutValidationChange() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            Network other = network(60001);
            LinkProperties properties = properties();
            NetworkCapabilities capabilities = capabilities();
            fixture.deliver(properties);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.run(() -> fixture.callback.onLinkPropertiesChanged(other, properties));
            fixture.assertReloads(2);
            // Selection can change in capabilities before the unchanged link callback arrives.
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.assertReloads(3);
            fixture.deliver(properties);
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, capabilities));
            fixture.assertReloads(3);
        }
    }

    @Test public void capabilitiesHandoverReconcilesCachedNat64Removal() throws Exception {
        checkCachedResolverHandover(true, true);
    }

    @Test public void capabilitiesHandoverReconcilesCachedDnsChange() throws Exception {
        checkCachedResolverHandover(false, true);
    }

    @Test public void linkHandoverReconcilesCachedDnsChange() throws Exception {
        checkCachedResolverHandover(false, false);
    }

    private void checkCachedResolverHandover(boolean nat64, boolean capabilitiesFirst) throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            Network other = network(60001);
            fixture.deliver(properties());
            // Establish the old network with its startup reconciliation already completed.
            fixture.run(() -> {
                fixture.handler.removeCallbacksAndMessages(null);
                fixture.scheduledWork.clear();
            });
            setField(fixture.callback, "restartTask", null);
            setField(fixture.callback, "dnsChanged", false);
            LinkProperties cached = properties();
            if (!nat64) setDnsServers(cached, Collections.singletonList(InetAddress.getByName("192.0.2.54")));
            @SuppressWarnings("unchecked") Map<Network, LinkProperties> links =
                    (Map<Network, LinkProperties>) field(fixture.callback, "legacyLinks");
            @SuppressWarnings("unchecked") Map<Integer, String> prefixes =
                    (Map<Integer, String>) field(fixture.callback, "networkToNat64");
            @SuppressWarnings("unchecked") Map<Integer, List<InetAddress>> dns =
                    (Map<Integer, List<InetAddress>>) field(fixture.callback, "networkToDns");
            fixture.run(() -> {
                // The other network's properties were learned earlier while it was inactive.
                links.put(other, cached);
                // Inactive cache updates must not overwrite the previously applied DNS baseline.
                if (!nat64) links.put(fixture.network, cached);
                int id = NetworkChecker.networkToId(null, other);
                prefixes.put(id, "");
                dns.put(id, cached.getDnsServers());
                fixture.preferences.edit().putBoolean(DNSCRYPT_DNS64, nat64)
                        .putString(DNSCRYPT_DNS64_PREFIX, "64:ff9b::/96").apply();
                if (capabilitiesFirst) {
                    fixture.callback.onCapabilitiesChanged(other, capabilities());
                } else {
                    fixture.callback.onLinkPropertiesChanged(other, cached);
                }
            });
            fixture.assertReloads(2);
            assertEquals("Handover must schedule DNSCrypt reconciliation", 1, fixture.scheduledWork.size());
            fixture.run(() -> fixture.callback.onLinkPropertiesChanged(other, cached));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(other, capabilities()));
            fixture.assertReloads(2);
            assertEquals("Duplicate callbacks must not schedule another reconciliation", 1, fixture.scheduledWork.size());
        }
    }

    @Test public void availabilityAndValidationKeepTheirRecoveryReloads() throws Exception {
        try (Fixture fixture = new Fixture(true, null)) {
            fixture.run(() -> fixture.callback.onAvailable(fixture.network));
            NetworkCapabilities validated;
            Parcel parcel = Parcel.obtain();
            try {
                capabilities().writeToParcel(parcel, 0);
                // The capability mask is the first parcel field on API 23+; its SDK setter is hidden.
                parcel.setDataPosition(0);
                long capabilities = parcel.readLong();
                parcel.setDataPosition(0);
                parcel.writeLong(capabilities | (1L << NetworkCapabilities.NET_CAPABILITY_VALIDATED));
                parcel.setDataPosition(0);
                validated = NetworkCapabilities.CREATOR.createFromParcel(parcel);
            } finally {
                parcel.recycle();
            }
            assertTrue(validated.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, validated));
            fixture.run(() -> fixture.callback.onCapabilitiesChanged(fixture.network, validated));
            fixture.run(() -> fixture.callback.onLost(fixture.network));
            fixture.assertReloads(3);
        }
    }

    @Test public void modernAddressChangesKeepExistingBehaviorAndNoSnapshots() throws Exception {
        try (Fixture fixture = new Fixture(false, null)) {
            fixture.deliver(properties());
            LinkProperties changed = properties();
            setLinkAddresses(changed, Collections.singletonList(address("192.0.2.11/24")));
            fixture.deliver(changed);
            fixture.deliver(changed);
            fixture.assertReloads(1);
            assertTrue(((Map<?, ?>) field(fixture.callback, "legacyLinks")).isEmpty());
            assertNull(field(fixture.callback, "lastRecoveredNetwork"));
            assertNull(field(fixture.callback, "lastRecoveredLinks"));
        }
    }
}
