package pan.alexander.tordnscrypt.iptables;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingInteractor;
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingRepository;
import pan.alexander.tordnscrypt.domain.internet_sharing.TetheringState;
import pan.alexander.tordnscrypt.data.internet_sharing.InternetSharingRepositoryImpl;
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalIpv4Interface;
import pan.alexander.tordnscrypt.utils.ap.AndroidInternetSharingDataSource;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*;

/** Exercises discovery through the domain boundary and root command generator, without executing rules. */
@RunWith(AndroidJUnit4.class)
public final class TetheringDiscoveryTest {
    private static InternetSharingInteractor interactor(AndroidInternetSharingDataSource source) {
        return new InternetSharingInteractor(new InternetSharingRepositoryImpl(source, () -> false));
    }

    private interface StateTransform {
        TetheringState apply(TetheringState state);
    }

    private static InternetSharingInteractor overrideState(InternetSharingInteractor actual,
                                                          StateTransform transform) {
        InternetSharingRepository repository = (InternetSharingRepository) Proxy.newProxyInstance(
                InternetSharingRepository.class.getClassLoader(), new Class<?>[]{InternetSharingRepository.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getTetheringState")) return transform.apply(actual.getTetheringState());
                    throw new AssertionError(method.getName());
                });
        return new InternetSharingInteractor(repository);
    }

    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final OperationMode savedMode = status.getMode();
        final ModuleState savedTor = status.getTorState();
        final ModuleState savedI2p = status.getItpdState();
        final boolean savedRoot = status.isUseModulesWithRoot();
        final Map<Field, Object> savedStatics = new HashMap<>();
        final Map<Field, Object> savedRootState = new HashMap<>();
        final Map<String, Boolean> flags = new HashMap<>();
        final Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences prefs = base.getSharedPreferences("tethering-discovery-test", Context.MODE_PRIVATE);
        final LocalIpv4Interface address;
        boolean hotspotOn = true;
        final Context context = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
                assertNull("Snapshot discovery must not register a persistent receiver", receiver);
                if (filter.hasAction("android.net.wifi.WIFI_AP_STATE_CHANGED")) {
                    return new Intent("android.net.wifi.WIFI_AP_STATE_CHANGED")
                            .putExtra("wifi_state", hotspotOn ? 13 : 11)
                            .putExtra("android.net.wifi.extra.WIFI_AP_INTERFACE_NAME", address.getName());
                }
                return new Intent("android.net.conn.TETHER_STATE_CHANGED")
                        .putExtra("tetherArray", hotspotOn ? new String[]{address.getName()} : new String[0]);
            }
        };
        final Tethering tethering;
        final AndroidInternetSharingDataSource source = new AndroidInternetSharingDataSource(context);

        Fixture() throws Exception {
            address = physicalAddress();
            assumeNotNull(address);
            for (Class<?> type : new Class<?>[]{Tethering.class, AndroidInternetSharingDataSource.class}) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers())) {
                        field.setAccessible(true);
                        savedStatics.put(field, field.get(null));
                    }
                }
            }
            for (String name : new String[]{"rootAvailable", "fixTTL"}) {
                Field field = ModulesStatus.class.getDeclaredField(name);
                field.setAccessible(true);
                savedRootState.put(field, field.get(status));
                if (name.equals("rootAvailable")) field.set(status, true);
            }
            tethering = new Tethering(context);
            PreferenceRepository repository = (PreferenceRepository) Proxy.newProxyInstance(
                    PreferenceRepository.class.getClassLoader(), new Class<?>[]{PreferenceRepository.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getBoolPreference": return Boolean.TRUE.equals(flags.get(args[0]));
                            case "setBoolPreference": flags.put((String) args[0], (Boolean) args[1]); return null;
                            case "getStringSetPreference": return new HashSet<String>();
                            default: throw new AssertionError(method.getName());
                        }
                    });
            tethering.preferenceRepository = () -> repository;
            tethering.defaultSharedPreferences = () -> prefs;
            source.resetTetherInterfaceNames();
            // A physical interface borrowed as the simulated hotspot cannot also be Ethernet.
            tethering.internetSharingInteractor = overrideState(interactor(source), state -> {
                boolean ethernetIsHotspot = address.getName().equals(state.getEthernetInterfaceName());
                return new TetheringState(state.getHotspot(), state.getUsbTetherOn(),
                            state.getEthernetOn() && !ethernetIsHotspot,
                            state.getWifiAPAddressesRange(), state.getUsbModemAddressesRange(),
                            state.getVpnInterfaceName(), state.getWifiAPInterfaceName(),
                            state.getUsbModemInterfaceName(),
                            ethernetIsHotspot ? "unused_ethernet" : state.getEthernetInterfaceName());
            });
            status.setMode(OperationMode.ROOT_MODE);
            status.setTorState(ModuleState.RUNNING);
            status.setItpdState(ModuleState.RUNNING);
            status.setUseModulesWithRoot(false);
            status.setFixTTL(false);
            prefs.edit().clear().putBoolean(TOR_TETHERING, true).putBoolean(ITPD_TETHERING, true)
                    .putBoolean("pref_common_tor_route_all", true).putBoolean(BYPASS_LAN, false).commit();
        }

        @Override public void close() throws Exception {
            status.setMode(savedMode);
            status.setTorState(savedTor);
            status.setItpdState(savedI2p);
            status.setUseModulesWithRoot(savedRoot);
            for (Map.Entry<Field, Object> entry : savedRootState.entrySet()) entry.getKey().set(status, entry.getValue());
            for (Map.Entry<Field, Object> entry : savedStatics.entrySet()) entry.getKey().set(null, entry.getValue());
            source.resetTetherInterfaceNames();
            prefs.edit().clear().commit();
        }
    }

    private static LocalIpv4Interface physicalAddress() throws Exception {
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback() || network.isPointToPoint()) continue;
            for (InterfaceAddress address : network.getInterfaceAddresses()) {
                if (address.getAddress() instanceof Inet4Address) {
                    return new LocalIpv4Interface(network.getName(), address.getAddress().getHostAddress(),
                            address.getNetworkPrefixLength());
                }
            }
        }
        return null;
    }

    @Test public void rootTorAndI2pRulesUseDiscoveredInterfaceAndSubnet() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            String input = " -i " + fixture.address.getName();
            assertTrue(Tethering.apIsOn);
            assertEquals(fixture.address.getSubnet(), Tethering.wifiAPAddressesRange);
            assertTrue(commands.contains(input + " -d " + fixture.address.getSubnet() + " -j ACCEPT"));
            assertTrue(commands.contains(input + " -p tcp -j REDIRECT --to-ports "
                    + fixture.tethering.pathVarsLazy.get().getTorTransPort()));
            assertTrue(commands.contains(input + " -p tcp -d 10.191.0.1 -j REDIRECT --to-ports "
                    + fixture.tethering.pathVarsLazy.get().getITPDHttpProxyPort()));
            assertTrue(commands.contains("--dport 67 -j ACCEPT"));
            assertTrue(commands.contains("--dport 53 -j ACCEPT"));
        }
    }

    @Test public void ttlRoutingUsesDiscoveredSubnetAndVpnInterface() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.status.setFixTTL(true);
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertTrue(commands.contains("ip rule add from " + fixture.address.getSubnet() + " lookup 63"));
            assertTrue(commands.contains("ip route add " + fixture.address.getSubnet() + " dev "
                    + fixture.address.getName() + " scope link table 63"));
            assertTrue(commands.contains("ip route add default dev " + Tethering.vpnInterfaceName
                    + " scope link table 63"));
        }
    }

    @Test public void activeDeviceHotspotReachesRootRuleGenerator() throws Exception {
        String expectedAddress = InstrumentationRegistry.getArguments().getString("expectedHotspotAddress");
        assumeNotNull(expectedAddress);
        try (Fixture fixture = new Fixture()) {
            InternetSharingInteractor checker = interactor(new AndroidInternetSharingDataSource(fixture.base));
            fixture.tethering.internetSharingInteractor = checker;
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertTrue("The active device hotspot was not detected", checker.getTetheringState().getHotspot() != null);
            assertEquals(expectedAddress, checker.getTetheringState().getHotspot().getAddress());
            assertTrue(commands.contains(" -i " + checker.getTetheringState().getWifiAPInterfaceName() + " -d "
                    + checker.getTetheringState().getWifiAPAddressesRange() + " -j ACCEPT"));
        }
    }

    @Test public void usbRulesSurviveHotspotChanges() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.status.setFixTTL(true);
            fixture.tethering.internetSharingInteractor = overrideState(interactor(new AndroidInternetSharingDataSource(fixture.context)), state ->
                    new TetheringState(state.getHotspot(), true, state.getEthernetOn(),
                            state.getWifiAPAddressesRange(), "172.20.42.0/24", state.getVpnInterfaceName(),
                            state.getWifiAPInterfaceName(), "rndis9", state.getEthernetInterfaceName()));
            for (boolean hotspotOn : new boolean[]{true, false}) {
                fixture.hotspotOn = hotspotOn;
                String commands = String.join("\n", fixture.tethering.activateTethering(false));
                assertEquals(hotspotOn, Tethering.apIsOn);
                assertTrue(Tethering.usbTetherOn);
                assertTrue(commands.contains(" -i rndis9 -d 172.20.42.0/24 -j ACCEPT"));
                assertTrue(commands.contains(" -i rndis9 -p tcp -j REDIRECT --to-ports "
                        + fixture.tethering.pathVarsLazy.get().getTorTransPort()));
                assertTrue(commands.contains(" -i rndis9 -p tcp -d 10.191.0.1 -j REDIRECT --to-ports "
                        + fixture.tethering.pathVarsLazy.get().getITPDHttpProxyPort()));
                assertTrue(commands.contains("ip rule add from 172.20.42.0/24 lookup 62"));
                assertTrue(commands.contains("ip route add 172.20.42.0/24 dev rndis9 scope link table 62"));
            }
        }
    }

    @Test public void ethernetRulesSurviveHotspotShutdown() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String ethernet = fixture.address.getName().equals("eth9") ? "eth8" : "eth9";
            fixture.tethering.internetSharingInteractor = overrideState(interactor(fixture.source), state ->
                    new TetheringState(state.getHotspot(), false, true,
                            state.getWifiAPAddressesRange(), state.getUsbModemAddressesRange(),
                            state.getVpnInterfaceName(), state.getWifiAPInterfaceName(),
                            state.getUsbModemInterfaceName(), ethernet));
            fixture.status.setFixTTL(true);
            for (boolean hotspotOn : new boolean[]{true, false}) {
                fixture.hotspotOn = hotspotOn;
                String commands = String.join("\n", fixture.tethering.activateTethering(false));
                assertEquals(hotspotOn, Tethering.apIsOn);
                assertTrue(Tethering.ethernetOn);
                assertTrue(commands.contains(" -i " + ethernet + " -p tcp -j REDIRECT --to-ports "
                        + fixture.tethering.pathVarsLazy.get().getTorTransPort()));
                assertTrue(commands.contains(" -i " + ethernet + " -p tcp -d 10.191.0.1 -j REDIRECT --to-ports "
                        + fixture.tethering.pathVarsLazy.get().getITPDHttpProxyPort()));
                assertEquals(hotspotOn, commands.contains(" -i " + fixture.address.getName() + " "));
                assertEquals(hotspotOn, commands.contains("scope link table 63"));
                assertTrue(commands.contains(fixture.tethering.getClearHotspotTtlRules()));
            }
        }
    }

    @Test public void activeDeviceUsbReachesRootRulesAndExplicitStopRemovesThem() throws Exception {
        String expectedInterface = InstrumentationRegistry.getArguments().getString("expectedUsbInterface");
        String expectedAddress = InstrumentationRegistry.getArguments().getString("expectedUsbAddress");
        assumeNotNull(expectedInterface, expectedAddress);
        try (Fixture fixture = new Fixture()) {
            InternetSharingInteractor checker = interactor(new AndroidInternetSharingDataSource(fixture.base));
            checker.setTetherInterfaceNames(Collections.singletonList(expectedInterface));
            fixture.tethering.internetSharingInteractor = checker;
            fixture.status.setFixTTL(true);
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertTrue("The active device USB tether was not detected", checker.getTetheringState().getUsbTetherOn());
            assertEquals(expectedInterface, checker.getTetheringState().getUsbModemInterfaceName());
            assertTrue(Collections.list(NetworkInterface.getByName(expectedInterface).getInetAddresses())
                    .stream().anyMatch(address -> expectedAddress.equals(address.getHostAddress())));
            assertTrue(commands.contains(" -i " + expectedInterface + " -d "
                    + checker.getTetheringState().getUsbModemAddressesRange() + " -j ACCEPT"));
            assertTrue(commands.contains("ip route add " + checker.getTetheringState().getUsbModemAddressesRange()
                    + " dev " + expectedInterface + " scope link table 62"));
            checker.setTetherInterfaceNames(Collections.emptyList());
            commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertFalse("Explicit USB stop must override the still-present interface", checker.getTetheringState().getUsbTetherOn());
            assertFalse(commands.contains(" -i " + expectedInterface + " "));
            assertFalse(commands.contains("table 62"));
        }
    }

    @Test public void stoppedHotspotCannotLeaveRedirectsOrAddedRoutes() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.status.setFixTTL(true);
            fixture.tethering.activateTethering(false);
            fixture.hotspotOn = false;
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertFalse(Tethering.apIsOn);
            assertFalse(commands.contains(" -i " + fixture.address.getName() + " "));
            assertFalse(commands.contains("ip rule add from " + fixture.address.getSubnet()));
            assertTrue(commands.contains(fixture.tethering.getClearHotspotTtlRules()));
            assertFalse(commands.contains("scope link table 63"));
        }
    }

    @Test public void ordinaryWifiDoesNotCreateHotspotRulesFromDisplayFallback() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.hotspotOn = false;
            fixture.status.setFixTTL(true);
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertFalse(Tethering.apIsOn);
            assertFalse(commands.contains(" -i " + fixture.address.getName() + " "));
            assertFalse(commands.contains("10.1.10.1/"));
            assertTrue(commands.contains(fixture.tethering.getClearHotspotTtlRules()));
            assertFalse(commands.contains("scope link table 63"));
        }
    }

    @Test public void subnetChangesAndShutdownAlwaysClearPreviousHotspotTtlRoutes() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.status.setFixTTL(true);
            LocalIpv4Interface[] hotspot = {new LocalIpv4Interface("ap9", "172.20.5.1", 23)};
            fixture.tethering.internetSharingInteractor = overrideState(interactor(new AndroidInternetSharingDataSource(fixture.context)), state ->
                    new TetheringState(fixture.hotspotOn ? hotspot[0] : null,
                            state.getUsbTetherOn(), state.getEthernetOn(), hotspot[0].getSubnet(),
                            state.getUsbModemAddressesRange(), state.getVpnInterfaceName(),
                            hotspot[0].getName(), state.getUsbModemInterfaceName(), state.getEthernetInterfaceName()));
            for (LocalIpv4Interface address : new LocalIpv4Interface[]{hotspot[0],
                    new LocalIpv4Interface("ap9", "172.20.8.17", 28),
                    new LocalIpv4Interface("ap10", "10.20.7.1", 16)}) {
                hotspot[0] = address;
                java.util.List<String> commands = fixture.tethering.activateTethering(false);
                int cleanup = commands.indexOf(fixture.tethering.getClearHotspotTtlRules());
                int add = -1;
                for (int i = 0; i < commands.size(); i++) {
                    if (commands.get(i).startsWith("ip rule add from " + address.getSubnet() + " lookup 63")) add = i;
                }
                assertTrue("Old selectors and routes must be cleared before adding the new subnet", cleanup >= 0 && add > cleanup);
            }
            fixture.hotspotOn = false;
            String commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertTrue("Inactive-interface filtering removed required cleanup", commands.contains(fixture.tethering.getClearHotspotTtlRules()));
            assertFalse(commands.contains("scope link table 63"));
            fixture.status.setFixTTL(false);
            commands = String.join("\n", fixture.tethering.activateTethering(false));
            assertTrue("Disabling TTL must clear every previously used subnet", commands.contains(fixture.tethering.getClearHotspotTtlRules()));
        }
    }
}
