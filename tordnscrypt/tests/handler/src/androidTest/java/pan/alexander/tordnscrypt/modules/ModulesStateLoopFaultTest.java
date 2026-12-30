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
import android.os.ResultReceiver;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.iptables.IptablesRules;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.utils.enums.VPNCommand;
import pan.alexander.tordnscrypt.utils.enums.VPNReason;
import pan.alexander.tordnscrypt.utils.root.RootCommands;

/** Exercises state transitions and emitted routing commands without executing root or VPN work. */
@RunWith(AndroidJUnit4.class)
public final class ModulesStateLoopFaultTest {
    private static final class TestService extends ModulesService {
        final List<Intent> intents = new ArrayList<>();
        int checks;
        int timerPeriod;
        TestService(Context context) { attachBaseContext(context); }
        @Override void checkInternetConnection() { checks++; }
        @Override synchronized void speedupTimer() { timerPeriod = 1000; }
        @Override synchronized void slowdownTimer() { timerPeriod = 30000; }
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
        final boolean foreground = App.getInstance().isAppForeground();
        final int stopCounter;
        final boolean contextUpdate = status.isContextUIDUpdateRequested();
        final boolean ttlUpdate = status.isFixTTLRulesUpdateRequested();
        final Map<String, Thread> oldThreads = new HashMap<>();
        final ModuleExitObserver exitObserver;
        ScheduledExecutorService exitChecks;
        final SharedPreferences preferences;
        final TestService service;
        final TestVersions versions = new TestVersions();
        final ModulesStateLoop loop;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Map<String, Object> stored = new HashMap<>();
        final List<List<ModuleState>> configured = new ArrayList<>();
        int sent;
        int rulesClosed;
        boolean rootWorkPending;
        boolean rulesError = true;
        boolean trackRootWork;
        int cleared;
        int fastUpdates;
        final List<Boolean> replacements = new ArrayList<>();
        CountDownLatch rulesEntered;
        CountDownLatch releaseRules;
        Runnable beforeCleanup;

        Fixture() throws Exception {
            this(new ModuleExitObserver());
        }

        Fixture(ModuleExitObserver exitObserver) throws Exception {
            this.exitObserver = exitObserver;
            stopCounter = field("stopCounter").getInt(null);
            for (String name : Arrays.asList("dnsCryptThread", "torThread", "itpdThread")) {
                oldThreads.put(name, (Thread) field(name).get(null));
                field(name).set(null, null);
            }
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
            service.moduleExitObserver = exitObserver;
            loop = new ModulesStateLoop(service) {
                @Override synchronized void clearIptablesRules() {
                    if (beforeCleanup != null) {
                        beforeCleanup.run();
                    }
                    super.clearIptablesRules();
                }
            };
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
                                if (rulesEntered != null) {
                                    rulesEntered.countDown();
                                    assertTrue(releaseRules.await(5, TimeUnit.SECONDS));
                                }
                                configured.add(Arrays.asList((ModuleState) args[0], (ModuleState) args[1],
                                        (ModuleState) args[2], (ModuleState) args[3]));
                                return Arrays.asList("test rules");
                            case "isLastIptablesCommandsReturnError": return rulesError;
                            case "hasPendingRootWork": return rootWorkPending;
                            case "clearAll": cleared++; return Arrays.asList("clear rules");
                            case "fastUpdate": fastUpdates++; return Arrays.asList("fast rules");
                            case "sendToRootExecService":
                                sent++;
                                replacements.add(args.length == 2 && (Boolean) args[1]);
                                if (trackRootWork) {
                                    rootWorkPending = true;
                                }
                                return null;
                            case "close": rulesClosed++; return null;
                            default: throw new AssertionError("Unexpected rule operation: " + method.getName());
                        }
                    });
            ((IptablesRules) field("iptablesRules").get(loop)).close();
            field("iptablesRules").set(loop, rules);
            for (String name : Arrays.asList("savedDNSCryptState", "savedTorState", "savedItpdState")) {
                field(name).set(loop, RUNNING);
            }
            field("savedFirewallState").set(loop, STOPPED);
            status.setMode(VPN_MODE);
            status.setFixTTL(false);
            status.setUseModulesWithRoot(false);
            status.setRootAvailable(false);
            status.setContextUIDUpdateRequested(false);
            status.setFixTTLRulesUpdateRequested(false);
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

        static Field serviceField(String name) throws Exception {
            Field field = ModulesService.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }

        void enableExitChecks() throws Exception {
            exitChecks = Executors.newSingleThreadScheduledExecutor();
            serviceField("checkModulesThreadsTimer").set(service, exitChecks);
            serviceField("checkModulesStateTask").set(service, loop);
            exitObserver.register(service);
        }

        void notifyExit(Thread thread) {
            exitObserver.notifyExit(thread);
        }

        void stopExitChecks() throws Exception {
            Method stop = ModulesService.class.getDeclaredMethod("stopModulesThreadsTimer");
            stop.setAccessible(true);
            stop.invoke(service);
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

        void updateTimer(ModuleState dns, ModuleState tor, ModuleState itpd,
                         ModuleState firewall) throws Exception {
            status.setDnsCryptState(dns);
            status.setTorState(tor);
            status.setItpdState(itpd);
            Field firewallField = ModulesStatus.class.getDeclaredField("firewallState");
            firewallField.setAccessible(true);
            firewallField.set(status, firewall);
            Method update = ModulesStateLoop.class.getDeclaredMethod("updateModulesStateTimer");
            update.setAccessible(true);
            update.invoke(loop);
        }

        @Override public void close() throws Exception {
            if (exitChecks != null) {
                stopExitChecks();
                exitChecks.shutdownNow();
                assertTrue(exitChecks.awaitTermination(5, TimeUnit.SECONDS));
            }
            handler.removeCallbacksAndMessages(null);
            status.setDnsCryptState(dns); status.setTorState(tor); status.setItpdState(itpd);
            Field firewallField = ModulesStatus.class.getDeclaredField("firewallState");
            firewallField.setAccessible(true); firewallField.set(status, firewall);
            status.setDnsCryptReady(dnsReady); status.setTorReady(torReady); status.setItpdReady(itpdReady);
            status.setMode(mode); status.setFixTTL(fixTTL); status.setUseModulesWithRoot(rootModules);
            status.setRootAvailable(rootAvailable);
            status.setSystemDNSAllowed(systemDns); status.setIptablesRulesUpdateRequested(rulesRequested);
            App.getInstance().setAppForeground(foreground);
            field("stopCounter").setInt(null, stopCounter);
            for (Map.Entry<String, Thread> entry : oldThreads.entrySet()) {
                field(entry.getKey()).set(null, entry.getValue());
            }
            status.setContextUIDUpdateRequested(contextUpdate);
            status.setFixTTLRulesUpdateRequested(ttlUpdate);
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

    @Test public void inactiveModulesBypassCooldownAndFinishIdleCountdown() throws Exception {
        for (OperationMode operation : new OperationMode[]{ROOT_MODE, VPN_MODE}) {
            for (ModuleState state : new ModuleState[]{STOPPED, FAULT}) {
                try (Fixture f = new Fixture()) {
                    Fixture.field("iptablesUpdateTemporaryBlocked").setBoolean(f.loop, true);
                    assertTrue(f.preferences.edit().putBoolean(VPN_SERVICE_ENABLED, true).commit());
                    f.evaluate(state, STOPPED, FAULT, STOPPING, operation);
                    if (operation == ROOT_MODE) {
                        assertEquals(1, f.sent);
                        assertEquals(Arrays.asList(STOPPED, STOPPED, STOPPED, STOPPING),
                                f.configured.get(0));
                    } else {
                        f.assertCommand(VPNCommand.STOP, VPNReason.ALL_MODULES_STOPPED);
                    }
                    assertEquals(5, Fixture.field("stopCounter").getInt(null));
                    for (int remaining = 4; remaining >= 0; remaining--) {
                        f.evaluate(state, STOPPED, FAULT, STOPPING, operation);
                        assertEquals(remaining, Fixture.field("stopCounter").getInt(null));
                    }
                }
            }
        }
    }

    @Test public void runningModuleRetainsRulesCooldown() throws Exception {
        for (OperationMode operation : new OperationMode[]{ROOT_MODE, VPN_MODE}) {
            try (Fixture f = new Fixture()) {
                Fixture.field("iptablesUpdateTemporaryBlocked").setBoolean(f.loop, true);
                f.evaluate(RUNNING, STOPPED, FAULT, STOPPED, operation);
                assertTrue(f.configured.isEmpty());
                assertTrue(f.service.intents.isEmpty());
                assertEquals(5, Fixture.field("stopCounter").getInt(null));
            }
        }
    }

    @Test public void stoppingEachModuleRestoresFastTimer() throws Exception {
        for (int module = 0; module < 3; module++) {
            try (Fixture f = new Fixture()) {
                App.getInstance().setAppForeground(false);
                f.updateTimer(module == 0 ? RUNNING : STOPPED, module == 1 ? RUNNING : STOPPED,
                        module == 2 ? RUNNING : STOPPED, STOPPED);
                assertEquals(30000, f.service.timerPeriod);
                f.updateTimer(module == 0 ? STOPPING : STOPPED, module == 1 ? STOPPING : STOPPED,
                        module == 2 ? STOPPING : STOPPED, STOPPED);
                assertEquals(1000, f.service.timerPeriod);
                f.updateTimer(STOPPED, FAULT, STOPPED, STOPPED);
                assertEquals(1000, f.service.timerPeriod);
            }
        }
    }

    @Test public void unreadyOrTransitionalModuleUsesFastTimer() throws Exception {
        for (int module = 0; module < 3; module++) {
            for (ModuleState state : new ModuleState[]{STARTING, STOPPING, RESTARTING, ModuleState.UNDEFINED, RUNNING}) {
                try (Fixture f = new Fixture()) {
                    App.getInstance().setAppForeground(false);
                    f.status.setDnsCryptReady(module != 0);
                    f.status.setTorReady(module != 1);
                    f.status.setItpdReady(module != 2);
                    f.updateTimer(module == 0 ? state : RUNNING, module == 1 ? state : RUNNING,
                            module == 2 ? state : RUNNING, RUNNING);
                    assertEquals(1000, f.service.timerPeriod);
                }
            }
        }
    }

    @Test public void stableBackgroundFirewallKeepsSlowTimerAndServiceAlive() throws Exception {
        try (Fixture f = new Fixture()) {
            App.getInstance().setAppForeground(false);
            f.evaluate(STOPPED, FAULT, STOPPED, RUNNING, ROOT_MODE);
            for (int i = 0; i < 12; i++) {
                f.evaluate(STOPPED, FAULT, STOPPED, RUNNING, ROOT_MODE);
            }
            assertEquals(5, Fixture.field("stopCounter").getInt(null));
            f.updateTimer(STOPPED, FAULT, STOPPED, RUNNING);
            assertEquals(30000, f.service.timerPeriod);
            f.updateTimer(STOPPED, FAULT, STOPPED, STOPPING);
            assertEquals(1000, f.service.timerPeriod);
        }
    }

    @Test public void foregroundRestoresFastTimer() throws Exception {
        try (Fixture f = new Fixture()) {
            App.getInstance().setAppForeground(false);
            f.updateTimer(FAULT, RUNNING, STOPPED, RUNNING);
            assertEquals(30000, f.service.timerPeriod);
            App.getInstance().setAppForeground(true);
            f.updateTimer(FAULT, RUNNING, STOPPED, RUNNING);
            assertEquals(1000, f.service.timerPeriod);
        }
    }

    @Test public void rootShutdownWaitsForCompletionAndRetriesWithBoundedGrace() throws Exception {
        try (Fixture f = new Fixture()) {
            Method deferShutdown = ModulesStateLoop.class.getDeclaredMethod("shouldDeferShutdownForRootRules");
            deferShutdown.setAccessible(true);
            assertEquals(false, deferShutdown.invoke(f.loop));
            f.rootWorkPending = true;
            for (OperationMode mode : new OperationMode[]{ROOT_MODE, VPN_MODE, PROXY_MODE}) {
                f.status.setMode(mode);
                assertEquals(true, deferShutdown.invoke(f.loop));
            }
            long deadline = Fixture.field("rootShutdownDeadline").getLong(f.loop);
            assertTrue(deadline > android.os.SystemClock.elapsedRealtime());
            f.rootWorkPending = false;
            assertEquals(false, deferShutdown.invoke(f.loop));
            f.rootWorkPending = true;
            assertEquals(true, deferShutdown.invoke(f.loop));
            assertEquals(deadline, Fixture.field("rootShutdownDeadline").getLong(f.loop));
            Fixture.field("rootShutdownDeadline").setLong(f.loop, android.os.SystemClock.elapsedRealtime() - 1);
            assertEquals(false, deferShutdown.invoke(f.loop));
        }
    }

    @Test public void ownershipRepairsKeepShutdownWaitingUntilEveryCompletion() throws Exception {
        PreferenceRepository preferences = App.getInstance().getDaggerComponent().getPreferenceRepository().get();
        boolean originalRoot = preferences.getBoolPreference(ROOT_IS_AVAILABLE);
        preferences.setBoolPreference(ROOT_IS_AVAILABLE, true);
        try (Fixture f = new Fixture()) {
            Field updaterField = Fixture.field("contextUIDUpdater");
            ContextUIDUpdater updater = (ContextUIDUpdater) updaterField.get(f.loop);
            Method defer = ModulesStateLoop.class.getDeclaredMethod("shouldDeferShutdownForRootRules");
            defer.setAccessible(true);
            updater.updateModulesContextAndUID();
            updater.updateModulesContextAndUID();
            assertEquals(2, f.service.intents.size());
            ResultReceiver first = IntentCompat.getParcelableExtra(f.service.intents.get(0),
                    RootCommands.RESULT_RECEIVER, ResultReceiver.class);
            ResultReceiver second = IntentCompat.getParcelableExtra(f.service.intents.get(1),
                    RootCommands.RESULT_RECEIVER, ResultReceiver.class);
            assertNotNull(first);
            assertNotNull(second);
            assertTrue(updater.hasPendingWork());
            assertEquals(true, defer.invoke(f.loop));
            first.send(0, null);
            first.send(0, null);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue(updater.hasPendingWork());
            assertEquals(true, defer.invoke(f.loop));
            second.send(1, null);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFalse(updater.hasPendingWork());
            assertEquals(false, defer.invoke(f.loop));
        } finally {
            preferences.setBoolPreference(ROOT_IS_AVAILABLE, originalRoot);
        }
    }

    @Test public void rejectedOwnershipRepairReleasesShutdownWait() throws Exception {
        PreferenceRepository preferences = App.getInstance().getDaggerComponent().getPreferenceRepository().get();
        boolean originalRoot = preferences.getBoolPreference(ROOT_IS_AVAILABLE);
        preferences.setBoolPreference(ROOT_IS_AVAILABLE, false);
        try (Fixture f = new Fixture()) {
            ContextUIDUpdater updater = (ContextUIDUpdater) Fixture.field("contextUIDUpdater").get(f.loop);
            updater.updateModulesContextAndUID();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFalse(updater.hasPendingWork());
            assertTrue(f.service.intents.isEmpty());
        } finally {
            preferences.setBoolPreference(ROOT_IS_AVAILABLE, originalRoot);
        }
    }

    @Test public void pendingUpdatesRequireFullRulesInsteadOfFastUpdate() throws Exception {
        try (Fixture f = new Fixture()) {
            f.rulesError = false;
            f.evaluate(RUNNING, STOPPED, STOPPED, RUNNING, ROOT_MODE);
            assertEquals(Arrays.asList(true), f.replacements);
            f.rootWorkPending = true;
            f.status.setIptablesRulesUpdateRequested(true);
            f.evaluate(RUNNING, STOPPED, STOPPED, RUNNING, ROOT_MODE);
            assertEquals(Arrays.asList(true, true), f.replacements);
            assertEquals(0, f.fastUpdates);
            f.rootWorkPending = false;
            f.status.setIptablesRulesUpdateRequested(true);
            f.evaluate(RUNNING, STOPPED, STOPPED, RUNNING, ROOT_MODE);
            assertEquals(Arrays.asList(true, true, false), f.replacements);
            assertEquals(1, f.fastUpdates);
        }
    }

    @Test public void modeSwitchCleanupUsesServiceOwnerAndKeepsShutdownWaiting() throws Exception {
        for (OperationMode mode : new OperationMode[]{VPN_MODE, PROXY_MODE}) {
            try (Fixture f = new Fixture()) {
                f.status.setMode(mode);
                f.evaluate(STOPPED, STOPPED, STOPPED, STOPPED, mode);
                f.enableExitChecks();
                f.trackRootWork = true;
                f.replacements.clear();
                Method clear = ModulesService.class.getDeclaredMethod("clearIptablesRules");
                clear.setAccessible(true);
                clear.invoke(f.service);
                assertTrue(Fixture.field("clearIptablesRulesRequested").getBoolean(f.loop));
                assertEquals(1000, f.service.timerPeriod);
                f.loop.run();
                assertEquals(1, f.cleared);
                assertEquals(Arrays.asList(true), f.replacements);
                assertTrue(f.rootWorkPending);
                Fixture.field("stopCounter").setInt(null, 0);
                f.loop.handler = () -> f.handler;
                f.loop.run();
                assertEquals(1000, f.service.timerPeriod);
                assertTrue(Fixture.field("rootShutdownDeadline").getLong(f.loop) > 0);
                assertFalse(f.handler.hasMessages(0));
            }
        }
    }

    @Test public void obsoleteModeSwitchCleanupDoesNotClearRestoredRootMode() throws Exception {
        try (Fixture f = new Fixture()) {
            f.status.setMode(ROOT_MODE);
            f.loop.clearIptablesRules();
            assertEquals(0, f.cleared);
            assertTrue(f.status.isIptablesRulesUpdateRequested());
            assertEquals(5, Fixture.field("stopCounter").getInt(null));
        }
    }

    @Test public void modeChangeDuringCleanupDefersRulesUntilNextPass() throws Exception {
        for (OperationMode mode : new OperationMode[]{VPN_MODE, PROXY_MODE, ROOT_MODE}) {
            try (Fixture f = new Fixture()) {
                OperationMode initial = mode == ROOT_MODE ? VPN_MODE : ROOT_MODE;
                f.status.setMode(initial);
                f.evaluate(STOPPED, STOPPED, STOPPED, STOPPED, initial);
                f.status.setRootAvailable(true);
                f.sent = 0;
                f.configured.clear();
                f.beforeCleanup = () -> {
                    f.status.setMode(mode);
                    f.status.setIptablesRulesUpdateRequested(true);
                };
                f.loop.requestIptablesRulesCleanup();
                f.loop.run();
                assertTrue("Keep the new mode's update request", f.status.isIptablesRulesUpdateRequested());
                assertTrue("Do not apply the captured mode after cleanup", f.configured.isEmpty());
                assertEquals(mode == ROOT_MODE ? 0 : 1, f.sent);
                assertEquals(1000, f.service.timerPeriod);

                f.beforeCleanup = null;
                f.loop.run();
                assertFalse(f.status.isIptablesRulesUpdateRequested());
                assertEquals(mode == ROOT_MODE ? 1 : 0, f.configured.size());
                assertEquals(1, f.sent);
                assertEquals(mode == ROOT_MODE ? 0 : 1, f.cleared);
            }
        }
    }

    @Test public void pendingRootRulesKeepExhaustedCountdownAliveAtFastInterval() throws Exception {
        try (Fixture f = new Fixture()) {
            f.status.setMode(ROOT_MODE);
            f.evaluate(STOPPED, STOPPED, STOPPED, STOPPED, ROOT_MODE);
            f.rootWorkPending = true;
            Fixture.field("stopCounter").setInt(null, 0);
            Fixture.field("handler").set(f.loop, (dagger.Lazy<Handler>) () -> f.handler);
            f.loop.run();
            assertEquals(1000, f.service.timerPeriod);
            assertTrue(Fixture.field("rootShutdownDeadline").getLong(f.loop) > 0);
            assertFalse(f.handler.hasMessages(0));
            f.status.setTorState(STARTING);
            f.loop.run();
            assertEquals(0, Fixture.field("rootShutdownDeadline").getLong(f.loop));
            assertEquals(5, Fixture.field("stopCounter").getInt(null));
            assertFalse(f.handler.hasMessages(0));
        }
    }

    @Test public void shutdownCancelsCooldownAndQueuedStateChecksInEveryMode() throws Exception {
        for (OperationMode operation : new OperationMode[]{ROOT_MODE, VPN_MODE, PROXY_MODE}) {
            try (Fixture f = new Fixture()) {
                f.status.setMode(operation);
                assertTrue(f.preferences.edit().putBoolean(VPN_SERVICE_ENABLED, true).commit());
                f.loop.handler = () -> f.handler;
                f.evaluate(RUNNING, STOPPED, STOPPED, STOPPED, operation);
                assertTrue(Fixture.field("iptablesUpdateTemporaryBlocked").getBoolean(f.loop));
                assertTrue(f.handler.hasMessages(0));
                int sentBeforeShutdown = f.sent;
                f.service.intents.clear();
                f.enableExitChecks();
                CountDownLatch blocked = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                f.exitChecks.execute(() -> {
                    blocked.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
                try {
                    assertTrue(blocked.await(5, TimeUnit.SECONDS));
                    f.exitChecks.execute(f.loop);
                    f.stopExitChecks();
                    assertFalse(f.handler.hasMessages(0));
                    assertEquals(1, f.rulesClosed);
                    f.stopExitChecks();
                    assertEquals(1, f.rulesClosed);
                } finally {
                    release.countDown();
                }
                assertTrue(f.exitChecks.awaitTermination(5, TimeUnit.SECONDS));
                assertEquals(RUNNING, f.status.getDnsCryptState());
                assertEquals(sentBeforeShutdown, f.sent);
                assertTrue(f.service.intents.isEmpty());
                assertFalse(f.handler.hasMessages(0));
            }
        }
    }

    @Test public void shutdownDuringRuleUpdateDoesNotRearmCooldown() throws Exception {
        try (Fixture f = new Fixture()) {
            f.status.setMode(ROOT_MODE);
            f.status.setRootAvailable(true);
            f.evaluate(RUNNING, STOPPED, STOPPED, STOPPED, ROOT_MODE);
            Fixture.field("dnsCryptThread").set(null, Thread.currentThread());
            f.loop.handler = () -> f.handler;
            f.enableExitChecks();
            f.rulesEntered = new CountDownLatch(1);
            f.releaseRules = new CountDownLatch(1);
            f.status.setIptablesRulesUpdateRequested(true);
            Future<?> update = f.exitChecks.submit(f.loop);
            try {
                assertTrue(f.rulesEntered.await(5, TimeUnit.SECONDS));
                f.stopExitChecks();
                assertFalse(f.handler.hasMessages(0));
                assertEquals(1, f.rulesClosed);
            } finally {
                f.releaseRules.countDown();
            }
            update.get(5, TimeUnit.SECONDS);
            assertFalse(f.handler.hasMessages(0));
            assertTrue(f.exitChecks.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void moduleExitChecksWaitForTerminationAndBypassSlowPoll() throws Exception {
        for (String module : Arrays.asList("dnsCryptThread", "torThread", "itpdThread")) {
            try (Fixture f = new Fixture()) {
                App.getInstance().setAppForeground(false);
                f.evaluate(module.equals("dnsCryptThread") ? RUNNING : STOPPED,
                        module.equals("torThread") ? RUNNING : STOPPED,
                        module.equals("itpdThread") ? RUNNING : STOPPED, STOPPED, VPN_MODE);
                f.status.setDnsCryptReady(true);
                f.status.setTorReady(true);
                f.status.setItpdReady(true);
                f.enableExitChecks();
                CountDownLatch notified = new CountDownLatch(1);
                CountDownLatch finish = new CountDownLatch(1);
                Thread moduleThread = new Thread(() -> {
                    try {
                        f.notifyExit(Thread.currentThread());
                        notified.countDown();
                        finish.await();
                        Thread.currentThread().interrupt();
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });
                Fixture.field(module).set(null, moduleThread);
                moduleThread.start();
                try {
                    assertTrue(notified.await(5, TimeUnit.SECONDS));
                    try {
                        f.exitChecks.submit(() -> {}).get(200, TimeUnit.MILLISECONDS);
                        fail("Exit check must wait until the module thread terminates");
                    } catch (TimeoutException expected) {
                        assertTrue(moduleThread.isAlive());
                    }
                } finally {
                    finish.countDown();
                    moduleThread.join(5000);
                }
                assertFalse(moduleThread.isAlive());
                f.exitChecks.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(STOPPED, f.status.getDnsCryptState());
                assertEquals(STOPPED, f.status.getTorState());
                assertEquals(STOPPED, f.status.getItpdState());
                assertEquals(1000, f.service.timerPeriod);
            }
        }
    }

    @Test public void queuedExitCheckDoesNotRunAfterTimerShutdown() throws Exception {
        try (Fixture f = new Fixture()) {
            f.evaluate(RUNNING, STOPPED, STOPPED, STOPPED, VPN_MODE);
            f.enableExitChecks();
            CountDownLatch release = new CountDownLatch(1);
            f.exitChecks.execute(() -> {
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                f.notifyExit(new Thread());
                f.stopExitChecks();
            } finally {
                release.countDown();
            }
            assertTrue(f.exitChecks.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(RUNNING, f.status.getDnsCryptState());
            f.notifyExit(new Thread());
            assertEquals(RUNNING, f.status.getDnsCryptState());
        }
    }

    @Test public void detachedRootStarterDoesNotReportAProcessExit() throws Exception {
        try (Fixture f = new Fixture()) {
            int[] exits = {0};
            ModulesStarterHelper starter = new ModulesStarterHelper(f.service, null);
            starter.moduleExitObserver = f.exitObserver;
            f.exitObserver.register(thread -> exits[0]++);
            Method notify = ModulesStarterHelper.class.getDeclaredMethod("notifyModuleExit");
            notify.setAccessible(true);
            f.status.setUseModulesWithRoot(true);
            notify.invoke(starter);
            assertEquals(0, exits[0]);
            f.status.setUseModulesWithRoot(false);
            notify.invoke(starter);
            assertEquals(1, exits[0]);
        }
    }

    @Test public void survivingModuleReportsExitToReplacementService() throws Exception {
        for (String module : Arrays.asList("dnsCryptThread", "torThread", "itpdThread")) {
            for (int notificationTime = 0; notificationTime < 3; notificationTime++) {
                try (Fixture original = new Fixture()) {
                    App.getInstance().setAppForeground(false);
                    original.evaluate(module.equals("dnsCryptThread") ? RUNNING : STOPPED,
                            module.equals("torThread") ? RUNNING : STOPPED,
                            module.equals("itpdThread") ? RUNNING : STOPPED, STOPPED, VPN_MODE);
                    original.enableExitChecks();
                    ModulesStarterHelper starter = new ModulesStarterHelper(
                            InstrumentationRegistry.getInstrumentation().getTargetContext(), null);
                    starter.moduleExitObserver = original.exitObserver;
                    Method notify = ModulesStarterHelper.class.getDeclaredMethod("notifyModuleExit");
                    notify.setAccessible(true);
                    CountDownLatch requestExit = new CountDownLatch(1);
                    CountDownLatch notified = new CountDownLatch(1);
                    CountDownLatch finish = new CountDownLatch(1);
                    Thread moduleThread = new Thread(() -> {
                        try {
                            requestExit.await();
                            notify.invoke(starter);
                            notified.countDown();
                            finish.await();
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                    }, module);
                    Fixture.field(module).set(null, moduleThread);
                    moduleThread.start();
                    try {
                        if (notificationTime == 0) {
                            requestExit.countDown();
                            assertTrue(notified.await(5, TimeUnit.SECONDS));
                        }
                        original.stopExitChecks();
                        Field listener = ModuleExitObserver.class.getDeclaredField("listener");
                        listener.setAccessible(true);
                        assertNull(listener.get(original.exitObserver));
                        if (notificationTime == 1) {
                            requestExit.countDown();
                            assertTrue(notified.await(5, TimeUnit.SECONDS));
                        }
                        try (Fixture replacement = new Fixture(original.exitObserver)) {
                            replacement.evaluate(module.equals("dnsCryptThread") ? RUNNING : STOPPED,
                                    module.equals("torThread") ? RUNNING : STOPPED,
                                    module.equals("itpdThread") ? RUNNING : STOPPED, STOPPED, VPN_MODE);
                            Fixture.field(module).set(null, moduleThread);
                            replacement.enableExitChecks();
                            original.stopExitChecks();
                            assertSame(replacement.service, listener.get(original.exitObserver));
                            requestExit.countDown();
                            assertTrue(notified.await(5, TimeUnit.SECONDS));
                            finish.countDown();
                            moduleThread.join(5000);
                            assertFalse(moduleThread.isAlive());
                            assertTrue(original.exitChecks.awaitTermination(5, TimeUnit.SECONDS));
                            replacement.exitChecks.submit(() -> {}).get(5, TimeUnit.SECONDS);
                            assertEquals(STOPPED, replacement.status.getDnsCryptState());
                            assertEquals(STOPPED, replacement.status.getTorState());
                            assertEquals(STOPPED, replacement.status.getItpdState());
                            assertEquals(1000, replacement.service.timerPeriod);
                            assertEquals(0, original.service.timerPeriod);
                        }
                        assertNull(listener.get(original.exitObserver));
                    } finally {
                        requestExit.countDown();
                        finish.countDown();
                        moduleThread.join(5000);
                    }
                }
            }
        }
    }
}
