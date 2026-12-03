package pan.alexander.tordnscrypt.vpn.service;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.concurrent.ConcurrentSkipListSet;
import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.settings.PathVars;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.vpn.Allowed;
import pan.alexander.tordnscrypt.vpn.Forward;
import pan.alexander.tordnscrypt.vpn.Packet;

/** Exercises production policy without establishing a VPN or sending network traffic. */
@RunWith(AndroidJUnit4.class)
public final class UdpProxyPolicyTest {
    private static final class TestService extends ServiceVPN {
        boolean tor, proxy = true;
        TestService(Context context) { attachBaseContext(context); }
        @Override public boolean isRedirectToTor(int uid, String destination, int port) { return tor; }
        @Override public boolean isRedirectToProxy(int uid, String destination, int port) { return proxy; }
        @Override void addUIDtoDNSQueryRawRecords(int uid, String destination, int port,
                                                String source, boolean allowed, int protocol) {}
    }

    private static final class Fixture implements AutoCloseable {
        final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences preferences = context.getSharedPreferences("udp-proxy-policy-test", 0);
        final ModulesStatus modules = ModulesStatus.getInstance();
        final ModuleState tor = modules.getTorState(), dns = modules.getDnsCryptState(), itpd = modules.getItpdState();
        final OperationMode mode = modules.getMode();
        final boolean fixTTL = modules.isFixTTL();
        final boolean torReady = modules.isTorReady();
        final ModuleState firewall = modules.getFirewallState();
        final ConcurrentSkipListSet<String> dnsSet = VpnBuilder.vpnDnsSet;
        final TestService service = new TestService(context);
        final VpnRulesHolder rules;
        final PreferenceRepository repository;
        Fixture() {
            VpnBuilder.vpnDnsSet = new ConcurrentSkipListSet<>();
            modules.setMode(OperationMode.VPN_MODE); modules.setFixTTL(false);
            modules.setTorState(ModuleState.STOPPED); modules.setDnsCryptState(ModuleState.STOPPED);
            modules.setItpdState(ModuleState.STOPPED);
            assertTrue(preferences.edit().clear().putBoolean(USE_PROXY_NON_TOR, true)
                    .putBoolean(CONNECTION_LOGS, false).commit());
            repository = (PreferenceRepository) Proxy.newProxyInstance(
                    PreferenceRepository.class.getClassLoader(), new Class[]{PreferenceRepository.class},
                    (object, method, args) -> {
                        switch (method.getName()) {
                            case "getBoolPreference": return false;
                            case "getStringSetPreference": return new HashSet<String>();
                            case "getStringPreference": return "";
                            case "getIntPreference": return 0;
                            case "getFloatPreference": return 0f;
                            default: return null;
                        }
                    });
            ConnectionCheckerInteractor connection = (ConnectionCheckerInteractor) Proxy.newProxyInstance(
                    ConnectionCheckerInteractor.class.getClassLoader(), new Class[]{ConnectionCheckerInteractor.class},
                    (object, method, args) -> method.getName().equals("getNetworkConnectionResult"));
            PathVars paths = App.getInstance().getDaggerComponent().getPathVars().get();
            service.vpnPreferences = new VpnPreferenceHolder(preferences, repository, paths);
            rules = new VpnRulesHolder(preferences, repository, paths, () -> null, () -> connection);
        }
        Allowed packet(int protocol, int port) {
            return packet(protocol, port, 12345);
        }
        Allowed packet(int protocol, int port, int uid) {
            return packet(protocol, port, uid, 4);
        }
        Allowed packet(int protocol, int port, int uid, int version) {
            Packet packet = new Packet(); packet.version = version; packet.protocol = protocol;
            packet.uid = uid;
            packet.saddr = version == 4 ? "10.1.10.1" : "fd00::1";
            packet.daddr = version == 4 ? "93.184.216.34" : "2001:db8::1";
            packet.sport = 40000; packet.dport = port; packet.flags = "";
            return rules.isAddressAllowed(service, packet);
        }
        void configureProxy(String address, boolean blockIPv6) {
            assertTrue(preferences.edit().putString(PROXY_ADDRESS, address)
                    .putBoolean(DNSCRYPT_BLOCK_IPv6, blockIPv6).commit());
            service.vpnPreferences = new VpnPreferenceHolder(preferences, repository,
                    App.getInstance().getDaggerComponent().getPathVars().get());
        }
        @Override public void close() {
            VpnBuilder.vpnDnsSet = dnsSet;
            modules.setTorState(tor); modules.setDnsCryptState(dns); modules.setItpdState(itpd);
            modules.setTorReady(torReady);
            try { setFirewallState(firewall); }
            catch (ReflectiveOperationException error) { throw new AssertionError(error); }
            modules.setMode(mode); modules.setFixTTL(fixTTL);
            assertTrue(preferences.edit().clear().commit());
        }
        void setFirewallState(ModuleState state) throws ReflectiveOperationException {
            java.lang.reflect.Field field = ModulesStatus.class.getDeclaredField("firewallState");
            field.setAccessible(true);
            field.set(modules, state);
        }
    }

    @Test public void externalUdpUsesProxyAndTcpKeepsExistingRouteSelection() {
        try (Fixture f = new Fixture()) {
            Allowed udp = f.packet(17, 443); assertNotNull(udp); assertTrue(udp.udpProxy);
            Allowed tcp = f.packet(6, 443); assertNotNull(tcp); assertFalse(tcp.udpProxy);
            assertNull(f.packet(1, 0));
        }
    }
    @Test public void torUdpRemainsBlockedEvenWithExternalProxyEnabled() {
        try (Fixture f = new Fixture()) {
            f.modules.setTorState(ModuleState.RUNNING); f.service.tor = true;
            assertNull(f.packet(17, 443));
            assertNotNull(f.packet(6, 443));
        }
    }
    @Test public void bypassedAppsStayDirectAndDirectUdpExceptionIsPreserved() {
        try (Fixture f = new Fixture()) {
            f.service.proxy = false;
            Allowed direct = f.packet(17, 443); assertNotNull(direct); assertFalse(direct.udpProxy);
            f.service.proxy = true; f.service.tor = true; f.modules.setTorState(ModuleState.RUNNING);
            f.service.vpnPreferences.getSetDirectUdpApps().add("12345");
            Allowed external = f.packet(17, 443); assertNotNull(external); assertTrue(external.udpProxy);
        }
    }
    @Test public void localDnsForwardingTakesPrecedenceOverExternalUdpProxy() {
        try (Fixture f = new Fixture()) {
            Forward forward = new Forward(); forward.raddr = "127.0.0.1"; forward.rport = 5354;
            f.rules.mapForwardPort.put(53, forward);
            Allowed dns = f.packet(17, 53); assertNotNull(dns); assertFalse(dns.udpProxy);
            assertEquals("127.0.0.1", dns.raddr); assertEquals(5354, dns.rport);
        }
    }
    @Test public void appOwnedTrafficCannotLoopThroughItsOwnProxy() {
        try (Fixture f = new Fixture()) {
            int uid = f.service.vpnPreferences.getOwnUID();
            Allowed udp = f.packet(17, 443, uid); assertNotNull(udp); assertFalse(udp.udpProxy);
            Allowed dns = f.packet(17, 53, uid); assertNotNull(dns); assertFalse(dns.udpProxy);
        }
    }
    @Test public void disabledProxyLeavesUdpDirect() {
        try (Fixture f = new Fixture()) {
            assertTrue(f.preferences.edit().putBoolean(USE_PROXY_NON_TOR, false).commit());
            f.service.vpnPreferences = new VpnPreferenceHolder(f.preferences,
                    f.repository,
                    App.getInstance().getDaggerComponent().getPathVars().get());
            Allowed udp = f.packet(17, 443); assertNotNull(udp); assertFalse(udp.udpProxy);
        }
    }
    @Test public void remoteProxyAllowsBothDestinationFamiliesUnlessExplicitlyBlocked() {
        try (Fixture f = new Fixture()) {
            for (String proxy : new String[]{"192.0.2.10", "2001:db8::10", "127.0.0.1"}) {
                for (boolean blocked : new boolean[]{false, true}) {
                    f.configureProxy(proxy, blocked);
                    for (int version : new int[]{4, 6}) {
                        for (int protocol : new int[]{6, 17}) {
                            Allowed allowed = f.packet(protocol, 443, 12345, version);
                            if (blocked && version == 6) {
                                assertNull(allowed);
                            } else {
                                assertNotNull(allowed);
                                assertEquals(protocol == 17, allowed.udpProxy);
                            }
                        }
                    }
                }
            }
        }
    }
    @Test public void remoteProxyPreservesIpv6DnsForwardingAndBypassedApps() {
        try (Fixture f = new Fixture()) {
            f.configureProxy("192.0.2.10", false);
            f.modules.setDnsCryptState(ModuleState.RUNNING);
            Forward forward = new Forward(); forward.raddr = "127.0.0.1"; forward.rport = 5354;
            f.rules.mapForwardPort.put(53, forward);
            for (int protocol : new int[]{6, 17}) {
                Allowed dns = f.packet(protocol, 53, 12345, 6);
                assertNotNull(dns); assertFalse(dns.udpProxy);
                assertEquals("127.0.0.1", dns.raddr); assertEquals(5354, dns.rport);
            }
            f.service.proxy = false;
            Allowed bypass = f.packet(17, 443, 12345, 6);
            assertNotNull(bypass); assertFalse(bypass.udpProxy);
            f.configureProxy("192.0.2.10", true);
            assertNull(f.packet(17, 443, 12345, 6));
        }
    }

    @Test public void faultedDnsUsesTorIpv6PolicyWithoutClearingFault() {
        try (Fixture f = new Fixture()) {
            f.modules.setDnsCryptState(ModuleState.FAULT);
            f.modules.setTorState(ModuleState.RUNNING);
            for (boolean torIPv6 : new boolean[]{false, true}) {
                assertTrue(f.preferences.edit().putBoolean(USE_PROXY_NON_TOR, false)
                        .putBoolean(DNSCRYPT_BLOCK_IPv6, true).putBoolean(TOR_USE_IPV6, torIPv6).commit());
                f.service.vpnPreferences = new VpnPreferenceHolder(f.preferences, f.repository,
                        App.getInstance().getDaggerComponent().getPathVars().get());
                assertEquals(torIPv6, f.packet(6, 443, 12345, 6) != null);
                assertEquals(ModuleState.FAULT, f.modules.getDnsCryptState());
            }
        }
    }

    @Test public void faultedTorDoesNotApplyTorIpv6Blocking() {
        try (Fixture f = new Fixture()) {
            f.modules.setTorState(ModuleState.FAULT);
            assertTrue(f.preferences.edit().putBoolean(USE_PROXY_NON_TOR, false)
                    .putBoolean(TOR_USE_IPV6, false).commit());
            f.service.vpnPreferences = new VpnPreferenceHolder(f.preferences, f.repository,
                    App.getInstance().getDaggerComponent().getPathVars().get());
            assertNotNull(f.packet(6, 443, 12345, 6));
            assertEquals(ModuleState.FAULT, f.modules.getTorState());
        }
    }

    @Test public void faultedDnsForwardsToStartingTor() {
        try (Fixture f = new Fixture()) {
            f.modules.setDnsCryptState(ModuleState.FAULT);
            f.modules.setTorState(ModuleState.STARTING);
            f.modules.setTorReady(false);
            f.rules.prepareForwarding();
            Forward dns = f.rules.mapForwardPort.get(53);
            assertNotNull(dns);
            int port = Integer.parseInt(App.getInstance().getDaggerComponent().getPathVars().get().getTorDNSPort());
            assertEquals(port, dns.rport);
            assertEquals(ModuleState.FAULT, f.modules.getDnsCryptState());
        }
    }

    @Test public void faultedResolversLeaveDnsUnredirectedInFirewallOnlyMode() throws Exception {
        try (Fixture f = new Fixture()) {
            f.modules.setDnsCryptState(ModuleState.FAULT);
            f.modules.setTorState(ModuleState.FAULT);
            f.setFirewallState(ModuleState.RUNNING);
            f.rules.prepareForwarding();
            assertTrue(f.rules.mapForwardPort.isEmpty());
        }
    }
}
