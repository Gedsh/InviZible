package pan.alexander.tordnscrypt.vpn.service;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.*;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;
import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListSet;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.domain.dns_resolver.DnsInteractor;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;

/** Compares real DNS selection and route generation without establishing an interface. */
@RunWith(AndroidJUnit4.class)
public final class VpnBuilderFaultTest {
    private static final class TestService extends ServiceVPN {
        TestService(Context context) { attachBaseContext(context); }
    }

    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final ModuleState dns = status.getDnsCryptState(), tor = status.getTorState();
        final ModuleState itpd = status.getItpdState();
        final OperationMode mode = status.getMode();
        final List<Intent> serviceRequests = new ArrayList<>();
        final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final SharedPreferences preferences = target.getSharedPreferences("vpn-builder-fault-test", 0);
        final SharedPreferences defaults = PreferenceManager.getDefaultSharedPreferences(target);
        final boolean hadFallbacks = defaults.contains(DNSCRYPT_BOOTSTRAP_RESOLVERS);
        final String fallbacks = defaults.getString(DNSCRYPT_BOOTSTRAP_RESOLVERS, "");
        final ConcurrentSkipListSet<String> dnsSet = VpnBuilder.vpnDnsSet;
        final Context context = new ContextWrapper(target) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
            @Override public Object getSystemService(String name) {
                return CONNECTIVITY_SERVICE.equals(name) ? null : super.getSystemService(name);
            }
            @Override public ComponentName startService(Intent intent) {
                serviceRequests.add(intent);
                return intent.getComponent();
            }
            @Override public ComponentName startForegroundService(Intent intent) { return startService(intent); }
        };
        final VpnBuilder builder;

        Fixture() {
            assertTrue(preferences.edit().clear().commit());
            assertTrue(defaults.edit().putString(DNSCRYPT_BOOTSTRAP_RESOLVERS,
                    "9.9.9.9,2620:fe::fe").commit());
            DnsInteractor dnsInteractor = (DnsInteractor) Proxy.newProxyInstance(
                    DnsInteractor.class.getClassLoader(), new Class[]{DnsInteractor.class},
                    (object, method, args) -> { throw new AssertionError("Unexpected DNS lookup"); });
            builder = new VpnBuilder(context, () -> dnsInteractor, () -> preferences, () -> null);
        }

        List<InetAddress> dns(ModuleState dns, ModuleState tor) throws Exception {
            status.setDnsCryptState(dns); status.setTorState(tor);
            VpnBuilder.vpnDnsSet = new ConcurrentSkipListSet<>();
            Method method = VpnBuilder.class.getDeclaredMethod("getDns");
            method.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<InetAddress> result = (List<InetAddress>) method.invoke(builder);
            return result;
        }

        List<?> routes(ModuleState dns, ModuleState tor) throws Exception {
            status.setDnsCryptState(dns); status.setTorState(tor);
            BuilderVPN routes = new BuilderVPN(new TestService(context));
            Method method = VpnBuilder.class.getDeclaredMethod("addIPv6Routes", BuilderVPN.class, boolean.class);
            method.setAccessible(true); method.invoke(builder, routes, true);
            Field field = BuilderVPN.class.getDeclaredField("listRoute");
            field.setAccessible(true);
            return new ArrayList<>((List<?>) field.get(routes));
        }

        @Override public void close() {
            status.setDnsCryptState(dns); status.setTorState(tor);
            status.setItpdState(itpd); status.setMode(mode);
            VpnBuilder.vpnDnsSet = dnsSet;
            SharedPreferences.Editor editor = defaults.edit();
            if (hadFallbacks) editor.putString(DNSCRYPT_BOOTSTRAP_RESOLVERS, fallbacks);
            else editor.remove(DNSCRYPT_BOOTSTRAP_RESOLVERS);
            assertTrue(editor.commit());
            assertTrue(preferences.edit().clear().commit());
        }
    }

    @Test public void faultedModulesSelectSameDnsFamiliesAsStoppedModules() throws Exception {
        try (Fixture f = new Fixture()) {
            for (boolean blockedDnsIPv6 : new boolean[]{false, true}) {
                for (boolean torIPv6 : new boolean[]{false, true}) {
                    assertTrue(f.preferences.edit().putBoolean(DNSCRYPT_BLOCK_IPv6, blockedDnsIPv6)
                            .putBoolean(TOR_USE_IPV6, torIPv6).commit());
                    for (ModuleState[] pair : new ModuleState[][]{
                            {FAULT, RUNNING}, {RUNNING, FAULT}, {FAULT, STOPPED}, {STOPPED, FAULT}, {FAULT, FAULT}}) {
                        List<InetAddress> expected = f.dns(pair[0] == FAULT ? STOPPED : pair[0],
                                pair[1] == FAULT ? STOPPED : pair[1]);
                        assertEquals(expected, f.dns(pair[0], pair[1]));
                        assertEquals(pair[0], f.status.getDnsCryptState());
                        assertEquals(pair[1], f.status.getTorState());
                    }
                }
            }
        }
    }

    @Test public void faultedModulesBuildSameIpv6RoutesAsStoppedModules() throws Exception {
        try (Fixture f = new Fixture()) {
            for (boolean blockedDnsIPv6 : new boolean[]{false, true}) {
                for (boolean torIPv6 : new boolean[]{false, true}) {
                    assertTrue(f.preferences.edit().putBoolean(DNSCRYPT_BLOCK_IPv6, blockedDnsIPv6)
                            .putBoolean(TOR_USE_IPV6, torIPv6).commit());
                    for (ModuleState[] pair : new ModuleState[][]{
                            {FAULT, RUNNING}, {STOPPED, FAULT}, {FAULT, FAULT}}) {
                        List<?> expected = f.routes(pair[0] == FAULT ? STOPPED : pair[0],
                                pair[1] == FAULT ? STOPPED : pair[1]);
                        assertEquals(expected, f.routes(pair[0], pair[1]));
                    }
                }
            }
        }
    }

    @Test public void vpnShutdownRequestsModuleForegroundOnlyForActiveModules() throws Exception {
        try (Fixture f = new Fixture()) {
            f.status.setMode(OperationMode.ROOT_MODE);
            f.status.setDnsCryptState(FAULT); f.status.setTorState(FAULT); f.status.setItpdState(FAULT);
            ServiceVPNHandler handler = new ServiceVPNHandler(Looper.getMainLooper(), new TestService(f.context));
            handler.defaultSharedPreferences = () -> f.preferences;
            Method stop = ServiceVPNHandler.class.getDeclaredMethod("stopServiceVPN");
            stop.setAccessible(true); stop.invoke(handler);
            assertTrue(f.serviceRequests.isEmpty());
            f.status.setItpdState(RUNNING);
            stop.invoke(handler);
            assertEquals(1, f.serviceRequests.size());
            assertEquals("pan.alexander.tordnscrypt.action.UPDATE_MODULES_STATUS", f.serviceRequests.get(0).getAction());
        }
    }
}
