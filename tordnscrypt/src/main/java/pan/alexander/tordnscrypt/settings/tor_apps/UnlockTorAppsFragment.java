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

package pan.alexander.tordnscrypt.settings.tor_apps;

import pan.alexander.tordnscrypt.domain.apps.InstalledAppsSnapshot;
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository;
import pan.alexander.tordnscrypt.domain.apps.InstalledApp;
import pan.alexander.tordnscrypt.utils.apps.InstalledAppsPolicy;
import pan.alexander.tordnscrypt.utils.apps.InstalledAppMapper;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SearchView;
import androidx.fragment.app.Fragment;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

import dagger.Lazy;
import kotlinx.coroutines.Job;
import pan.alexander.tordnscrypt.App;
import pan.alexander.tordnscrypt.R;
import pan.alexander.tordnscrypt.di.SharedPreferencesModule;
import pan.alexander.tordnscrypt.dialogs.NotificationHelper;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.modules.ModulesStatus;
import pan.alexander.tordnscrypt.utils.apps.CrossUserPermission;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;
import pan.alexander.tordnscrypt.utils.integrity.Verifier;

import static pan.alexander.tordnscrypt.TopFragment.TOP_BROADCAST;
import static pan.alexander.tordnscrypt.proxy.ProxyFragmentKt.CLEARNET_APPS_FOR_PROXY;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ALL_THROUGH_TOR;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_BYPASS_VPN;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_DIRECT_UDP;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.CLEARNET_APPS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_SHOWS_ALL_APPS;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.UNLOCK_APPS;

import javax.inject.Inject;
import javax.inject.Named;


public class UnlockTorAppsFragment extends Fragment
        implements ChipGroup.OnCheckedChangeListener, SearchView.OnQueryTextListener {

    public static final String SETTINGS_CHANGED = "tor_apps_settings_changed";

    private Chip chipTorAppsUser;
    private Chip chipTorAppsSystem;
    private Chip chipTorAppsAll;
    private Chip chipTorAppsSortUid;
    private ProgressBar pbTorApp;

    private AppBarLayout appBarTorApps;
    RecyclerView rvListTorApps;
    TorAppsAdapter mAdapter;

    final CopyOnWriteArrayList<TorAppData> appsUnlock = new CopyOnWriteArrayList<>();
    private final BroadcastReceiver permissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            inventoryRefreshRequired = true;
            if (rvListTorApps != null) {
                getDeviceApps(setUnlockApps, false);
            }
        }
    };
    CopyOnWriteArrayList<TorAppData> savedAppsUnlockWhenSearch = null;
    private Set<String> setUnlockApps;
    @Nullable
    private Set<String> setDirectUdpApps;
    @Nullable
    private Set<String> setVpnBypassApps;

    String unlockAppsStr;
    private Job task;
    private Job refreshTask;
    private boolean inventoryRefreshRequired;
    private boolean refreshOnNextEntry = true;
    private boolean destroyed;
    private final ReentrantLock reentrantLock = new ReentrantLock();
    private volatile boolean appsListComplete = false;
    private String searchText;
    @Inject
    @Named(SharedPreferencesModule.DEFAULT_PREFERENCES_NAME)
    public Lazy<SharedPreferences> defaultPreferences;
    @Inject
    public Lazy<PreferenceRepository> preferenceRepository;
    @Inject
    public CoroutineExecutor executor;
    @Inject
    public Lazy<Handler> handler;
    @Inject
    public Lazy<Verifier> verifierLazy;
    @Inject
    public InstalledAppsRepository appsRepository;
    @Inject
    public Lazy<InstalledAppsPolicy> installedAppsPolicy;


    public UnlockTorAppsFragment() {
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        App.getInstance().getDaggerComponent().inject(this);
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);

        Context context = getActivity();

        if (context == null) {
            return;
        }

        setRetainInstance(true);
        LocalBroadcastManager.getInstance(context.getApplicationContext()).registerReceiver(
                permissionReceiver, new IntentFilter(CrossUserPermission.APPS_CHANGED));

        ////////////////////////////////////////////////////////////////////////////////////
        ///////////////////////Reverse logic when route all through Tor!///////////////////
        //////////////////////////////////////////////////////////////////////////////////

        boolean routeAllThroughTorDevice = defaultPreferences.get().getBoolean(ALL_THROUGH_TOR, true);
        boolean bypassAppsProxy = getArguments() != null && getArguments().getBoolean("proxy");

        if (bypassAppsProxy) {
            unlockAppsStr = CLEARNET_APPS_FOR_PROXY;
        } else if (!routeAllThroughTorDevice) {
            unlockAppsStr = UNLOCK_APPS;
        } else {
            unlockAppsStr = CLEARNET_APPS;
        }

        setUnlockApps = preferenceRepository.get().getStringSetPreference(unlockAppsStr);

        if (!bypassAppsProxy) {
            setDirectUdpApps = preferenceRepository.get().getStringSetPreference(APPS_DIRECT_UDP);
            setVpnBypassApps = preferenceRepository.get().getStringSetPreference(APPS_BYPASS_VPN);
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {

        View view;
        try {
            view = inflater.inflate(R.layout.fragment_preferences_tor_apps, container, false);
        } catch (Exception e) {
            loge("UnlockTorAppsFragment onCreateView", e);
            throw e;
        }

        ChipGroup chipGroupTorApps = view.findViewById(R.id.chipGroupTorApps);
        chipGroupTorApps.setOnCheckedChangeListener(this);
        chipTorAppsUser = view.findViewById(R.id.chipTorAppsUser);
        chipTorAppsSystem = view.findViewById(R.id.chipTorAppsSystem);
        chipTorAppsAll = view.findViewById(R.id.chipTorAppsAll);

        ChipGroup chipGroupTorAppsSort = view.findViewById(R.id.chipGroupTorAppsSort);
        chipGroupTorAppsSort.setOnCheckedChangeListener(this);
        chipTorAppsSortUid = view.findViewById(R.id.chipTorAppsSortUid);

        pbTorApp = view.findViewById(R.id.pbTorApp);

        appBarTorApps = view.findViewById(R.id.appBarTorApps);

        rvListTorApps = view.findViewById(R.id.rvTorApps);

        searchText = null;

        return view;
    }


    @Override
    public void onResume() {
        super.onResume();

        Context context = getActivity();

        if (context == null) {
            return;
        }

        if (mAdapter == null) {
            rvListTorApps.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            RecyclerView.LayoutManager mLayoutManager = new LinearLayoutManager(context) {

                @Override
                public int scrollVerticallyBy(int dy, RecyclerView.Recycler recycler, RecyclerView.State state) {
                    if (!rvListTorApps.isInTouchMode()) {
                        onScrollWhenInNonTouchMode(dy);
                    }
                    return super.scrollVerticallyBy(dy, recycler, state);
                }

                private void onScrollWhenInNonTouchMode(int dy) {
                    appBarTorApps.setExpanded(dy <= 0, true);
                }
            };
            rvListTorApps.setLayoutManager(mLayoutManager);

            mAdapter = new TorAppsAdapter(this);
            mAdapter.setHasStableIds(true);
            rvListTorApps.setAdapter(mAdapter);
            if (!appsUnlock.isEmpty()) {
                syncAppsWithSelectedChips();
                mAdapter.notifyDataSetChanged();
            }
        }

        if (refreshOnNextEntry || inventoryRefreshRequired) {
            refreshOnNextEntry = false;
            getDeviceApps(setUnlockApps, appsUnlock.isEmpty());
        }

        executor.submit("UnlockTorAppsFragment verifier", () -> {
            Verifier verifier = verifierLazy.get();
            try {
                String appSign = verifier.getAppSignature();
                String appSignAlt = verifier.getApkSignature();
                if (!verifier.decryptStr(verifier.getWrongSign(), appSign, appSignAlt).equals(TOP_BROADCAST)) {
                    verifier.invalidateSignatureCache();
                    NotificationHelper notificationHelper = NotificationHelper.setHelperMessage(
                            context, getString(R.string.verifier_error), "11");
                    if (notificationHelper != null && isAdded()) {
                        handler.get().post(() -> notificationHelper.show(getParentFragmentManager(), NotificationHelper.TAG_HELPER));
                    }
                }

            } catch (Exception e) {
                verifier.invalidateSignatureCache();
                NotificationHelper notificationHelper = NotificationHelper.setHelperMessage(
                        context, getString(R.string.verifier_error), "188");
                if (notificationHelper != null && isAdded()) {
                    handler.get().post(() -> notificationHelper.show(getParentFragmentManager(), NotificationHelper.TAG_HELPER));
                }
                loge("UnlockTorAppsFragment fault", e, true);
            }
            return null;
        });
    }

    @Override
    public void onStop() {
        super.onStop();

        if (getActivity() != null && !getActivity().isChangingConfigurations()) {
            refreshOnNextEntry = true;
        }

        Context context = getActivity();

        if (context == null || !appsListComplete) {
            return;
        }

        installedAppsPolicy.get().saveSelections(() -> saveAppSelections(context));
    }

    private void saveAppSelections(Context context) {
        if (savedAppsUnlockWhenSearch != null) {
            appsUnlock.clear();
            appsUnlock.addAll(savedAppsUnlockWhenSearch);
        }

        Set<String> currentTorify = preferenceRepository.get().getStringSetPreference(unlockAppsStr);
        Set<String> currentDirectUdp = preferenceRepository.get().getStringSetPreference(APPS_DIRECT_UDP);
        Set<String> currentBypass = preferenceRepository.get().getStringSetPreference(APPS_BYPASS_VPN);
        Set<String> setTorifyUidToSave = new HashSet<>(currentTorify);
        Set<String> setDirectUdpUidToSave = new HashSet<>(currentDirectUdp);
        Set<String> setBypassVpnAppsToSave = new HashSet<>(currentBypass);
        InstalledAppsSnapshot cached = appsRepository.getCachedApplications();
        Map<Integer, InstalledApp> owners = new HashMap<>();
        if (cached != null) {
            for (InstalledApp app : cached.apps) {
                owners.put(app.uid, app);
            }
        }
        for (TorAppData app : appsUnlock) {
            InstalledApp owner = owners.get(app.getUid());
            if (cached != null && (owner == null || Collections.disjoint(owner.packages, app.getPackages()))) {
                continue;
            }
            String uid = String.valueOf(app.getUid());
            updateSelection(setTorifyUidToSave, uid, app.getTorifyApp(), setUnlockApps);
            if (setDirectUdpApps != null) {
                updateSelection(setDirectUdpUidToSave, uid, app.getDirectUdp(), setDirectUdpApps);
            }
            if (setVpnBypassApps != null) {
                updateSelection(setBypassVpnAppsToSave, app.getPack(), app.getExcludeFromAll(), setVpnBypassApps);
            }
        }

        boolean settingsChanged = false;

        if (!setTorifyUidToSave.equals(currentTorify)) {
            preferenceRepository.get().setStringSetPreference(unlockAppsStr, setTorifyUidToSave);
            setUnlockApps.clear();
            setUnlockApps.addAll(setTorifyUidToSave);
            settingsChanged = true;
        }

        if (setDirectUdpApps != null && !setDirectUdpUidToSave.equals(currentDirectUdp)) {
            preferenceRepository.get().setStringSetPreference(APPS_DIRECT_UDP, setDirectUdpUidToSave);
            setDirectUdpApps.clear();
            setDirectUdpApps.addAll(setDirectUdpUidToSave);
            settingsChanged = true;
        }

        if (setVpnBypassApps != null && !setBypassVpnAppsToSave.equals(currentBypass)) {
            preferenceRepository.get().setStringSetPreference(APPS_BYPASS_VPN, setBypassVpnAppsToSave);
            setVpnBypassApps.clear();
            setVpnBypassApps.addAll(setBypassVpnAppsToSave);
            settingsChanged = true;
        }

        if (!settingsChanged) {
            return;
        }

        getParentFragmentManager().setFragmentResult(SETTINGS_CHANGED, new Bundle());

        Toast.makeText(context, getString(R.string.toastSettings_saved), Toast.LENGTH_SHORT).show();

        ModulesStatus modulesStatus = ModulesStatus.getInstance();
        if (modulesStatus.getMode() == ROOT_MODE || modulesStatus.getMode() == VPN_MODE) {
            modulesStatus.setIptablesRulesUpdateRequested(context, true);
        }
    }

    private static void updateSelection(Set<String> updated, String key, boolean selected, Set<String> baseline) {
        if (selected != baseline.contains(key)) {
            if (selected) {
                updated.add(key);
            } else {
                updated.remove(key);
            }
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();

        if (mAdapter != null) {
            mAdapter.close();
        }
        if (rvListTorApps != null) {
            rvListTorApps.setAdapter(null);
        }
        chipTorAppsUser = null;
        chipTorAppsSystem = null;
        chipTorAppsAll = null;
        chipTorAppsSortUid = null;
        appBarTorApps = null;
        rvListTorApps = null;
        mAdapter = null;
        pbTorApp = null;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        super.onDestroy();
        LocalBroadcastManager.getInstance(App.getInstance()).unregisterReceiver(permissionReceiver);

        if (task != null) {
            task.cancel(new CancellationException());
        }
        if (refreshTask != null) {
            refreshTask.cancel(new CancellationException());
        }

        handler.get().removeCallbacksAndMessages(null);
    }

    @Override
    public void onCheckedChanged(@NonNull ChipGroup group, int checkedId) {
        if (rvListTorApps.isComputingLayout() || !appsListComplete) {
            return;
        }

        if (checkedId == R.id.chipTorAppsUser) {
            chipSelectUserApps();
        } else if (checkedId == R.id.chipTorAppsSystem) {
            chipSelectSystemApps();
        } else if (checkedId == R.id.chipTorAppsAll) {
            chipSelectAllApps();
        } else if (checkedId == R.id.chipTorAppsSortName) {
            sortByName();
        } else if (checkedId == R.id.chipTorAppsSortUid) {
            sortByUid();
        }

        if (mAdapter != null) {
            mAdapter.notifyDataSetChanged();
        }
    }

    @Override
    public boolean onQueryTextSubmit(String s) {
        if (mAdapter == null || rvListTorApps == null || rvListTorApps.isComputingLayout() || !appsListComplete) {
            return false;
        }

        searchApps(s);

        mAdapter.notifyDataSetChanged();

        return true;
    }

    @Override
    public boolean onQueryTextChange(String s) {

        if (mAdapter == null || rvListTorApps == null || rvListTorApps.isComputingLayout() || !appsListComplete) {
            return false;
        }

        searchApps(s);

        mAdapter.notifyDataSetChanged();

        return true;
    }

    private void searchApps(String text) {
        searchText = text;

        if (rvListTorApps == null || rvListTorApps.isComputingLayout() || !appsListComplete) {
            return;
        }

        boolean allAppsSelected = chipTorAppsAll.isChecked();
        boolean systemAppsSelected = chipTorAppsSystem.isChecked();
        boolean userAppsSelected = chipTorAppsUser.isChecked();

        if (text == null || text.isEmpty()) {
            if (savedAppsUnlockWhenSearch != null) {
                appsUnlock.clear();
                appsUnlock.addAll(savedAppsUnlockWhenSearch);
                savedAppsUnlockWhenSearch = null;
            }

            if (systemAppsSelected) {
                chipSelectSystemApps();
            } else if (userAppsSelected) {
                chipSelectUserApps();
            } else if (allAppsSelected) {
                chipSelectAllApps();
            }

            return;
        }

        if (savedAppsUnlockWhenSearch == null) {
            savedAppsUnlockWhenSearch = new CopyOnWriteArrayList<>(appsUnlock);
        }

        appsUnlock.clear();

        String query = text.toLowerCase().trim();
        for (int i = 0; i < savedAppsUnlockWhenSearch.size(); i++) {
            TorAppData app = savedAppsUnlockWhenSearch.get(i);
            if (app.toString().toLowerCase().contains(query)
                    || app.getPack().toLowerCase().contains(query)) {
                if (allAppsSelected
                        || systemAppsSelected && app.getSystem()
                        || userAppsSelected && !app.getSystem()) {
                    appsUnlock.add(app);
                }
            }
        }
    }

    private void sortByName() {
        if (rvListTorApps.isComputingLayout() || !appsListComplete) {
            return;
        }

        TorAppData.sortByName(appsUnlock);
        TorAppData.sortByName(savedAppsUnlockWhenSearch);
    }

    private void sortByUid() {
        if (rvListTorApps.isComputingLayout() || !appsListComplete) {
            return;
        }

        TorAppData.sortByUid(appsUnlock);
        TorAppData.sortByUid(savedAppsUnlockWhenSearch);
    }

    private void chipSelectAllApps() {
        filterApps(null);
    }

    private void chipSelectSystemApps() {
        filterApps(true);
    }

    private void chipSelectUserApps() {
        filterApps(false);
    }

    private void filterApps(Boolean filterSystem) {
        if (rvListTorApps.isComputingLayout() || !appsListComplete) {
            return;
        }

        if (savedAppsUnlockWhenSearch == null) {
            savedAppsUnlockWhenSearch = new CopyOnWriteArrayList<>(appsUnlock);
        }

        appsUnlock.clear();

        String query = searchText == null ? "" : searchText.toLowerCase().trim();
        for (TorAppData applicationData : savedAppsUnlockWhenSearch) {
            if (filterSystem == null
                    || filterSystem && applicationData.getSystem()
                    || !filterSystem && !applicationData.getSystem()) {
                if (query.isEmpty()) {
                    appsUnlock.add(applicationData);
                } else if (applicationData.toString().toLowerCase().contains(query)
                        || applicationData.getPack().toLowerCase().contains(query)) {
                    appsUnlock.add(applicationData);
                }
            }
        }
    }

    public void onAppAdded(@NotNull ApplicationData application) {
        if (rvListTorApps == null || mAdapter == null
                || rvListTorApps.isComputingLayout() || appsListComplete) {
            return;
        }

        rvListTorApps.post(() -> {
            if (rvListTorApps == null || mAdapter == null
                    || rvListTorApps.isComputingLayout() || appsListComplete) {
                return;
            }

            TorAppData torAppData = createTorAppData(application);
            torAppData.setTorifyApp(setUnlockApps.contains(String.valueOf(application.getUid())));
            appsUnlock.add(0, torAppData);
            mAdapter.notifyItemInserted(0);
            rvListTorApps.scrollToPosition(0);
        });
    }

    private TorAppData createTorAppData(ApplicationData application) {
        TorAppData app = TorAppData.mapToTorAppData(application);
        if (setDirectUdpApps != null) {
            app.setDirectUdp(setDirectUdpApps.contains(String.valueOf(application.getUid())));
        }
        if (setVpnBypassApps != null) {
            app.setExcludeFromAll(setVpnBypassApps.contains(application.getPack()));
        }
        return app;
    }

    private void getDeviceApps(final Set<String> savedUnlockApps) {
        getDeviceApps(savedUnlockApps, true);
    }

    private void getDeviceApps(final Set<String> savedUnlockApps, boolean initialLoading) {

        if (task != null && task.isActive() || refreshTask != null && refreshTask.isActive()) {
            return;
        }
        inventoryRefreshRequired = false;
        Job submitted = executor.submit("UnlockTorAppsFragment getDeviceApps", () -> {
            try {

                reentrantLock.lockInterruptibly();

                if (!initialLoading || appsUnlock.isEmpty()) {
                    if (initialLoading && handler != null && pbTorApp != null) {
                        handler.get().post(() -> {
                            if (pbTorApp != null) {
                                pbTorApp.setIndeterminate(true);
                                pbTorApp.setVisibility(View.VISIBLE);
                            }
                        });
                    }

                    // An already displayed list remains editable and saveable during refresh.
                    if (initialLoading) {
                        appsListComplete = false;
                    }

                    InstalledAppsSnapshot cached = initialLoading
                            ? appsRepository.getCachedApplications() : null;
                    if (cached != null) {
                        List<ApplicationData> cachedApps = InstalledAppMapper.fromInstalledApp(cached.apps);
                        handler.get().post(() -> {
                            if (!destroyed) {
                                applyInstalledApps(cachedApps, true);
                            }
                        });
                    }
                    InstalledAppsSnapshot scan = appsRepository.refreshApplications(
                            initialLoading && cached == null
                                    ? app -> onAppAdded(InstalledAppMapper.fromInstalledApp(app)) : null);
                    if (!scan.complete) {
                        return null;
                    }
                    List<ApplicationData> result = InstalledAppMapper.fromInstalledApp(scan.apps);
                    handler.get().post(() -> {
                        if (!destroyed) {
                            applyInstalledApps(result, false);
                            if (mAdapter != null) {
                                mAdapter.refreshIcons();
                            }
                        }
                    });

                }

            } catch (Exception e) {
                loge("UnlockTorAppsFragment getDeviceApps", e, true);
            } finally {
                if (reentrantLock.isHeldByCurrentThread()) {
                    reentrantLock.unlock();
                }
            }

            return null;
        });
        if (initialLoading) {
            task = submitted;
        } else {
            refreshTask = submitted;
        }
        submitted.invokeOnCompletion(cause -> {
            handler.get().post(() -> {
                if (pbTorApp != null) {
                    pbTorApp.setIndeterminate(false);
                    pbTorApp.setVisibility(View.GONE);
                }
                if (!destroyed && inventoryRefreshRequired && isResumed()) {
                    getDeviceApps(setUnlockApps, false);
                }
            });
            return kotlin.Unit.INSTANCE;
        });

    }

    private void applyInstalledApps(List<ApplicationData> installedApps, boolean initialLoading) {
        // Commit on the main thread so filtering, edits and onStop see a complete snapshot.
        if (!defaultPreferences.get().getBoolean(FIREWALL_SHOWS_ALL_APPS, false)) {
            installedApps = filterUserAppsWithoutInternetPermission(installedApps);
        }
        android.os.Parcelable scroll = rvListTorApps != null && rvListTorApps.getLayoutManager() != null
                ? rvListTorApps.getLayoutManager().onSaveInstanceState() : null;
        Map<Integer, TorAppData> previous = new HashMap<>();
        if (!initialLoading) {
            List<TorAppData> existing = savedAppsUnlockWhenSearch == null
                    ? appsUnlock : savedAppsUnlockWhenSearch;
            for (TorAppData app : existing) {
                previous.put(app.getUid(), app);
            }
        }
        PreferenceRepository preferences = preferenceRepository.get();
        Set<String> currentUnlock = preferences.getStringSetPreference(unlockAppsStr);
        Set<String> currentDirect = setDirectUdpApps == null ? null
                : preferences.getStringSetPreference(APPS_DIRECT_UDP);
        Set<String> currentBypass = setVpnBypassApps == null ? null
                : preferences.getStringSetPreference(APPS_BYPASS_VPN);
        List<TorAppData> replacement = new ArrayList<>(installedApps.size());
        boolean changed = previous.size() != installedApps.size();
        for (ApplicationData data : installedApps) {
            TorAppData old = previous.get(data.getUid());
            if (old != null && Collections.disjoint(old.getPackages(), data.getPackages())) {
                old = null;
            }
            String uid = String.valueOf(data.getUid());
            TorAppData app = createTorAppData(data);
            app.setTorifyApp(mergeSelection(old == null ? null : old.getTorifyApp(),
                    setUnlockApps.contains(uid), currentUnlock.contains(uid)));
            if (currentDirect != null) {
                app.setDirectUdp(mergeSelection(old == null ? null : old.getDirectUdp(),
                        setDirectUdpApps.contains(uid), currentDirect.contains(uid)));
            }
            if (currentBypass != null) {
                app.setExcludeFromAll(mergeSelection(old == null ? null : old.getExcludeFromAll(),
                        setVpnBypassApps.contains(data.getPack()), currentBypass.contains(data.getPack())));
            }
            if (old != null && old.getPack().equals(data.getPack())
                    && old.getNames().equals(data.getNames()) && old.getPackages().equals(data.getPackages())
                    && old.getSystem() == data.getSystem()
                    && old.getHasInternetPermission() == data.getHasInternetPermission()
                    && old.getDisabled() == data.getDisabled() && old.getArchived() == data.getArchived()
                    && old.getUser() == data.getUser()
                    && old.getTorifyApp() == app.getTorifyApp() && old.getDirectUdp() == app.getDirectUdp()
                    && old.getExcludeFromAll() == app.getExcludeFromAll()) {
                replacement.add(old);
            } else {
                replacement.add(app);
                changed = true;
            }
        }
        setUnlockApps = currentUnlock;
        setDirectUdpApps = currentDirect;
        setVpnBypassApps = currentBypass;
        appsListComplete = true;
        if (!changed && !initialLoading) {
            return;
        }
        appsUnlock.clear();
        appsUnlock.addAll(replacement);
        savedAppsUnlockWhenSearch = null;
        appsListComplete = true;

        if (pbTorApp != null && mAdapter != null) {
            pbTorApp.setIndeterminate(false);
            pbTorApp.setVisibility(View.GONE);
            syncAppsWithSelectedChips();
            if (searchText != null && !searchText.isEmpty()) {
                searchApps(searchText);
            }
            mAdapter.notifyDataSetChanged();
            if (scroll != null && rvListTorApps.getLayoutManager() != null) {
                rvListTorApps.getLayoutManager().onRestoreInstanceState(scroll);
            }
        }
    }

    private static boolean mergeSelection(Boolean edited, boolean previous, boolean current) {
        return edited != null && edited != previous ? edited : current;
    }

    private void syncAppsWithSelectedChips() {
        if (chipTorAppsSystem.isChecked()) {
            chipSelectSystemApps();
        } else if (chipTorAppsUser.isChecked()) {
            chipSelectUserApps();
        } else if (chipTorAppsAll.isChecked()) {
            chipSelectAllApps();
        }

        if (chipTorAppsSortUid.isChecked()) {
            sortByUid();
        } else {
            sortByName();
        }
    }

    private List<ApplicationData> filterUserAppsWithoutInternetPermission(List<ApplicationData> installedApps) {
        List<ApplicationData> filteredApps = new ArrayList<>(installedApps.size());
        for (ApplicationData app : installedApps) {
            if (app.getSystem() || app.getHasInternetPermission()) {
                filteredApps.add(app);
            }
        }
        return filteredApps;
    }
}
