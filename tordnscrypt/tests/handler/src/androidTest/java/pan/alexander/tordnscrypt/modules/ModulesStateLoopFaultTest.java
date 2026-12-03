package pan.alexander.tordnscrypt.modules;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.*;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.*;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.*;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.IntentCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.iptables.IptablesRules;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.utils.enums.VPNCommand;
import pan.alexander.tordnscrypt.utils.enums.VPNReason;

/** Exercises state transitions and emitted routing commands without executing root or VPN work. */
@RunWith(AndroidJUnit4.class)
public final class ModulesStateLoopFaultTest {
    private static final class TestService extends ModulesService {
        final List<Intent> intents = new ArrayList<>();
        int checks;
        TestService(Context context) { attachBaseContext(context); }
        @Override void checkInternetConnection() { checks++; }
        @Override public Looper getMainLooper() { return null; }
        @Override public ComponentName startService(Intent intent) {
            intents.add(intent);
            return intent.getComponent();
        }
        @Override public ComponentName startForegroundService(Intent intent) { return startService(intent); }
    }

    private static final class TestVersions extends ModulesVersions {
        int refreshes;
        TestVersions() { super(null); }
        @Override public void refreshVersions(Context context) { refreshes++; }
    }

    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final ModuleState dns = status.getDnsCryptState(), tor = status.getTorState(), itpd = status.getItpdState();
        final ModuleState firewall = status.getFirewallState();
        final OperationMode mode = status.getMode();
        final boolean dnsReady = status.isDnsCryptReady(), torReady = status.isTorReady(), itpdReady = status.isItpdReady();
        final boolean fixTTL;
        final boolean rootAvailable = status.isRootAvailable(), rootModules = status.isUseModulesWithRoot();
        final boolean systemDns = status.isSystemDNSAllowed(), rulesRequested = status.isIptablesRulesUpdateRequested();
        final SharedPreferences preferences;
        final TestService service;
        final TestVersions versions = new TestVersions();
        final ModulesStateLoop loop;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Map<String, Object> stored = new HashMap<>();
        final List<List<ModuleState>> configured = new ArrayList<>();
        int sent;

        Fixture() throws Exception {
            Field fixTTLField = ModulesStatus.class.getDeclaredField("fixTTL");
            fixTTLField.setAccessible(true);
            fixTTL = fixTTLField.getBoolean(status);
            Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
            preferences = target.getSharedPreferences("module-fault-regression", Context.MODE_PRIVATE);
            assertTrue(preferences.edit().clear().putBoolean(CONNECTION_LOGS, false).commit());
            Context context = new ContextWrapper(target) {
                @Override public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
            };
            service = new TestService(context);
            loop = new ModulesStateLoop(service);
            loop.dnsCryptInteractor = null;
            loop.torInteractor = null;
            loop.itpdInteractor = null;
            loop.handler = null;
            loop.defaultPreferences = () -> preferences;
            loop.modulesVersions = () -> versions;
            PreferenceRepository repository = (PreferenceRepository) Proxy.newProxyInstance(
                    PreferenceRepository.class.getClassLoader(), new Class[]{PreferenceRepository.class},
                    (object, method, args) -> {
                        if (method.getName().startsWith("set")) {
                            stored.put((String) args[0], args[1]);
                            return null;
                        }
                        throw new AssertionError("Unexpected preference read: " + method.getName());
                    });
            loop.preferenceRepository = () -> repository;
            IptablesRules rules = (IptablesRules) Proxy.newProxyInstance(
                    IptablesRules.class.getClassLoader(), new Class[]{IptablesRules.class},
                    (object, method, args) -> {
                        switch (method.getName()) {
                            case "configureIptables":
                                configured.add(Arrays.asList((ModuleState) args[0], (ModuleState) args[1],
                                        (ModuleState) args[2], (ModuleState) args[3]));
                                return Arrays.asList("test rules");
                            case "isLastIptablesCommandsReturnError": return true;
                            case "sendToRootExecService": sent++; return null;
                            default: throw new AssertionError("Unexpected rule operation: " + method.getName());
                        }
                    });
            field("iptablesRules").set(loop, rules);
            for (String name : Arrays.asList("savedDNSCryptState", "savedTorState", "savedItpdState")) {
                field(name).set(loop, RUNNING);
            }
            field("savedFirewallState").set(loop, STOPPED);
            status.setMode(VPN_MODE);
            status.setFixTTL(false);
            status.setUseModulesWithRoot(false);
            status.setSystemDNSAllowed(false);
            status.setIptablesRulesUpdateRequested(false);
            status.setDnsCryptReady(true);
            status.setTorReady(true);
            status.setItpdReady(true);
        }

        static Field field(String name) throws Exception {
            Field field = ModulesStateLoop.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }

        void evaluate(ModuleState dns, ModuleState tor, ModuleState itpd, ModuleState firewall,
                      OperationMode operation) throws Exception {
            status.setDnsCryptState(dns);
            status.setTorState(tor);
            status.setItpdState(itpd);
            Field firewallField = ModulesStatus.class.getDeclaredField("firewallState");
            firewallField.setAccessible(true);
            firewallField.set(status, firewall);
            field("savedFirewallState").set(loop, firewall);
            Method update = ModulesStateLoop.class.getDeclaredMethod("updateIptablesRules",
                    ModuleState.class, ModuleState.class, ModuleState.class, ModuleState.class,
                    OperationMode.class, boolean.class, boolean.class);
            update.setAccessible(true);
            update.invoke(loop, dns, tor, itpd, firewall, operation, operation == ROOT_MODE, false);
        }

        void assertCommand(VPNCommand command, VPNReason reason) {
            assertEquals(1, service.intents.size());
            assertEquals(command, IntentCompat.getSerializableExtra(service.intents.get(0), "Command", VPNCommand.class));
            assertEquals(reason, IntentCompat.getSerializableExtra(service.intents.get(0), "Reason", VPNReason.class));
        }

        @Override public void close() throws Exception {
            handler.removeCallbacksAndMessages(null);
            status.setDnsCryptState(dns); status.setTorState(tor); status.setItpdState(itpd);
            Field firewallField = ModulesStatus.class.getDeclaredField("firewallState");
            firewallField.setAccessible(true); firewallField.set(status, firewall);
            status.setDnsCryptReady(dnsReady); status.setTorReady(torReady); status.setItpdReady(itpdReady);
            status.setMode(mode); status.setFixTTL(fixTTL); status.setUseModulesWithRoot(rootModules);
            status.setRootAvailable(rootAvailable);
            status.setSystemDNSAllowed(systemDns); status.setIptablesRulesUpdateRequested(rulesRequested);
            assertTrue(preferences.edit().clear().commit());
        }
    }

    @Test public void dnsFaultBuildsTorOnlyRulesAndPreservesFault() throws Exception {
        try (Fixture f = new Fixture()) {
            f.evaluate(FAULT, RUNNING, STOPPED, STOPPED, ROOT_MODE);
            assertEquals(Arrays.asList(STOPPED, RUNNING, STOPPED, STOPPED), f.configured.get(0));
            assertEquals(1, f.sent);
            assertEquals(FAULT, f.status.getDnsCryptState());
            assertEquals("FAULT", f.stored.get(SAVED_DNSCRYPT_STATE_PREF));
            assertFalse(f.status.isDnsCryptReady());
        }
    }

    @Test public void torFaultBuildsDnsOnlyRulesAndRequestsFreshCheckOnce() throws Exception {
        try (Fixture f = new Fixture()) {
            f.evaluate(RUNNING, FAULT, STOPPED, STOPPED, ROOT_MODE);
            assertEquals(Arrays.asList(RUNNING, STOPPED, STOPPED, STOPPED), f.configured.get(0));
            assertEquals(FAULT, f.status.getTorState());
            assertEquals("FAULT", f.stored.get(SAVED_TOR_STATE_PREF));
            assertFalse(f.status.isTorReady());
            assertEquals(1, f.service.checks);
            f.evaluate(RUNNING, FAULT, STOPPED, STOPPED, ROOT_MODE);
            assertEquals(1, f.sent);
            assertEquals(1, f.service.checks);
        }
    }

    @Test public void allFaultsBuildFirewallOnlyRulesWithoutClearingFaults() throws Exception {
        try (Fixture f = new Fixture()) {
            f.evaluate(FAULT, FAULT, FAULT, RUNNING, ROOT_MODE);
            assertEquals(Arrays.asList(STOPPED, STOPPED, STOPPED, RUNNING), f.configured.get(0));
            assertEquals(FAULT, f.status.getDnsCryptState());
            assertEquals(FAULT, f.status.getTorState());
            assertEquals(FAULT, f.status.getItpdState());
            assertFalse(f.status.isItpdReady());
            assertEquals(1, f.service.checks);
        }
    }

    @Test public void vpnStopsWhenDnsAndTorAreStoppedOrFaulted() throws Exception {
        for (ModuleState dns : new ModuleState[]{STOPPED, FAULT}) {
            for (ModuleState tor : new ModuleState[]{STOPPED, FAULT}) {
                try (Fixture f = new Fixture()) {
                    assertTrue(f.preferences.edit().putBoolean(VPN_SERVICE_ENABLED, true).commit());
                    f.evaluate(dns, tor, FAULT, STOPPED, VPN_MODE);
                    f.assertCommand(VPNCommand.STOP, VPNReason.ALL_MODULES_STOPPED);
                    assertEquals(dns, f.status.getDnsCryptState());
                    assertEquals(tor, f.status.getTorState());
                    assertEquals(1, f.versions.refreshes);
                }
            }
        }
    }

    @Test public void vpnReloadsWhenOneResolverRemainsRunning() throws Exception {
        for (boolean torRunning : new boolean[]{false, true}) {
            try (Fixture f = new Fixture()) {
                assertTrue(f.preferences.edit().putBoolean(VPN_SERVICE_ENABLED, true).commit());
                f.evaluate(torRunning ? FAULT : RUNNING, torRunning ? RUNNING : FAULT,
                        STOPPED, STOPPED, VPN_MODE);
                f.assertCommand(VPNCommand.RELOAD, VPNReason.MODULES_STATE_CHANGED);
            }
        }
    }

    @Test public void ttlFixVpnStopsWhenResolversFault() throws Exception {
        try (Fixture f = new Fixture()) {
            f.status.setRootAvailable(true);
            f.status.setMode(ROOT_MODE); f.status.setFixTTL(true);
            assertTrue(f.preferences.edit().putBoolean(VPN_SERVICE_ENABLED, true).commit());
            f.evaluate(FAULT, FAULT, FAULT, STOPPED, ROOT_MODE);
            f.assertCommand(VPNCommand.STOP, VPNReason.ALL_MODULES_STOPPED);
        }
    }

    @Test public void transientStatesStillDeferProcessing() throws Exception {
        for (ModuleState state : new ModuleState[]{STARTING, RESTARTING, STOPPING}) {
            for (int module = 0; module < 3; module++) {
                try (Fixture f = new Fixture()) {
                    f.evaluate(module == 0 ? state : FAULT, module == 1 ? state : FAULT,
                            module == 2 ? state : FAULT, STOPPED, ROOT_MODE);
                    assertTrue(f.configured.isEmpty());
                    assertTrue(f.service.intents.isEmpty());
                    assertEquals(0, f.service.checks);
                }
            }
        }
    }

    @Test public void allFaultsDoNotScheduleRulesCooldown() throws Exception {
        try (Fixture f = new Fixture()) {
            f.loop.handler = () -> f.handler;
            f.evaluate(FAULT, FAULT, FAULT, STOPPED, ROOT_MODE);
            assertEquals(1, f.sent);
            assertFalse(Fixture.field("iptablesUpdateTemporaryBlocked").getBoolean(f.loop));
        }
    }
}
