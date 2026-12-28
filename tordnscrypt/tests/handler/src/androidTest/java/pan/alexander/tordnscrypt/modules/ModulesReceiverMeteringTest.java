package pan.alexander.tordnscrypt.modules;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker;

@RunWith(AndroidJUnit4.class)
public final class ModulesReceiverMeteringTest {
    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final OperationMode savedMode = status.getMode();
        final boolean savedMetered = status.isNetworkMetered();
        final ModulesReceiver receiver = new ModulesReceiver(null, null, null, null, null, null, null, null, null, null, null);
        final ConnectivityManager.NetworkCallback callback;
        boolean listening;

        Fixture() throws Exception {
            this(InstrumentationRegistry.getInstrumentation().getTargetContext());
        }

        Fixture(Context context) throws Exception {
            status.setMode(ROOT_MODE);
            field("context").set(receiver, context);
            callback = (ConnectivityManager.NetworkCallback) invoke("createDefaultMeteringCallback");
            field("defaultMeteringCallback").set(receiver, callback);
        }

        Field field(String name) throws Exception {
            Field field = ModulesReceiver.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }

        Object invoke(String name) throws Exception {
            Method method = ModulesReceiver.class.getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(receiver);
        }

        void listen() throws Exception {
            field("defaultMeteringCallback").set(receiver, null);
            listening = true;
            invoke("listenDefaultNetworkMetering");
        }

        @Override public void close() throws Exception {
            if (listening) {
                invoke("unlistenDefaultNetworkMetering");
            } else {
                field("defaultMeteringCallback").set(receiver, null);
            }
            status.setMode(savedMode);
            status.setNetworkMetered(savedMetered);
        }
    }

    private static final class DefaultNetworkObservation implements AutoCloseable {
        private final ConnectivityManager manager;
        private final ConnectivityManager.NetworkCallback callback;
        private volatile Network network;
        private volatile NetworkCapabilities capabilities;

        DefaultNetworkObservation(ConnectivityManager manager) {
            this.manager = manager;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                callback = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network available) {
                        capabilities = null;
                        network = available;
                    }

                    @Override public void onCapabilitiesChanged(Network changed, NetworkCapabilities updated) {
                        if (changed.equals(network)) {
                            capabilities = updated;
                        }
                    }

                    @Override public void onLost(Network lost) {
                        if (lost.equals(network)) {
                            capabilities = null;
                            network = null;
                        }
                    }
                };
                manager.registerDefaultNetworkCallback(callback);
            } else {
                callback = null;
            }
        }

        NetworkCapabilities getCapabilities() {
            return callback != null ? capabilities
                    : manager.getNetworkCapabilities(manager.getActiveNetwork());
        }

        boolean hasNetwork() {
            return callback != null ? network != null : manager.getActiveNetwork() != null;
        }

        boolean isMetered(NetworkCapabilities observedCapabilities) {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                    ? manager.isActiveNetworkMetered()
                    : !observedCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        }

        @Override public void close() {
            if (callback != null) {
                manager.unregisterNetworkCallback(callback);
            }
        }
    }

    private static Network network(int id) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeInt(id);
            parcel.writeInt(0);
            parcel.setDataPosition(0);
            return Network.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    @SuppressWarnings("deprecation")
    private static NetworkCapabilities capabilities(int transport, boolean metered) {
        NetworkRequest.Builder builder = new NetworkRequest.Builder().addTransportType(transport);
        if (transport == NetworkCapabilities.TRANSPORT_VPN) {
            builder.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
        }
        if (metered) {
            builder.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } else {
            builder.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        }
        Parcel parcel = Parcel.obtain();
        try {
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

    @Test public void rootUsesDefaultVpnAndTracksItsMeteringChanges() throws Exception {
        try (Fixture f = new Fixture()) {
            Network vpn = network(61001);
            f.callback.onAvailable(vpn);
            f.callback.onCapabilitiesChanged(vpn, capabilities(NetworkCapabilities.TRANSPORT_VPN, true));
            assertTrue(f.status.isNetworkMetered());
            f.callback.onCapabilitiesChanged(network(61002), capabilities(NetworkCapabilities.TRANSPORT_WIFI, false));
            assertTrue(f.status.isNetworkMetered());
            f.callback.onCapabilitiesChanged(vpn, capabilities(NetworkCapabilities.TRANSPORT_VPN, false));
            assertFalse(f.status.isNetworkMetered());
            f.callback.onCapabilitiesChanged(vpn, capabilities(NetworkCapabilities.TRANSPORT_VPN, true));
            assertTrue(f.status.isNetworkMetered());
        }
    }

    @Test public void excludedVpnDoesNotOverrideAppsPhysicalDefault() throws Exception {
        try (Fixture f = new Fixture()) {
            Network wifi = network(61002);
            f.callback.onAvailable(wifi);
            f.callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI, false));
            f.callback.onCapabilitiesChanged(network(61001), capabilities(NetworkCapabilities.TRANSPORT_VPN, true));
            assertFalse(f.status.isNetworkMetered());
        }
    }

    @Test public void defaultHandoverInvalidatesOldStateAndIgnoresLateOldEvents() throws Exception {
        try (Fixture f = new Fixture()) {
            Network wifi = network(61002);
            Network vpn = network(61001);
            f.callback.onAvailable(wifi);
            f.callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI, false));
            assertFalse(f.status.isNetworkMetered());
            f.callback.onAvailable(vpn);
            assertTrue(f.status.isNetworkMetered());
            f.callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI, false));
            assertTrue(f.status.isNetworkMetered());
            f.callback.onCapabilitiesChanged(vpn, capabilities(NetworkCapabilities.TRANSPORT_VPN, false));
            f.callback.onLost(wifi);
            assertFalse(f.status.isNetworkMetered());
            f.callback.onLost(vpn);
            assertTrue(f.status.isNetworkMetered());
        }
    }

    @Test public void replacedCallbacksCannotOverwriteCurrentMetering() throws Exception {
        try (Fixture f = new Fixture()) {
            ConnectivityManager.NetworkCallback replacement =
                    (ConnectivityManager.NetworkCallback) f.invoke("createDefaultMeteringCallback");
            f.field("defaultMeteringCallback").set(f.receiver, replacement);
            Network wifi = network(61002);
            replacement.onAvailable(wifi);
            replacement.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI, false));
            f.callback.onAvailable(network(61001));
            f.callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI, true));
            f.callback.onLost(wifi);
            assertFalse(f.status.isNetworkMetered());
        }
    }

    @Test public void rootDefaultCallbackCannotOverrideVpnMode() throws Exception {
        try (Fixture f = new Fixture()) {
            f.status.setMode(VPN_MODE);
            f.status.setNetworkMetered(false);
            f.callback.onAvailable(network(61001));
            f.callback.onCapabilitiesChanged(network(61001), capabilities(NetworkCapabilities.TRANSPORT_VPN, true));
            assertFalse(f.status.isNetworkMetered());
        }
    }

    @Test public void realDefaultCallbackRegistrationIsReleased() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
        try (Fixture f = new Fixture()) {
            f.listen();
            ConnectivityManager.NetworkCallback registered =
                    (ConnectivityManager.NetworkCallback) f.field("defaultMeteringCallback").get(f.receiver);
            assertNotNull(registered);
            assertNull(f.field("defaultMeteringReceiver").get(f.receiver));
            f.invoke("unlistenDefaultNetworkMetering");
            assertNull(f.field("defaultMeteringCallback").get(f.receiver));
            assertTrue(f.status.isNetworkMetered());
            registered.onAvailable(network(61002));
            registered.onCapabilitiesChanged(network(61002), capabilities(NetworkCapabilities.TRANSPORT_WIFI, false));
            assertTrue(f.status.isNetworkMetered());
        }
    }

    @Test public void broadcastFallbackRegistrationIsReleasedAndLateEventsAreIgnored() throws Exception {
        int[] registrations = {0};
        int[] removals = {0};
        Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            @Override public Object getSystemService(String name) {
                return Context.CONNECTIVITY_SERVICE.equals(name) ? null : super.getSystemService(name);
            }
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
                assertTrue(filter.hasAction(ConnectivityManager.CONNECTIVITY_ACTION));
                registrations[0]++;
                return null;
            }
            @Override public void unregisterReceiver(BroadcastReceiver receiver) {
                removals[0]++;
            }
        };
        try (Fixture f = new Fixture(context)) {
            f.listen();
            BroadcastReceiver registered = (BroadcastReceiver) f.field("defaultMeteringReceiver").get(f.receiver);
            assertNotNull(registered);
            registered.onReceive(context, new Intent(ConnectivityManager.CONNECTIVITY_ACTION));
            assertTrue(f.status.isNetworkMetered());
            f.invoke("unlistenDefaultNetworkMetering");
            assertNull(f.field("defaultMeteringReceiver").get(f.receiver));
            f.status.setNetworkMetered(false);
            registered.onReceive(context, new Intent(ConnectivityManager.CONNECTIVITY_ACTION));
            assertFalse(f.status.isNetworkMetered());
        }
        assertEquals(1, registrations[0]);
        assertEquals(1, removals[0]);
    }

    @Test public void legacyBroadcastInitializesFromRealDefaultNetworkAndCanReregister() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.O);
        CountDownLatch[] initialBroadcast = {new CountDownLatch(1)};
        Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            private BroadcastReceiver registered;

            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
                assertEquals(1, filter.countActions());
                assertTrue(filter.hasAction(ConnectivityManager.CONNECTIVITY_ACTION));
                registered = new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        receiver.onReceive(context, intent);
                        initialBroadcast[0].countDown();
                    }
                };
                return super.registerReceiver(registered,
                        new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
            }

            @Override public void unregisterReceiver(BroadcastReceiver receiver) {
                super.unregisterReceiver(registered);
            }
        };
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Assume.assumeTrue(manager != null && manager.getActiveNetwork() != null);
        try (Fixture f = new Fixture(context)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                initialBroadcast[0] = new CountDownLatch(1);
                boolean expectedMetered = manager.isActiveNetworkMetered();
                f.listen();
                assertTrue("Initial connectivity broadcast was not delivered",
                        initialBroadcast[0].await(5, TimeUnit.SECONDS));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertNull(f.field("defaultMeteringCallback").get(f.receiver));
                assertNotNull(f.field("defaultMeteringReceiver").get(f.receiver));
                assertEquals(expectedMetered, f.status.isNetworkMetered());
                f.invoke("unlistenDefaultNetworkMetering");
                assertNull(f.field("defaultMeteringReceiver").get(f.receiver));
                assertTrue(f.status.isNetworkMetered());
            }
        }
    }

    @Test public void legacyVpnWithoutUnmeteredCapabilityUsesPlatformMetering() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.O);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        Assume.assumeNotNull(manager);
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(manager.getActiveNetwork());
        Assume.assumeNotNull(capabilities);
        Assume.assumeTrue(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
        Assume.assumeFalse(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        Assume.assumeFalse(manager.isActiveNetworkMetered());
        try (Fixture f = new Fixture(context)) {
            assertFalse("Legacy VPN capabilities must not override platform metering",
                    NetworkChecker.isMeteredNetwork(context));
        }
    }

    @Test public void liveWifiCellularHandoverUpdatesMetering() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments()
                .getString("liveMeteringHandover")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(manager);
        try (Fixture f = new Fixture(context);
             DefaultNetworkObservation observation = new DefaultNetworkObservation(manager)) {
            f.listen();
            awaitDefaultMetering(f, observation, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportHandoverStage("wifi_ready");
            awaitDefaultMetering(f, observation, NetworkCapabilities.TRANSPORT_CELLULAR, true);
            reportHandoverStage("cellular_ready");
            awaitDefaultMetering(f, observation, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportHandoverStage("wifi_restored");
        }
    }

    @Test public void liveNetworkLossAndRecoveryUpdatesMetering() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments()
                .getString("liveMeteringNetworkLoss")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(manager);
        try (Fixture f = new Fixture(context);
             DefaultNetworkObservation observation = new DefaultNetworkObservation(manager)) {
            f.listen();
            awaitDefaultMetering(f, observation, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportHandoverStage("wifi_ready");
            long deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(3);
            while (observation.hasNetwork() || !f.status.isNetworkMetered()) {
                assertTrue("Network loss with conservative cached metering was not observed",
                        SystemClock.elapsedRealtime() < deadline);
                Thread.sleep(100);
            }
            reportHandoverStage("network_lost");
            awaitDefaultMetering(f, observation, NetworkCapabilities.TRANSPORT_WIFI, false);
            reportHandoverStage("wifi_restored");
        }
    }

    @Test public void liveDefaultNetworkFollowsVpnInclusion() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments()
                .getString("liveVpnInclusion")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        assertNotNull(manager);
        try (Fixture f = new Fixture(context);
             DefaultNetworkObservation observation = new DefaultNetworkObservation(manager)) {
            f.listen();
            reportVpnSelection("vpn_included", observation, awaitVpnSelection(f, observation, true));
            reportVpnSelection("vpn_excluded", observation, awaitVpnSelection(f, observation, false));
            reportVpnSelection("vpn_included_again", observation, awaitVpnSelection(f, observation, true));
        }
    }

    private static NetworkCapabilities awaitVpnSelection(Fixture fixture,
            DefaultNetworkObservation observation, boolean included) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(3);
        NetworkCapabilities capabilities = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            capabilities = observation.getCapabilities();
            boolean expectedNetwork = capabilities != null && (included
                    ? capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    : capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN));
            if (expectedNetwork && fixture.status.isNetworkMetered()
                    == observation.isMetered(capabilities)) {
                return capabilities;
            }
            Thread.sleep(100);
        }
        fail("VPN inclusion=" + included + " did not reach matching cached metering; capabilities="
                + capabilities + ", cached=" + fixture.status.isNetworkMetered());
        return null;
    }

    private static void reportVpnSelection(String stage, DefaultNetworkObservation observation,
                                           NetworkCapabilities capabilities) {
        Bundle status = new Bundle();
        status.putString("vpn_inclusion_stage", stage);
        status.putBoolean("metered", observation.isMetered(capabilities));
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private static void awaitDefaultMetering(Fixture fixture, DefaultNetworkObservation observation,
                                            int transport, boolean metered) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(3);
        NetworkCapabilities capabilities = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            capabilities = observation.getCapabilities();
            if (capabilities != null && capabilities.hasTransport(transport)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != metered
                    && fixture.status.isNetworkMetered() == metered) {
                return;
            }
            Thread.sleep(100);
        }
        fail("Default transport " + transport + " with metered=" + metered
                + " was not observed; capabilities=" + capabilities
                + ", cached metered=" + fixture.status.isNetworkMetered());
    }

    private static void reportHandoverStage(String stage) {
        Bundle status = new Bundle();
        status.putString("metering_stage", stage);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }
}
