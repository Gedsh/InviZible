/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.tor_fragment;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.Html;
import android.text.Spanned;
import android.view.ScaleGestureDetector;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import dagger.Lazy;
import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.MainActivity;
import pan.alexander.tordnscrypt.R;
import pan.alexander.tordnscrypt.TopFragment;
import pan.alexander.tordnscrypt.dialogs.NotificationDialogFragment;
import pan.alexander.tordnscrypt.dialogs.NotificationHelper;
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractorImpl;
import pan.alexander.tordnscrypt.domain.connection_records.ConnectionLogRecordsInteractor;
import pan.alexander.tordnscrypt.domain.log_reader.TorInteractorInterface;
import pan.alexander.tordnscrypt.domain.connection_checker.OnInternetConnectionCheckedListener;
import pan.alexander.tordnscrypt.domain.log_reader.LogDataModel;
import pan.alexander.tordnscrypt.domain.log_reader.tor.OnTorLogUpdatedListener;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesAux;
import pan.alexander.tordnscrypt.modules.ModulesKiller;
import pan.alexander.tordnscrypt.modules.ModulesRunner;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.settings.PathVars;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;
import pan.alexander.tordnscrypt.utils.integrity.Verifier;
import pan.alexander.tordnscrypt.utils.enums.ModuleState;
import pan.alexander.tordnscrypt.utils.workers.UpdateIPsManager;
import pan.alexander.tordnscrypt.vpn.service.ServiceVPNHelper;

import static pan.alexander.tordnscrypt.TopFragment.TOP_BROADCAST;
import static pan.alexander.tordnscrypt.di.SharedPreferencesModule.DEFAULT_PREFERENCES_NAME;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.logger.Logger.logi;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.FAULT;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.RESTARTING;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.STARTING;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPING;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.UNDEFINED;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.PREVENT_DNS_LEAKS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.TOR_OUTBOUND_PROXY;

import javax.inject.Inject;
import javax.inject.Named;

public class TorFragmentPresenter implements TorFragmentPresenterInterface,
        OnTorLogUpdatedListener, OnInternetConnectionCheckedListener {

    @Inject
    public Lazy<ConnectionCheckerInteractorImpl> checkConnectionInteractor;
    @Inject
    @Named(DEFAULT_PREFERENCES_NAME)
    public Lazy<SharedPreferences> defaultPreferences;
    @Inject
    public Lazy<PreferenceRepository> preferenceRepository;
    @Inject
    public Lazy<TorInteractorInterface> torInteractor;
    @Inject
    public Lazy<ConnectionLogRecordsInteractor> connectionRecordsInteractor;
    @Inject
    public CoroutineExecutor executor;
    @Inject
    public Lazy<Verifier> verifierLazy;
    @Inject
    public Lazy<PathVars> pathVars;
    @Inject
    public Lazy<UpdateIPsManager> updateIPsManager;

    public TorFragmentView view;

    private final ModulesStatus modulesStatus = ModulesStatus.getInstance();
    private ModuleState fixedModuleState = STOPPED;
    private boolean stateRefreshPending;
    private Context context;

    private volatile boolean torLogAutoScroll = true;

    private ScaleGestureDetector scaleGestureDetector;

    private volatile LogDataModel savedLogData = null;
    private volatile int savedLinesLength;
    private boolean fixedTorReady;
    private boolean fixedTorError;



    public TorFragmentPresenter(TorFragmentView view) {
        App.getInstance()
                .getSubcomponentsManager()
                .initLogReaderDaggerSubcomponent()
                .inject(this);
        this.view = view;
    }

    public void onStart() {
        if (!isActive()) {
            return;
        }

        context = view.getFragmentActivity();

        if (isTorInstalled()) {
            setTorInstalled(true);

            ModuleState currentModuleState = modulesStatus.getTorState();
            stateRefreshPending = currentModuleState != STOPPED && currentModuleState != UNDEFINED;

            if (currentModuleState == RUNNING) {
                if (isTorReady()) {
                    setTorRunning();
                    setTorProgressBarIndeterminate(false);
                    setFixedReadyState(true);
                    setFixedErrorState(false);
                } else {
                    setTorStarting();
                    setTorProgressBarIndeterminate(true);
                }
            } else if (currentModuleState == STARTING || currentModuleState == RESTARTING) {
                setTorStarting();
                setTorProgressBarIndeterminate(true);
            } else if (currentModuleState == STOPPING) {
                setTorStopping();
                setTorProgressBarIndeterminate(true);
            } else if (currentModuleState == FAULT) {
                setTorSomethingWrong();
                setTorProgressBarIndeterminate(false);
            } else if (currentModuleState == STOPPED || currentModuleState == UNDEFINED) {
                setTorProgressBarIndeterminate(false);
                if (currentModuleState == UNDEFINED) {
                    displayTorStopped();
                } else {
                    setTorStopped();
                }
            }

            displayLog();
        } else {
            setTorInstalled(false);
        }

        refreshNewTorIdentityIcon();
        registerZoomGestureDetector();
    }

    public void onStop() {

        if (view == null) {
            return;
        }

        if (!view.getFragmentActivity().isChangingConfigurations()) {
            stopDisplayLog();

            fixedModuleState = STOPPED;
            stateRefreshPending = false;
            torLogAutoScroll = true;
            scaleGestureDetector = null;
            savedLogData = null;
            savedLinesLength = 0;
            fixedTorReady = false;
            fixedTorError = false;
        }

        view = null;
    }

    @Override
    public boolean isTorInstalled() {
        return preferenceRepository.get().getBoolPreference("Tor Installed");
    }

    private void setTorInstalled(boolean installed) {
        if (!isActive()) {
            return;
        }

        if (installed) {
            setTorStartButtonEnabled(true);
        } else {
            view.setTorStatus(R.string.tvTorNotInstalled, R.color.textModuleStatusColorAlert);
        }
    }

    private void setTorStarting(int percents) {
        if (isActive()) {
            view.setTorStatus(context.getText(R.string.tvTorConnecting) + " " + percents + "%", R.color.textModuleStatusColorStarting);
        }
    }

    private void setTorStarting() {
        if (isActive()) {
            view.setTorStatus(R.string.tvTorStarting, R.color.textModuleStatusColorStarting);
        }
    }

    private void setTorRunning() {
        if (isActive()) {
            view.setTorStatus(R.string.tvTorRunning, R.color.textModuleStatusColorRunning);
            view.setStartButtonText(R.string.btnTorStop);
        }
    }

    private void setTorStopping() {
        if (isActive()) {
            view.setTorStatus(R.string.tvTorStopping, R.color.textModuleStatusColorStopping);
        }
    }

    @Override
    public void setTorStopped() {
        if (!isActive()) {
            return;
        }

        updateIPsManager.get().stopRefreshTorUnlockIPs();

        displayTorStopped();
    }

    private void displayTorStopped() {
        view.setTorStatus(R.string.tvTorStop, R.color.textModuleStatusColorStopped);
        view.setStartButtonText(R.string.btnTorStart);
        view.setTorLogViewText();

        setFixedReadyState(false);
        setFixedErrorState(false);

        refreshNewTorIdentityIcon();
    }

    @Override
    public void setTorSomethingWrong() {
        if (isActive()) {
            view.setTorStatus(R.string.wrong, R.color.textModuleStatusColorAlert);
            modulesStatus.setTorState(FAULT);
            refreshNewTorIdentityIcon();
        }
    }

    @Override
    public void refreshTorState() {

        if (!isActive()) {
            return;
        }

        ModuleState currentModuleState = modulesStatus.getTorState();
        boolean stoppedBySystem = currentModuleState == STOPPED && ModulesAux.isTorSavedStateRunning();

        if (currentModuleState == UNDEFINED
                || !stateRefreshPending && currentModuleState == fixedModuleState && !stoppedBySystem) {
            return;
        }

        if (currentModuleState == RUNNING || currentModuleState == STARTING) {

            if (isFixedReadyState()) {
                setTorRunning();
                setTorProgressBarIndeterminate(false);
            } else {
                setTorStarting();
                setTorProgressBarIndeterminate(true);
            }

            ServiceVPNHelper.prepareVPNServiceIfRequired(view.getFragmentActivity(), modulesStatus);

            setTorStartButtonEnabled(true);

            ModulesAux.saveTorStateRunning(true);

            view.setStartButtonText(R.string.btnTorStop);
        } else if (currentModuleState == RESTARTING) {
            setTorStarting();
            setTorProgressBarIndeterminate(true);
            setFixedReadyState(false);
        } else if (currentModuleState == STOPPING) {
            setTorStopping();
            setTorProgressBarIndeterminate(true);
        } else if (currentModuleState == FAULT) {
            savedLogData = null;
            savedLinesLength = 0;
            setTorSomethingWrong();
            setTorProgressBarIndeterminate(false);
            setFixedReadyState(false);
        } else if (currentModuleState == STOPPED) {
            savedLogData = null;
            savedLinesLength = 0;

            if (stoppedBySystem) {
                setTorStoppedBySystem();
            } else {
                setTorStopped();
            }

            setTorProgressBarIndeterminate(false);

            ModulesAux.saveTorStateRunning(false);

            setTorStartButtonEnabled(true);
        }

        fixedModuleState = currentModuleState;
        stateRefreshPending = false;
        refreshNewTorIdentityIcon();
    }

    private void setTorStoppedBySystem() {

        setTorStopped();

        if (isActive()) {

            modulesStatus.setTorState(STOPPED);

            ModulesAux.requestModulesStatusUpdate(context);

            FragmentManager fragmentManager = view.getFragmentFragmentManager();
            if (fragmentManager != null) {
                DialogFragment notification = NotificationDialogFragment.newInstance(R.string.helper_tor_stopped);
                notification.show(fragmentManager, "NotificationDialogFragment");
            }

            loge(context.getString(R.string.helper_tor_stopped));
        }

    }

    @Override
    public synchronized void displayLog() {

        torInteractor.get().addOnTorLogUpdatedListener(this);

        savedLogData = null;

        savedLinesLength = 0;

        checkConnectionInteractor.get().addListener(this);
    }

    @Override
    public void stopDisplayLog() {
        if (torInteractor != null) {
            torInteractor.get().removeOnTorLogUpdatedListener(this);
        }

        savedLogData = null;

        savedLinesLength = 0;

        checkConnectionInteractor.get().removeListener(this);
    }

    @Override
    public void onTorLogUpdated(@NonNull LogDataModel torLogData) {
        final String lastLines = torLogData.getLines();
        int linesLength = lastLines.length();

        if (lastLines.isEmpty()
                || torLogData.equals(savedLogData) && savedLinesLength == linesLength) {
            if (isActive()) {
                view.getFragmentActivity().runOnUiThread(() -> {
                    if (isActive()) {
                        refreshTorState();
                    }
                });
            }
            return;
        }

        Spanned htmlText = Html.fromHtml(lastLines);

        if (!isActive() || htmlText == null) {
            return;
        }

        view.getFragmentActivity().runOnUiThread(() -> {

            if (!isActive()) {
                return;
            }

            if (savedLinesLength != linesLength && torLogAutoScroll) {
                view.setTorLogViewText(htmlText);
                view.scrollTorLogViewToBottom();

                savedLinesLength = linesLength;
            }

            if (torLogData.equals(savedLogData)) {
                refreshTorState();
                return;
            }

            savedLogData = torLogData;

            if (isFixedReadyState() && !isTorReady() && !isUseModulesWithRoot()) {
                setFixedReadyState(false);
            }

            torStartingSuccessfully(torLogData);

            if (torLogData.getStartedWithError()) {
                torStartingWithError(torLogData);
            }

            refreshTorState();

        });
    }

    private void torStartingSuccessfully(LogDataModel logData) {

        if (isFixedReadyState() || !isActive()) {
            return;
        }

        int percents = logData.getPercents();

        if (!logData.getStartedSuccessfully()) {

            if (percents < 0) {
                return;
            }

            if (modulesStatus.getTorState() == STOPPED
                    || modulesStatus.getTorState() == STOPPING
                    || modulesStatus.getTorState() == UNDEFINED) {
                return;
            }

            setTorProgressBarPercents(percents);

            setTorStarting(percents);

        } else if (modulesStatus.getTorState() == RUNNING) {

            setTorProgressBarIndeterminate(false);

            setTorRunning();

            displayLog();

            setFixedReadyState(true);
            setFixedErrorState(false);
        }
    }

    private void torStartingWithError(LogDataModel logData) {
        if (isFixedReadyState() || isFixedErrorState() || !isActive()) {
            return;
        }

        FragmentManager fragmentManager = view.getFragmentFragmentManager();
        if (fragmentManager == null) {
            return;
        }

        loge("Problem bootstrapping Tor: " + logData.getLines());

        if (defaultPreferences.get().getBoolean(TOR_OUTBOUND_PROXY, false)) {
            showCheckProxyMessage(fragmentManager);
        } else {
            showUseBridgesMessage(fragmentManager);
        }

        setFixedErrorState(true);
    }

    private void showCheckProxyMessage(FragmentManager fragmentManager) {
        NotificationHelper notificationHelper = NotificationHelper.setHelperMessage(
                context, context.getString(R.string.helper_tor_check_proxy), "helper_tor_check_proxy");
        if (notificationHelper != null) {
            notificationHelper.show(fragmentManager, NotificationHelper.TAG_HELPER);
        }
    }

    private void showUseBridgesMessage(FragmentManager fragmentManager) {
        NotificationHelper notificationHelper = NotificationHelper.setHelperMessage(
                context, context.getString(R.string.helper_tor_use_bridges), "helper_tor_use_bridges");
        if (notificationHelper != null) {
            notificationHelper.show(fragmentManager, NotificationHelper.TAG_HELPER);
        }
    }

    @Override
    public void onConnectionChecked(boolean available) {
        ModuleState state = modulesStatus.getTorState();
        if (state != STARTING && state != RESTARTING && state != RUNNING) {
            return;
        }

        if (!modulesStatus.isTorReady()) {
            return;
        }

        logi("Tor connection is checked. " + (available ? "Tor ready." : "Tor not ready."));

        if (!available) {
            return;
        }

        /////////////////Check Updates///////////////////////////////////////////////
        if (isActive() && view.getFragmentActivity() instanceof MainActivity) {
            checkInvizibleUpdates((MainActivity) view.getFragmentActivity());
        }

        checkConnectionInteractor.get().removeListener(this);
    }

    private void checkInvizibleUpdates(MainActivity activity) {
        SharedPreferences sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context);
        boolean throughTorUpdate = sharedPreferences.getBoolean("pref_fast through_tor_update", false);
        boolean autoUpdate = sharedPreferences.getBoolean("pref_fast_auto_update", true)
                && !pathVars.get().getAppVersion().startsWith("l")
                && !pathVars.get().getAppVersion().endsWith("p")
                && !pathVars.get().getAppVersion().startsWith("f");

        String lastUpdateResult = preferenceRepository.get().getStringPreference("LastUpdateResult");

        if (autoUpdate &&
                (throughTorUpdate || lastUpdateResult.isEmpty()
                        || lastUpdateResult.equals(context.getString(R.string.update_check_warning_menu)))) {
            FragmentManager fragmentManager = activity.getSupportFragmentManager();
            TopFragment topFragment = (TopFragment) fragmentManager.findFragmentByTag("topFragmentTAG");
            if (topFragment != null) {
                topFragment.checkUpdates(activity);
            }
        }
    }

    @Override
    public void setTorInstalling() {
        if (isActive()) {
            view.setTorStatus(R.string.tvTorInstalling, R.color.textModuleStatusColorInstalling);
        }
    }

    @Override
    public void setTorInstalled() {
        if (isActive()) {
            view.setTorStatus(R.string.tvTorInstalled, R.color.textModuleStatusColorInstalled);
        }
    }

    @Override
    public void setTorStartButtonEnabled(boolean enabled) {
        if (isActive()) {
            view.setTorStartButtonEnabled(enabled);
        }
    }

    @Override
    public void setTorProgressBarIndeterminate(boolean indeterminate) {
        if (isActive()) {
            view.setTorProgressBarIndeterminate(indeterminate);
        }
    }

    private void setTorProgressBarPercents(int percents) {
        view.setTorProgressBarProgress(percents);
    }

    private boolean isTorReady() {
        return modulesStatus.isTorReady();
    }

    public void startButtonOnClick() {

        if (!isActive()) {
            return;
        }

        Activity activity = view.getFragmentActivity();

        if (activity instanceof MainActivity && ((MainActivity) activity).childLockActive) {
            Toast.makeText(activity, activity.getText(R.string.action_mode_dialog_locked), Toast.LENGTH_LONG).show();
            return;
        }


        ModuleState state = modulesStatus.getTorState();
        if (state != STOPPED && state != FAULT && state != UNDEFINED) {
            stopButtonOnClick();
            return;
        }

        setTorStartButtonEnabled(false);

        if (!isActive()) {
            return;
        }

        executor.submit("TorFragmentPresenter verifier", () -> {

            if (!isActive() || activity == null) {
                return null;
            }

            FragmentManager fragmentManager = view.getFragmentFragmentManager();
            if (fragmentManager == null) {
                return null;
            }

            Verifier verifier = verifierLazy.get();
            try {
                String appSign = verifier.getAppSignature();
                String appSignAlt = verifier.getApkSignature();
                if (!verifier.decryptStr(verifier.getWrongSign(), appSign, appSignAlt).equals(TOP_BROADCAST)) {
                    verifier.invalidateSignatureCache();
                    NotificationHelper notificationHelper = NotificationHelper.setHelperMessage(
                            activity, context.getString(R.string.verifier_error), "15");
                    if (notificationHelper != null) {
                        activity.runOnUiThread(() -> notificationHelper.show(fragmentManager, NotificationHelper.TAG_HELPER));
                    }
                }

            } catch (Exception e) {
                verifier.invalidateSignatureCache();
                NotificationHelper notificationHelper = NotificationHelper.setHelperMessage(
                        activity, context.getString(R.string.verifier_error), "18");
                if (notificationHelper != null) {
                    activity.runOnUiThread(() -> notificationHelper.show(fragmentManager, NotificationHelper.TAG_HELPER));
                }
                loge("TorRunFragment fault", e, true);
            }
            return null;
        });

        if (modulesStatus.isContextUIDUpdateRequested() || state == UNDEFINED) {
            Toast.makeText(context, R.string.please_wait, Toast.LENGTH_SHORT).show();
            setTorStartButtonEnabled(true);
            return;
        }

        setTorStarting();
        runTor();
        displayLog();
        setTorProgressBarIndeterminate(true);
    }

    public void stopButtonOnClick() {
        if (!isActive()) {
            return;
        }
        Activity activity = view.getFragmentActivity();
        if (activity instanceof MainActivity && ((MainActivity) activity).childLockActive) {
            Toast.makeText(activity, activity.getText(R.string.action_mode_dialog_locked), Toast.LENGTH_LONG).show();
            return;
        }

        ModuleState state = modulesStatus.getTorState();
        if (state == STOPPED) {
            refreshTorState();
            return;
        }

        fixedModuleState = state;
        stateRefreshPending = false;
        setTorStartButtonEnabled(false);
        setTorStopping();
        setTorProgressBarIndeterminate(true);
        if (state != STOPPING) {
            updateIPsManager.get().stopRefreshTorUnlockIPs();
            stopTor();
        }
    }

    private void runTor() {
        if (isActive()) {
            if (!modulesStatus.isDnsCryptReady()) {
                allowSystemDNS();
            }
            ModulesRunner.runTor(context);
        }
    }

    private void stopTor() {

        if (connectionRecordsInteractor != null && modulesStatus.getDnsCryptState() != RUNNING
                && (modulesStatus.getMode() == VPN_MODE || modulesStatus.getMode() == ROOT_MODE)) {
            connectionRecordsInteractor.get().clearConnectionRecords();
        }

        if (isActive()) {
            ModulesKiller.stopTor(context);
        }
    }

    public void torLogAutoScrollingAllowed(boolean allowed) {
        torLogAutoScroll = allowed;
    }

    private void refreshNewTorIdentityIcon() {
        if (isActive() && view.getFragmentActivity() instanceof MainActivity mainActivity) {
            mainActivity.invalidateMenu();
        }
    }

    private void registerZoomGestureDetector() {

        scaleGestureDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.OnScaleGestureListener() {
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector scaleGestureDetector) {
                setLogsTextSize(scaleGestureDetector.getScaleFactor());
                return true;
            }

            @Override
            public boolean onScaleBegin(@NonNull ScaleGestureDetector scaleGestureDetector) {
                return true;
            }

            @Override
            public void onScaleEnd(@NonNull ScaleGestureDetector scaleGestureDetector) {
            }
        });
    }

    private void setLogsTextSize(float scale) {
        float logsTextSizeMin = context.getResources().getDimension(R.dimen.fragment_log_text_size);
        float logsTextSize = (float) Math.max(logsTextSizeMin, Math.min(TopFragment.logsTextSize * scale, logsTextSizeMin * 1.5));
        TopFragment.logsTextSize = logsTextSize;

        if (view != null) {
            view.setLogsTextSize(logsTextSize);
        }
    }

    public ScaleGestureDetector getScaleGestureDetector() {
        return scaleGestureDetector;
    }

    @Override
    public synchronized boolean isActive() {

        if (view != null) {
            Activity activity = view.getFragmentActivity();
            if (activity != null) {
                return !activity.isFinishing();
            }
        }

        return false;
    }

    private void allowSystemDNS() {
        SharedPreferences sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context);

        if ((!modulesStatus.isRootAvailable() || !modulesStatus.isUseModulesWithRoot())
                && !sharedPreferences.getBoolean(PREVENT_DNS_LEAKS, false)) {
            modulesStatus.setSystemDNSAllowed(true);
        }
    }

    private synchronized boolean isFixedReadyState() {
        return fixedTorReady;
    }

    private synchronized void setFixedReadyState(boolean ready) {
        this.fixedTorReady = ready;
    }

    private synchronized boolean isFixedErrorState() {
        return fixedTorError;
    }

    private synchronized void setFixedErrorState(boolean error) {
        this.fixedTorError = error;
    }

    private boolean isUseModulesWithRoot() {
        return modulesStatus.isUseModulesWithRoot() && modulesStatus.getMode() == ROOT_MODE;
    }
}
