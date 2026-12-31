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
import pan.alexander.tordnscrypt.utils.apps.AndroidInstalledAppsDataSource;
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
            if (AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED.equals(intent.getAction())) {
                if (isResumed() && rvListTorApps != null) {
                    refreshPublishedInventory();
                }
                return;
            }
            inventoryRefreshRequired = true;
            if (rvListTorApps != null) {
                getDeviceApps(false);
            }
        }
    };
    CopyOnWriteArrayList<TorAppData> savedAppsUnlockWhenSearch = null;
    private Set<String> setUnlockApps;
    @Nullable
    private Set<String> setDirectUdpApps;
    @Nullable
    private Set<String> setVpnBypassApps;
    // Saved bypass state belongs to the displayed owner, not the current policy table.
    @Nullable
    private Set<Integer> savedBypassUids;

    String unlockAppsStr;
    private Job task;
    private Job refreshTask;
    private boolean inventoryRefreshRequired;
    private boolean refreshOnNextEntry = true;
    private boolean destroyed;
    private volatile long inventoryRevision = -1;
    private final ReentrantLock reentrantLock = new ReentrantLock();
    private volatile boolean appsListComplete = false;
    private volatile boolean inventoryScanFinished = false;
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
        IntentFilter inventoryEvents = new IntentFilter(CrossUserPermission.APPS_CHANGED);
        inventoryEvents.addAction(AndroidInstalledAppsDataSource.INVENTORY_PUBLISHED);
        LocalBroadcastManager.getInstance(context.getApplicationContext()).registerReceiver(
                permissionReceiver, inventoryEvents);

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
            getDeviceApps(appsUnlock.isEmpty());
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

        if (context == null) {
            return;
        }

        installedAppsPolicy.get().saveSelections(() -> saveAppSelections(context));
    }

    private void saveAppSelections(Context context) {
        refreshPublishedInventory();
        if (!appsListComplete) {
            return;
        }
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
            String uid = String.valueOf(app.getUid());
            updateSelection(setTorifyUidToSave, uid, app.getTorifyApp(), setUnlockApps);
            if (setDirectUdpApps != null) {
                updateSelection(setDirectUdpUidToSave, uid, app.getDirectUdp(), setDirectUdpApps);
            }
            if (setVpnBypassApps != null) {
                InstalledAppsPolicy policy = installedAppsPolicy.get();
                boolean previouslyBypassed = wasBypassed(app);
                if (app.getExcludeFromAll() != previouslyBypassed) {
                    if (app.getExcludeFromAll()) {
                        setBypassVpnAppsToSave.add(owner == null ? app.getPack() : owner.packageName);
                    } else {
                        setBypassVpnAppsToSave.removeAll(policy.findOwnerPackages(
                                app.getUid(),
                                app.getPackages(),
                                currentBypass)
                        );
                    }
                }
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
            settingsChanged = true;
        }
        if (setVpnBypassApps != null) {
            setVpnBypassApps.clear();
            setVpnBypassApps.addAll(setBypassVpnAppsToSave);
            savedBypassUids = new HashSet<>();
            for (TorAppData app : appsUnlock) {
                if (installedAppsPolicy.get().hasOwnerPackage(app.getUid(), app.getPackages(), setVpnBypassApps)) {
                    savedBypassUids.add(app.getUid());
                }
            }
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
        if (rvListTorApps == null
                || mAdapter == null
                || rvListTorApps.isComputingLayout()
                || appsListComplete
                || inventoryScanFinished) {
            return;
        }

        rvListTorApps.post(() -> {
            if (rvListTorApps == null
                    || mAdapter == null
                    || rvListTorApps.isComputingLayout()
                    || appsListComplete
                    || inventoryScanFinished) {
                return;
            }

            TorAppData torAppData = createTorAppData(application);
            torAppData.setTorifyApp(setUnlockApps.contains(String.valueOf(application.getUid())));
            appsUnlock.add(0, torAppData);
            mAdapter.notifyItemInserted(0);
            rvListTorApps.scrollToPosition(0);
        });
    }

    boolean canEditApps() {
        return appsListComplete;
    }

    private TorAppData createTorAppData(ApplicationData application) {
        TorAppData app = TorAppData.mapToTorAppData(application);
        if (setDirectUdpApps != null) {
            app.setDirectUdp(setDirectUdpApps.contains(String.valueOf(application.getUid())));
        }
        if (setVpnBypassApps != null) {
            app.setExcludeFromAll(installedAppsPolicy.get().hasOwnerPackage(
                    application.getUid(),
                    application.getPackages(),
                    setVpnBypassApps)
            );
        }
        return app;
    }

    private void getDeviceApps(boolean initialLoading) {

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
                        inventoryScanFinished = false;
                    }

                    InstalledAppsSnapshot cached = initialLoading
                            ? appsRepository.getCachedApplications() : null;
                    if (cached != null) {
                        List<ApplicationData> cachedApps = InstalledAppMapper.fromInstalledApp(cached.apps);
                        handler.get().post(() -> {
                            if (!destroyed && cached.revision > inventoryRevision) {
                                applyInstalledApps(cachedApps, true, cached.complete);
                                inventoryRevision = cached.revision;
                            }
                        });
                    }
                    long scanStartRevision = Math.max(inventoryRevision, cached == null ? -1 : cached.revision);
                    InstalledAppsSnapshot scan = appsRepository.refreshApplications(
                            initialLoading && cached == null
                                    ? app -> onAppAdded(InstalledAppMapper.fromInstalledApp(app)) : null);
                    if (!scan.complete && !scan.apps.isEmpty() && (cached != null || appsListComplete)) {
                        return null;
                    }
                    List<ApplicationData> result = InstalledAppMapper.fromInstalledApp(scan.apps);
                    handler.get().post(() -> {
                        if (!destroyed) {
                            if (scan.revision >= 0 && scan.revision < inventoryRevision
                                    || scan.revision < 0 && inventoryRevision > scanStartRevision) {
                                return;
                            }
                            applyInstalledApps(result, false, scan.complete);
                            // Writes are confined to the main thread; volatile supports background readers.
                            //noinspection NonAtomicOperationOnVolatileField
                            inventoryRevision = Math.max(inventoryRevision, scan.revision);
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
                inventoryScanFinished = true;
                if (pbTorApp != null) {
                    pbTorApp.setIndeterminate(false);
                    pbTorApp.setVisibility(View.GONE);
                }
                if (!destroyed && inventoryRefreshRequired && isResumed()) {
                    getDeviceApps(false);
                }
            });
            return kotlin.Unit.INSTANCE;
        });

    }

    private boolean wasBypassed(TorAppData app) {
        if (savedBypassUids != null) {
            return savedBypassUids.contains(app.getUid());
        }
        return setVpnBypassApps != null
                && installedAppsPolicy.get().hasOwnerPackage(app.getUid(), app.getPackages(), setVpnBypassApps);
    }

    private void refreshPublishedInventory() {
        if (setUnlockApps == null || appsRepository == null) {
            return;
        }
        installedAppsPolicy.get().saveSelections(() -> {
            InstalledAppsSnapshot cached = appsRepository.getCachedApplications();
            if (cached != null && cached.revision > inventoryRevision) {
                applyInstalledApps(InstalledAppMapper.fromInstalledApp(cached.apps), false, cached.complete);
                inventoryRevision = cached.revision;
            }
        });
    }

    private void applyInstalledApps(List<ApplicationData> installedApps, boolean initialLoading,
                                    boolean complete) {
        inventoryScanFinished = true;
        // Replace progress on the main thread; only complete inventories allow selection edits.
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
        Set<Integer> currentBypassedUids = new HashSet<>();
        Map<Integer, ApplicationData> currentByUid = new HashMap<>();
        for (ApplicationData data : installedApps) {
            currentByUid.put(data.getUid(), data);
        }
        boolean discardEdits = false;
        for (TorAppData old : previous.values()) {
            String uid = String.valueOf(old.getUid());
            boolean edited = old.getTorifyApp() != setUnlockApps.contains(uid)
                    || setDirectUdpApps != null && old.getDirectUdp() != setDirectUdpApps.contains(uid)
                    || setVpnBypassApps != null && old.getExcludeFromAll()
                    != wasBypassed(old);
            ApplicationData current = currentByUid.get(old.getUid());
            if (edited && (current == null || Collections.disjoint(old.getPackages(), current.getPackages())
                    && !installedAppsPolicy.get().hasConfirmedSharedOwner(
                            old.getUid(), old.getPackages(), current.getPackages()))) {
                discardEdits = true;
                break;
            }
        }
        boolean changed = previous.size() != installedApps.size();
        for (ApplicationData data : installedApps) {
            TorAppData old = discardEdits ? null : previous.get(data.getUid());
            if (old != null && Collections.disjoint(old.getPackages(), data.getPackages())
                    && !installedAppsPolicy.get().hasConfirmedSharedOwner(
                            data.getUid(), old.getPackages(), data.getPackages())) {
                old = null;
            }
            String uid = String.valueOf(data.getUid());
            boolean torifyApp = mergeSelection(old == null ? null : old.getTorifyApp(),
                    setUnlockApps.contains(uid), currentUnlock.contains(uid));
            boolean directUdp = currentDirect != null && mergeSelection(old == null ? null : old.getDirectUdp(),
                    setDirectUdpApps.contains(uid), currentDirect.contains(uid));
            boolean excludeFromAll = false;
            if (currentBypass != null) {
                InstalledAppsPolicy policy = installedAppsPolicy.get();
                boolean currentlyBypassed = policy.hasOwnerPackage(data.getUid(), data.getPackages(), currentBypass);
                if (currentlyBypassed) {
                    currentBypassedUids.add(data.getUid());
                }
                excludeFromAll = mergeSelection(old == null ? null : old.getExcludeFromAll(),
                        old != null && wasBypassed(old), currentlyBypassed);
            }
            if (old != null && old.getPack().equals(data.getPack())
                    && old.getNames().equals(data.getNames()) && old.getPackages().equals(data.getPackages())
                    && old.getSystem() == data.getSystem()
                    && old.getHasInternetPermission() == data.getHasInternetPermission()
                    && old.getDisabled() == data.getDisabled() && old.getArchived() == data.getArchived()
                    && old.getUser() == data.getUser()
                    && old.getTorifyApp() == torifyApp && old.getDirectUdp() == directUdp
                    && old.getExcludeFromAll() == excludeFromAll) {
                replacement.add(old);
            } else {
                TorAppData app = TorAppData.mapToTorAppData(data);
                app.setTorifyApp(torifyApp);
                app.setDirectUdp(directUdp);
                app.setExcludeFromAll(excludeFromAll);
                replacement.add(app);
                changed = true;
            }
        }
        setUnlockApps = currentUnlock;
        setDirectUdpApps = currentDirect;
        setVpnBypassApps = currentBypass;
        savedBypassUids = currentBypassedUids;
        boolean editingChanged = appsListComplete != complete;
        appsListComplete = complete;
        if (!changed && !initialLoading && !editingChanged) {
            return;
        }
        appsUnlock.clear();
        appsUnlock.addAll(replacement);
        savedAppsUnlockWhenSearch = null;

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
