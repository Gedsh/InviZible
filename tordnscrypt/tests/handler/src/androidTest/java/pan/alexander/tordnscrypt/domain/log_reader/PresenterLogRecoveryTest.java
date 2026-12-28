package pan.alexander.tordnscrypt.domain.log_reader;

import static org.junit.Assert.*;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.*;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.PROXY_MODE;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CONNECTION_LOGS;

import android.app.Activity;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.Menu;
import android.view.MenuItem;
import android.view.Window;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentPresenter;
import pan.alexander.tordnscrypt.dnscrypt_fragment.DNSCryptFragmentView;
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.itpd_fragment.ITPDFragmentPresenter;
import pan.alexander.tordnscrypt.itpd_fragment.ITPDFragmentView;
import pan.alexander.tordnscrypt.modules.ModulesAux;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.MainActivity;
import pan.alexander.tordnscrypt.R;
import pan.alexander.tordnscrypt.tor_fragment.TorFragmentPresenter;
import pan.alexander.tordnscrypt.tor_fragment.TorFragmentView;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;

/** Exercises actual presenters without launching modules, activities or VPN services. */
@RunWith(AndroidJUnit4.class)
public final class PresenterLogRecoveryTest {
    private static final LogDataModel EMPTY = new LogDataModel(false, false, -1, "", 0);

    private static final class TestActivity extends MainActivity {
        int menuRefreshes;
        final List<String> moduleActions = new ArrayList<>();
        boolean identityVisible;
        private final Window window;
        TestActivity(Context context) {
            attachBaseContext(context);
            window = new Dialog(context, R.style.AppTheme).getWindow();
        }
        @Override public Window getWindow() { return window; }
        @Override public Object getSystemService(String name) { return getBaseContext().getSystemService(name); }
        @Override public ComponentName startService(Intent intent) {
            moduleActions.add(intent.getAction());
            return null;
        }
        @Override public ComponentName startForegroundService(Intent intent) {
            moduleActions.add(intent.getAction());
            return null;
        }
        @Override public void invalidateMenu() {
            menuRefreshes++;
            MenuItem item = (MenuItem) Proxy.newProxyInstance(MenuItem.class.getClassLoader(),
                    new Class<?>[]{MenuItem.class}, (proxy, method, args) -> {
                        if (method.getName().equals("setVisible")) {
                            identityVisible = (Boolean) args[0];
                            return proxy;
                        }
                        throw new AssertionError(method.getName());
                    });
            Menu menu = (Menu) Proxy.newProxyInstance(Menu.class.getClassLoader(),
                    new Class<?>[]{Menu.class}, (proxy, method, args) -> {
                        if (method.getName().equals("findItem")) return item;
                        throw new AssertionError(method.getName());
                    });
            try {
                java.lang.reflect.Method prepare = MainActivity.class.getDeclaredMethod("showNewTorIdentityIcon", Menu.class);
                prepare.setAccessible(true);
                prepare.invoke(this, menu);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ModulesStatus status = ModulesStatus.getInstance();
        final ModuleState dns = status.getDnsCryptState(), tor = status.getTorState(), itpd = status.getItpdState();
        final OperationMode mode = status.getMode();
        final boolean dnsReady = status.isDnsCryptReady(), torReady = status.isTorReady(), itpdReady = status.isItpdReady();
        final boolean savedDns = ModulesAux.isDnsCryptSavedStateRunning();
        final boolean savedTor = ModulesAux.isTorSavedStateRunning();
        final boolean savedItpd = ModulesAux.isITPDSavedStateRunning();
        final Set<String> subscriptions = new HashSet<>();
        final int kind;
        final Object presenter;
        final Class<?> presenterClass;
        final SharedPreferences preferences;
        int stoppedUpdates;
        int renderedLogs;
        int statusText;
        boolean indeterminate;
        boolean startButtonEnabled;
        final TestActivity menuActivity;

        Fixture(int kind) {
            this.kind = kind;
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            preferences = context.getSharedPreferences("presenter-recovery-test", Context.MODE_PRIVATE);
            assertTrue(preferences.edit().clear().putBoolean(CONNECTION_LOGS, false).commit());
            status.setMode(PROXY_MODE);
            status.setDnsCryptState(STOPPED); status.setTorState(STOPPED); status.setItpdState(STOPPED);
            status.setDnsCryptReady(false); status.setTorReady(false); status.setItpdReady(false);
            ModulesAux.saveDNSCryptStateRunning(false); ModulesAux.saveTorStateRunning(false);
            ModulesAux.saveITPDStateRunning(false);
            TestActivity[] activity = new TestActivity[1];
            onMain(() -> activity[0] = new TestActivity(context));
            menuActivity = activity[0];
            if (kind == 0) {
                DNSCryptFragmentPresenter p = new DNSCryptFragmentPresenter(view(DNSCryptFragmentView.class, activity[0])) {
                    @Override public boolean isDNSCryptInstalled() { return true; }
                    @Override public void setDnsCryptStopped() {
                        stoppedUpdates++;
                        super.setDnsCryptStopped();
                    }
                };
                p.dnsCryptInteractor = () -> interactor(DNSCryptInteractorInterface.class);
                p.connectionRecordsInteractor = () -> interactor(ConnectionLogRecordsInteractor.class);
                p.defaultPreferences = () -> preferences;
                p.preferenceRepository = () -> (PreferenceRepository) Proxy.newProxyInstance(
                        PreferenceRepository.class.getClassLoader(), new Class[]{PreferenceRepository.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("getBoolPreference")) {
                                return true;
                            }
                            throw new AssertionError(method.getName());
                        });
                presenter = p; presenterClass = DNSCryptFragmentPresenter.class;
            } else if (kind == 1) {
                TorFragmentPresenter p = new TorFragmentPresenter(view(TorFragmentView.class, activity[0])) {
                    @Override public boolean isTorInstalled() { return true; }
                    @Override public void setTorStopped() {
                        stoppedUpdates++;
                        super.setTorStopped();
                    }
                };
                p.torInteractor = () -> interactor(TorInteractorInterface.class);
                presenter = p; presenterClass = TorFragmentPresenter.class;
            } else {
                ITPDFragmentPresenter p = new ITPDFragmentPresenter(view(ITPDFragmentView.class, activity[0])) {
                    @Override public boolean isITPDInstalled() { return true; }
                    @Override public void setITPDStopped() {
                        stoppedUpdates++;
                        super.setITPDStopped();
                    }
                };
                p.itpdInteractor = () -> interactor(ITPDInteractorInterface.class);
                presenter = p; presenterClass = ITPDFragmentPresenter.class;
            }
        }

        static void onMain(Runnable action) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
        }

        <T> T view(Class<T> type, Activity activity) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type},
                    (proxy, method, args) -> {
                        if (method.getName().equals("getFragmentActivity")) return activity;
                        if (method.getName().equals("setDNSCryptStatus")
                                || method.getName().equals("setTorStatus")
                                || method.getName().equals("setITPDStatus")) {
                            if (args[0] instanceof Integer) {
                                statusText = (Integer) args[0];
                            }
                        }
                        if (method.getName().endsWith("ProgressBarIndeterminate")) {
                            indeterminate = (Boolean) args[0];
                        }
                        if (method.getName().endsWith("StartButtonEnabled")) {
                            startButtonEnabled = (Boolean) args[0];
                        }
                        if ((method.getName().equals("setDNSCryptLogViewText")
                                || method.getName().equals("setTorLogViewText")
                                || method.getName().equals("setITPDInfoLogText"))
                                && args != null && args.length == 1) renderedLogs++;
                        return null;
                    }));
        }

        <T> T interactor(Class<T> type) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if (name.startsWith("add")) subscriptions.add(name.substring(3));
                        else if (name.startsWith("remove")) subscriptions.remove(name.substring(6));
                        else throw new AssertionError("Unexpected method " + name);
                        return null;
                    }));
        }

        void invoke(String name) {
            onMain(() -> {
                try { presenterClass.getMethod(name).invoke(presenter); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
        }

        void state(ModuleState state) {
            if (kind == 0) status.setDnsCryptState(state);
            else if (kind == 1) status.setTorState(state);
            else status.setItpdState(state);
        }

        ModuleState state() {
            return kind == 0 ? status.getDnsCryptState()
                    : kind == 1 ? status.getTorState() : status.getItpdState();
        }

        boolean savedRunning() {
            return kind == 0 ? ModulesAux.isDnsCryptSavedStateRunning()
                    : kind == 1 ? ModulesAux.isTorSavedStateRunning() : ModulesAux.isITPDSavedStateRunning();
        }

        void savedRunning(boolean running) {
            if (kind == 0) {
                ModulesAux.saveDNSCryptStateRunning(running);
            } else if (kind == 1) {
                ModulesAux.saveTorStateRunning(running);
            } else {
                ModulesAux.saveITPDStateRunning(running);
            }
        }

        void assertSystemStopReported() {
            assertEquals(Collections.singletonList("pan.alexander.tordnscrypt.action.UPDATE_MODULES_STATUS"),
                    menuActivity.moduleActions);
            assertFalse(savedRunning());
        }

        void emptyUpdate() {
            logUpdate(EMPTY);
        }

        void logUpdate(LogDataModel data) {
            onMain(() -> {
                if (kind == 0) ((DNSCryptFragmentPresenter) presenter).onDNSCryptLogUpdated(data);
                else if (kind == 1) ((TorFragmentPresenter) presenter).onTorLogUpdated(data);
                else ((ITPDFragmentPresenter) presenter).onITPDLogUpdated(data);
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }

        void assertSubscribed() { assertEquals(kind == 2 ? 2 : 1, subscriptions.size()); }

        int startingText() {
            return kind == 0 ? R.string.tvDNSStarting : kind == 1 ? R.string.tvTorStarting : R.string.tvITPDStarting;
        }

        int stoppingText() {
            return kind == 0 ? R.string.tvDNSStopping : kind == 1 ? R.string.tvTorStopping : R.string.tvITPDStopping;
        }

        int stoppedText() {
            return kind == 0 ? R.string.tvDNSStop : kind == 1 ? R.string.tvTorStop : R.string.tvITPDStop;
        }

        String stopAction() {
            return "pan.alexander.tordnscrypt.action.STOP_" + (kind == 0 ? "DNSCRYPT" : kind == 1 ? "TOR" : "ITPD");
        }

        @Override public void close() {
            invoke("onStop");
            assertTrue(subscriptions.isEmpty());
            status.setDnsCryptState(dns); status.setTorState(tor); status.setItpdState(itpd);
            status.setDnsCryptReady(dnsReady); status.setTorReady(torReady); status.setItpdReady(itpdReady);
            status.setMode(mode);
            ModulesAux.saveDNSCryptStateRunning(savedDns); ModulesAux.saveTorStateRunning(savedTor);
            ModulesAux.saveITPDStateRunning(savedItpd);
            assertTrue(preferences.edit().clear().commit());
        }
    }

    @Test public void savedRunningFlagsDoNotOverrideTheCurrentInactiveState() {
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState initial : new ModuleState[]{UNDEFINED, STOPPED, STOPPING, FAULT}) {
                for (boolean ready : new boolean[]{false, true}) {
                    try (Fixture f = new Fixture(kind)) {
                        ModulesAux.saveDNSCryptStateRunning(true);
                        ModulesAux.saveTorStateRunning(true);
                        ModulesAux.saveITPDStateRunning(true);
                        f.status.setDnsCryptReady(ready);
                        f.status.setTorReady(ready);
                        f.status.setItpdReady(ready);
                        f.state(initial);
                        f.invoke("onStart");
                        int expected = initial == STOPPING ? f.stoppingText()
                                : initial == FAULT ? R.string.wrong : f.stoppedText();
                        assertEquals("Presenter " + kind + " restored a stale status for " + initial,
                                expected, f.statusText);
                        assertEquals(initial == STOPPING, f.indeterminate);
                        assertEquals(initial, f.state());
                        assertTrue(ModulesAux.isDnsCryptSavedStateRunning());
                        assertTrue(ModulesAux.isTorSavedStateRunning());
                        assertTrue(ModulesAux.isITPDSavedStateRunning());
                        assertTrue(f.menuActivity.moduleActions.isEmpty());
                    }
                }
            }
        }
    }

    @Test public void oldBootstrapLogsCannotStartAnUninitializedDisplay() {
        for (int kind = 0; kind < 3; kind++) {
            try (Fixture f = new Fixture(kind)) {
                ModulesAux.saveDNSCryptStateRunning(true);
                ModulesAux.saveTorStateRunning(true);
                ModulesAux.saveITPDStateRunning(true);
                f.state(UNDEFINED);
                f.invoke("onStart");
                f.logUpdate(new LogDataModel(false, false, 75, "Old bootstrap progress", 1));
                f.logUpdate(new LogDataModel(true, false, 100, "Old bootstrap success", 2));
                assertTrue(f.menuActivity.moduleActions.isEmpty());
                assertTrue(f.savedRunning());
                f.state(STOPPED);
                f.emptyUpdate();
                assertEquals(f.stoppedText(), f.statusText);
                assertFalse(f.indeterminate);
                assertEquals(STOPPED, f.state());
                f.assertSystemStopReported();
            }
        }
    }

    @Test public void stopBeforeFirstLogUpdateClearsInitialActiveDisplay() {
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState initial : new ModuleState[]{STARTING, RUNNING, RESTARTING, STOPPING}) {
                try (Fixture f = new Fixture(kind)) {
                    f.state(initial);
                    f.invoke("onStart");
                    assertEquals(initial == STOPPING ? f.stoppingText() : f.startingText(), f.statusText);
                    assertTrue(f.indeterminate);
                    f.state(STOPPED);
                    f.emptyUpdate();
                    assertEquals(1, f.stoppedUpdates);
                    assertEquals(f.stoppedText(), f.statusText);
                    assertFalse(f.indeterminate);
                    f.emptyUpdate();
                    assertEquals("Stable stop must be handled once", 1, f.stoppedUpdates);
                }
            }
        }
    }

    @Test public void delayedStartAcknowledgementDoesNotRestoreStoppedDisplay() throws Exception {
        for (int kind = 0; kind < 3; kind++) {
            try (Fixture f = new Fixture(kind)) {
                f.invoke("onStart");
                if (kind == 2) {
                    java.lang.reflect.Field root = ITPDFragmentPresenter.class.getDeclaredField("runI2PDWithRoot");
                    root.setAccessible(true);
                    root.setBoolean(f.presenter, true);
                }
                f.status.setDnsCryptReady(true);
                f.status.setTorReady(true);
                boolean updating = f.status.isContextUIDUpdateRequested();
                try {
                    f.status.setContextUIDUpdateRequested(false);
                    f.invoke("startButtonOnClick");
                } finally {
                    f.status.setContextUIDUpdateRequested(updating);
                }
                assertEquals(Collections.singletonList(f.stopAction().replace(".STOP_", ".START_")),
                        f.menuActivity.moduleActions);
                assertEquals(f.startingText(), f.statusText);
                assertTrue(f.indeterminate);
                f.emptyUpdate();
                assertEquals(f.startingText(), f.statusText);
                assertTrue(f.indeterminate);
                assertEquals(1, f.stoppedUpdates);
                f.state(STARTING);
                f.emptyUpdate();
                f.invoke("stopButtonOnClick");
                f.state(STOPPED);
                f.emptyUpdate();
                assertEquals(f.stoppedText(), f.statusText);
                assertFalse(f.indeterminate);
            }
        }
    }

    @Test public void explicitStopNeverSendsAStartCommand() {
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState initial : ModuleState.values()) {
                try (Fixture f = new Fixture(kind)) {
                    f.state(initial);
                    f.invoke("onStart");
                    boolean updating = f.status.isContextUIDUpdateRequested();
                    try {
                        f.status.setContextUIDUpdateRequested(true);
                        f.invoke("stopButtonOnClick");
                    } finally {
                        f.status.setContextUIDUpdateRequested(updating);
                    }
                    if (initial == STOPPED || initial == STOPPING) {
                        assertTrue(f.menuActivity.moduleActions.isEmpty());
                    } else {
                        assertEquals(Collections.singletonList(f.stopAction()), f.menuActivity.moduleActions);
                    }
                }
            }
        }
    }

    @Test public void toggleStopsActiveAndTransitionalModules() {
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState initial : new ModuleState[]{STARTING, RUNNING, RESTARTING, STOPPING}) {
                try (Fixture f = new Fixture(kind)) {
                    f.state(initial);
                    f.invoke("onStart");
                    f.invoke("startButtonOnClick");
                    if (initial == STOPPING) {
                        assertTrue(f.menuActivity.moduleActions.isEmpty());
                    } else {
                        assertEquals(Collections.singletonList(f.stopAction()), f.menuActivity.moduleActions);
                    }
                    assertEquals(f.stoppingText(), f.statusText);
                    assertTrue(f.indeterminate);
                    f.state(STOPPED);
                    f.emptyUpdate();
                    assertEquals(f.stoppedText(), f.statusText);
                    assertFalse(f.indeterminate);
                }
            }
        }
    }

    @Test public void delayedStopAcknowledgementPreservesStoppingDisplay() {
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState initial : new ModuleState[]{RUNNING, STARTING, RESTARTING, STOPPING}) {
                for (boolean beforeFirstUpdate : new boolean[]{false, true}) {
                    try (Fixture f = new Fixture(kind)) {
                        f.state(initial);
                        f.status.setDnsCryptReady(true);
                        f.status.setTorReady(true);
                        f.status.setItpdReady(true);
                        f.invoke("onStart");
                        if (!beforeFirstUpdate) {
                            f.emptyUpdate();
                        }
                        f.invoke("stopButtonOnClick");
                        f.emptyUpdate();
                        f.emptyUpdate();
                        assertEquals(f.stoppingText(), f.statusText);
                        assertTrue(f.indeterminate);
                        assertFalse(f.startButtonEnabled);
                        f.state(STOPPING);
                        f.emptyUpdate();
                        assertEquals(f.stoppingText(), f.statusText);
                        f.state(STOPPED);
                        f.emptyUpdate();
                        assertEquals(f.stoppedText(), f.statusText);
                        assertFalse(f.indeterminate);
                        assertTrue(f.startButtonEnabled);
                    }
                }
            }
        }
    }

    @Test public void explicitStopAfterExitReconcilesTheDisplayWithoutRestarting() {
        for (int kind = 0; kind < 3; kind++) {
            try (Fixture f = new Fixture(kind)) {
                f.state(RUNNING);
                f.invoke("onStart");
                f.state(STOPPED);
                f.invoke("stopButtonOnClick");
                assertTrue(f.menuActivity.moduleActions.isEmpty());
                assertEquals(f.stoppedText(), f.statusText);
                assertFalse(f.indeterminate);
            }
        }
    }

    @Test public void openingStoppedOrFaultedModulesSubscribesUntilInterfaceCloses() {
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState state : new ModuleState[]{STOPPED, FAULT, UNDEFINED}) {
                try (Fixture f = new Fixture(kind)) {
                    f.state(state);
                    f.invoke("onStart");
                    f.assertSubscribed();
                    f.emptyUpdate();
                    f.assertSubscribed();
                }
            }
        }
    }

    @Test public void emptyUpdatesObserveStopAndRecoveryWithoutDetaching() {
        for (int kind = 0; kind < 3; kind++) {
            try (Fixture f = new Fixture(kind)) {
                f.invoke("onStart");
                f.assertSubscribed();
                f.state(STARTING);
                f.emptyUpdate();
                f.state(RUNNING);
                f.emptyUpdate();
                f.assertSubscribed();
                f.state(STOPPED);
                f.emptyUpdate();
                assertEquals(2, f.stoppedUpdates);
                f.emptyUpdate();
                assertEquals("Stable stop must be handled once", 2, f.stoppedUpdates);
                f.assertSubscribed();
                f.state(STARTING);
                f.emptyUpdate();
                f.state(RUNNING);
                f.emptyUpdate();
                f.assertSubscribed();
            }
        }
    }

    @Test public void uninitializedUpdatesPreserveSavedRecoveryState() {
        for (int kind = 0; kind < 3; kind++) {
            try (Fixture f = new Fixture(kind)) {
                ModulesAux.saveDNSCryptStateRunning(true); ModulesAux.saveTorStateRunning(true);
                ModulesAux.saveITPDStateRunning(true);
                f.state(UNDEFINED);
                f.invoke("onStart");
                f.emptyUpdate();
                f.emptyUpdate();
                assertTrue(ModulesAux.isDnsCryptSavedStateRunning());
                assertTrue(ModulesAux.isTorSavedStateRunning());
                assertTrue(ModulesAux.isITPDSavedStateRunning());
                assertTrue(f.menuActivity.moduleActions.isEmpty());
                int beforeStop = f.stoppedUpdates;
                f.state(STOPPED);
                f.emptyUpdate();
                assertEquals(beforeStop + 1, f.stoppedUpdates);
                f.assertSystemStopReported();
                f.emptyUpdate();
                f.emptyUpdate();
                assertEquals("System stop must be handled once", beforeStop + 1, f.stoppedUpdates);
                f.assertSystemStopReported();
                f.assertSubscribed();
            }
        }
    }

    @Test public void openingStoppedModulesReportsOnlyPreviouslyRunningModulesOnce() {
        for (int kind = 0; kind < 3; kind++) {
            for (boolean wasRunning : new boolean[]{false, true}) {
                try (Fixture f = new Fixture(kind)) {
                    f.savedRunning(wasRunning);
                    f.invoke("onStart");
                    assertEquals(f.stoppedText(), f.statusText);
                    assertFalse(f.indeterminate);
                    int beforeUpdate = f.stoppedUpdates;
                    f.emptyUpdate();
                    assertEquals(beforeUpdate + (wasRunning ? 1 : 0), f.stoppedUpdates);
                    if (wasRunning) {
                        f.assertSystemStopReported();
                    } else {
                        assertTrue(f.menuActivity.moduleActions.isEmpty());
                    }
                    assertFalse(f.savedRunning());
                    f.emptyUpdate();
                    assertEquals(beforeUpdate + (wasRunning ? 1 : 0), f.stoppedUpdates);
                    assertEquals(wasRunning ? 1 : 0, f.menuActivity.moduleActions.size());
                }
            }
        }
    }

    @Test public void identicalLogContentIsRenderedAgainAfterStopOrFault() {
        LogDataModel data = new LogDataModel(false, false, -1, "same log content", 1);
        for (int kind = 0; kind < 3; kind++) {
            for (ModuleState terminal : new ModuleState[]{STOPPED, FAULT}) {
                try (Fixture f = new Fixture(kind)) {
                    f.invoke("onStart");
                    f.state(RUNNING);
                    f.logUpdate(data);
                    assertEquals(1, f.renderedLogs);
                    f.state(terminal);
                    f.emptyUpdate();
                    f.state(RUNNING);
                    f.logUpdate(data);
                    assertEquals("Presenter " + kind + " did not redraw after " + terminal, 2, f.renderedLogs);
                    f.assertSubscribed();
                }
            }
        }
    }

    @Test public void torStateChangesRefreshIdentityMenuWithoutBootstrapOrRotation() {
        try (Fixture f = new Fixture(1)) {
            f.invoke("onStart");
            Fixture.onMain(f.menuActivity::invalidateMenu);
            assertFalse(f.menuActivity.identityVisible);
            for (ModuleState state : new ModuleState[]{STARTING, RUNNING, RESTARTING, STOPPING, FAULT, STOPPED}) {
                int previous = f.menuActivity.menuRefreshes;
                f.state(state);
                f.emptyUpdate();
                assertTrue("No menu refresh for " + state, f.menuActivity.menuRefreshes > previous);
                assertEquals("Identity visibility for " + state,
                        state != FAULT && state != STOPPED, f.menuActivity.identityVisible);
                int refreshed = f.menuActivity.menuRefreshes;
                f.emptyUpdate();
                assertEquals("Unchanged state needlessly refreshed the menu", refreshed, f.menuActivity.menuRefreshes);
            }
        }
    }

    @Test public void openingReadyTorRefreshesIdentityMenuWithoutBootstrapCallback() {
        try (Fixture f = new Fixture(1)) {
            Fixture.onMain(f.menuActivity::invalidateMenu);
            f.state(RUNNING);
            f.status.setTorReady(true);
            int previous = f.menuActivity.menuRefreshes;
            f.invoke("onStart");
            assertTrue(f.menuActivity.menuRefreshes > previous);
            assertTrue(f.menuActivity.identityVisible);
        }
    }

    @Test public void identicalTorLogsStillRefreshIdentityMenuWhenStateChanges() {
        try (Fixture f = new Fixture(1)) {
            f.invoke("onStart");
            LogDataModel data = new LogDataModel(false, false, -1, "unchanged log content", 1);
            f.logUpdate(data);
            for (ModuleState state : new ModuleState[]{STARTING, RUNNING, FAULT}) {
                int previous = f.menuActivity.menuRefreshes;
                f.state(state);
                f.logUpdate(data);
                assertTrue("Identical logs hid state change to " + state,
                        f.menuActivity.menuRefreshes > previous);
                assertEquals(state != FAULT, f.menuActivity.identityVisible);
            }
        }
    }

    @Test public void dnsSubscriptionOnlyTracksModuleOutputRegardlessOfConnectionLogging() {
        for (boolean enabled : new boolean[]{false, true}) {
            try (Fixture f = new Fixture(0)) {
                f.status.setMode(OperationMode.VPN_MODE);
                assertTrue(f.preferences.edit().putBoolean(CONNECTION_LOGS, enabled).commit());
                f.invoke("onStart");
                assertEquals(1, f.subscriptions.size());
            }
        }
    }
}
