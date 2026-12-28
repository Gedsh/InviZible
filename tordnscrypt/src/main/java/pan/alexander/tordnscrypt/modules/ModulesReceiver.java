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

package pan.alexander.tordnscrypt.modules;

import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository;
import static android.net.NetworkCapabilities.TRANSPORT_CELLULAR;
import static android.net.NetworkCapabilities.TRANSPORT_ETHERNET;
import static android.net.NetworkCapabilities.TRANSPORT_WIFI;
import static pan.alexander.tordnscrypt.di.SharedPreferencesModule.DEFAULT_PREFERENCES_NAME;
import static pan.alexander.tordnscrypt.utils.Constants.IPv6_REGEX_NO_BOUNDS;
import static pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker.getActiveNetworkHash;
import static pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker.isActiveNetwork;
import static pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker.isServiceOnlyCellularNetwork;
import static pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker.networkToId;
import static pan.alexander.tordnscrypt.utils.connectionchecker.NetworkCheckerKt.UNKNOWN_NETWORK_HASH;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.RUNNING;
import static pan.alexander.tordnscrypt.utils.enums.ModuleState.STARTING;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.PROXY_MODE;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.ROOT_MODE;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.UNDEFINED;
import static pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.logger.Logger.logi;
import static pan.alexander.tordnscrypt.utils.logger.Logger.logw;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.ARP_SPOOFING_DETECTION;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_BLOCK_IPv6;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_DNS64;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.DNSCRYPT_DNS64_PREFIX;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_ENABLED;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.GSM_ON_REQUESTED;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.KILL_SWITCH;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.PREVENT_DNS_LEAKS;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.REFRESH_RULES;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.VPN_SERVICE_ENABLED;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.WIFI_ACCESS_POINT_IS_ON;
import static pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.WIFI_ON_REQUESTED;
import static pan.alexander.tordnscrypt.utils.root.RootCommandsMark.NULL_MARK;
import static pan.alexander.tordnscrypt.vpn.service.ServiceVPNHelper.reload;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcel;
import android.os.PowerManager;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.IntentCompat;

import java.io.Serializable;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Provider;

import dagger.Lazy;
import kotlinx.coroutines.Job;
import pan.alexander.tordnscrypt.arp.ArpScanner;
import pan.alexander.tordnscrypt.domain.connection_checker.ConnectionCheckerInteractor;
import pan.alexander.tordnscrypt.domain.connection_checker.OnInternetConnectionCheckedListener;
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository;
import pan.alexander.tordnscrypt.settings.PathVars;
import pan.alexander.tordnscrypt.settings.firewall.FirewallNotification;
import pan.alexander.tordnscrypt.domain.internet_sharing.InternetSharingInteractor;
import pan.alexander.tordnscrypt.domain.internet_sharing.TetheringState;
import pan.alexander.tordnscrypt.domain.internet_sharing.LocalIpv4Interface;
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage;
import pan.alexander.tordnscrypt.utils.connectionchecker.NetworkChecker;
import pan.alexander.tordnscrypt.utils.enums.OperationMode;
import pan.alexander.tordnscrypt.utils.enums.VPNReason;
import pan.alexander.tordnscrypt.utils.executors.CoroutineExecutor;
import pan.alexander.tordnscrypt.utils.Utils;
import pan.alexander.tordnscrypt.utils.filemanager.FileManager;
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys;
import pan.alexander.tordnscrypt.utils.privatedns.PrivateDnsProxyManager;
import pan.alexander.tordnscrypt.utils.root.RootCommands;
import pan.alexander.tordnscrypt.vpn.service.ServiceVPNHelper;

public class ModulesReceiver extends BroadcastReceiver implements OnInternetConnectionCheckedListener {

    public static final String VPN_REVOKE_ACTION = "pan.alexander.tordnscrypt.VPN_REVOKE_ACTION";
    public static final String VPN_REVOKED_EXTRA = "pan.alexander.tordnscrypt.VPN_REVOKED_EXTRA";

    private static final String AP_STATE_FILTER_ACTION = "android.net.wifi.WIFI_AP_STATE_CHANGED";
    private static final String TETHER_STATE_FILTER_ACTION = "android.net.conn.TETHER_STATE_CHANGED";
    private static final String SHUTDOWN_FILTER_ACTION = "android.intent.action.ACTION_SHUTDOWN";
    private static final String REBOOT_FILTER_ACTION = "android.intent.action.REBOOT";
    private static final String POWER_OFF_FILTER_ACTION = "android.intent.action.QUICKBOOT_POWEROFF";
    private static final String SCREEN_ON_ACTION = "android.intent.action.SCREEN_ON";
    private static final String SCREEN_OFF_ACTION = "android.intent.action.SCREEN_OFF";

    private final static int DELAY_BEFORE_CHECKING_INTERNET_SHARING_SEC = 5;
    private final static int DELAY_BEFORE_UPDATING_IPTABLES_RULES_SEC = 5;
    private final static int DELAY_BEFORE_STARTING_VPN_SEC = 1;
    private final static String EXTRA_ACTIVE_TETHER = "tetherArray";

    private final Lazy<PreferenceRepository> preferenceRepository;
    private final Lazy<SharedPreferences> defaultPreferences;
    private final Lazy<ConnectionCheckerInteractor> connectionCheckerInteractor;
    private final InternetSharingInteractor internetSharingInteractor;
    private final CoroutineExecutor executor;
    private final Lazy<Handler> handler;
    private final Lazy<TorRestarterReconnector> torRestarterReconnector;
    private final Lazy<InstalledAppNamesStorage> installedAppNamesStorage;
    private final Lazy<PathVars> pathVars;
    private final Provider<FirewallNotification> firewallNotification;
    private final Lazy<InstalledAppsRepository> appsRepository;

    private Context context;
    private volatile Object commonNetworkCallback;
    private volatile ConnectivityManager.NetworkCallback defaultMeteringCallback;
    private volatile BroadcastReceiver defaultMeteringReceiver;
    private volatile BroadcastReceiver vpnConnectivityReceiver;
    private volatile FirewallNotification firewallNotificationReceiver;
    private final ModulesStatus modulesStatus = ModulesStatus.getInstance();
    private volatile OperationMode savedOperationMode = UNDEFINED;
    private volatile boolean commonReceiversRegistered = false;
    private volatile boolean rootReceiversRegistered = false;
    private volatile boolean rootVpnReceiverRegistered = false;
    private volatile boolean lock = false;
    private volatile Job checkTetheringTask;
    private boolean sharingChecksActive;
    private Object sharingCheckToken;
    private boolean sharingObserverRegistered;
    private Set<LocalIpv4Interface> lastTetheredInterfaces = Collections.emptySet();
    private volatile boolean vpnRevoked = false;
    private volatile UsageStatistic usageStatistic;

    private static final int CHECK_INTERNET_CONNECTION_DELAY_SEC = 30;
    private static final int RESTART_DNSCRYPT_DELAY_SEC = 5;
    private final AtomicBoolean isCheckingInternetConnection = new AtomicBoolean(false);

    @Inject
    public ModulesReceiver(
            Lazy<PreferenceRepository> preferenceRepository,
            @Named(DEFAULT_PREFERENCES_NAME) Lazy<SharedPreferences> defaultSharedPreferences,
            Lazy<ConnectionCheckerInteractor> connectionCheckerInteractor,
            InternetSharingInteractor internetSharingInteractor,
            CoroutineExecutor executor,
            Lazy<Handler> handler,
            Lazy<TorRestarterReconnector> torRestarterReconnector,
            Lazy<InstalledAppNamesStorage> installedAppNamesStorage,
            Lazy<PathVars> pathVars,
            Provider<FirewallNotification> firewallNotification,
            Lazy<InstalledAppsRepository> appsRepository
    ) {
        this.preferenceRepository = preferenceRepository;
        this.defaultPreferences = defaultSharedPreferences;
        this.connectionCheckerInteractor = connectionCheckerInteractor;
        this.internetSharingInteractor = internetSharingInteractor;
        this.executor = executor;
        this.handler = handler;
        this.torRestarterReconnector = torRestarterReconnector;
        this.installedAppNamesStorage = installedAppNamesStorage;
        this.pathVars = pathVars;
        this.firewallNotification = firewallNotification;
        this.appsRepository = appsRepository;
    }

    void setUsageStatistic(@Nullable UsageStatistic usageStatistic) {
        this.usageStatistic = usageStatistic;
    }

    @Override
    public void onReceive(Context context, Intent intent) {

        if (intent == null) {
            return;
        }

        String action = intent.getAction();

        if (action == null) {
            return;
        }

        Bundle extras = intent.getExtras();
        if (!action.equalsIgnoreCase(SCREEN_ON_ACTION)
                && !action.equalsIgnoreCase(SCREEN_OFF_ACTION)) {
            if (extras != null) {
                logi("ModulesReceiver received " + intent
                        + (extras.isEmpty() ? "" : " " + extras));
            } else {
                logi("ModulesReceiver received " + intent);
            }
        }

        if (this.context == null) {
            logw("ModulesReceiver context is null");
            return;
        }

        if (SCREEN_ON_ACTION.equals(action) || SCREEN_OFF_ACTION.equals(action)) {
            interactiveStateChanged(SCREEN_ON_ACTION.equals(action));
        }

        PendingResult pendingResult = goAsync();

        executor.submit("ModulesReceiver onReceive", () -> {
            try {
                intentOnReceive(intent, action);
            } catch (Exception e) {
                loge("ModulesReceiver onReceive", e, true);
            } finally {
                if (pendingResult != null) {
                    pendingResult.finish();
                }
            }
            return null;
        });


    }

    private void intentOnReceive(Intent intent, String action) {

        OperationMode mode = modulesStatus.getMode();
        if (savedOperationMode != mode) {
            savedOperationMode = mode;

            unregisterReceivers();

            registerReceivers(context);
        }

        if (action.equalsIgnoreCase(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)) {
            idleStateChanged();
        } else if (action.equalsIgnoreCase(ConnectivityManager.CONNECTIVITY_ACTION)) {
            connectivityStateChanged(intent);
        } else if (action.equalsIgnoreCase(Intent.ACTION_PACKAGE_ADDED)
                || action.equalsIgnoreCase(Intent.ACTION_PACKAGE_REMOVED)) {
            packageChanged(intent);
        } else if (action.equals(Intent.ACTION_PACKAGE_CHANGED)
                || action.equals(Intent.ACTION_PACKAGE_REPLACED)
                || action.equals(Intent.ACTION_MANAGED_PROFILE_ADDED)
                || action.equals(Intent.ACTION_MANAGED_PROFILE_REMOVED)
                || action.equals(Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE)
                || action.equals(Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE)) {
            invalidateListOfInstalledApps();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                && (action.equals(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
                || action.equals(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
                || action.equals(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
                || action.equals(Intent.ACTION_USER_UNLOCKED))) {
            invalidateListOfInstalledApps();
        } else if (action.equalsIgnoreCase(SCREEN_ON_ACTION)
                || action.equalsIgnoreCase(SCREEN_OFF_ACTION)) {
            interactiveStateChanged(intent);
        } else if (isRootMode() && (action.equalsIgnoreCase(AP_STATE_FILTER_ACTION)
                || action.equalsIgnoreCase(TETHER_STATE_FILTER_ACTION))) {
            checkInternetSharingState(intent);
        } else if (isRootMode() && (action.equalsIgnoreCase(POWER_OFF_FILTER_ACTION)
                || action.equalsIgnoreCase(SHUTDOWN_FILTER_ACTION)
                || action.equalsIgnoreCase(REBOOT_FILTER_ACTION))) {
            powerOFFDetected();
        } else if (isVpnMode() && action.equals(VPN_REVOKE_ACTION)) {
            vpnRevoked(intent.getBooleanExtra(VPN_REVOKED_EXTRA, false));
        }
    }

    void registerReceivers(Context context) {

        if (this.context == null) {
            this.context = context;
        }

        savedOperationMode = modulesStatus.getMode();

        if (!commonReceiversRegistered) {
            registerIdleStateChanged();
            registerConnectivityChanges();
            registerPackageChanged();
            registerUserProfilesChanged();
            registerInteractiveStateReceiver();
            registerVpnRevokeReceiver();
            commonReceiversRegistered = true;
        }

        if (isRootMode() && !rootReceiversRegistered) {
            registerAPisOn();
            registerUSBModemIsOn();
            registerPowerOFF();
        }

        listenConnectionSharingChanges();

        if (isRootMode() && !modulesStatus.isUseModulesWithRoot()) {
            if (rootVpnReceiverRegistered && modulesStatus.isFixTTL()) {
                unlistenVpnConnectivityChanges();
                rootVpnReceiverRegistered = false;
            } else if (!rootVpnReceiverRegistered && !modulesStatus.isFixTTL()) {
                listenVpnConnectivityChanges();
                rootVpnReceiverRegistered = true;
            }
        } else if (rootVpnReceiverRegistered) {
            unlistenVpnConnectivityChanges();
            rootVpnReceiverRegistered = false;
        }

        if ((isVpnMode() || isRootMode()) && firewallNotificationReceiver == null) {
            registerFirewallReceiver();
        } else if (!(isVpnMode() || isRootMode()) && firewallNotificationReceiver != null) {
            unregisterFirewallReceiver();
        }

    }

    void unregisterReceivers() {

        unlistenConnectionSharingChanges();
        unlistenDefaultNetworkMetering();

        if (context == null) {
            return;
        }

        if (commonReceiversRegistered) {
            try {
                context.unregisterReceiver(this);
            } catch (Exception e) {
                logw("ModulesReceiver unregisterReceivers", e);
            }
            commonReceiversRegistered = false;
            rootReceiversRegistered = false;
        }

        if (commonNetworkCallback != null) {
            unlistenNetworkChanges();
            commonNetworkCallback = null;
        }

        if (firewallNotificationReceiver != null) {
            unregisterFirewallReceiver();
        }

        if (vpnConnectivityReceiver != null) {
            unlistenVpnConnectivityChanges();
            vpnRevoked = false;
        }
    }

    private void registerIdleStateChanged() {
        IntentFilter ifIdle = new IntentFilter();
        ifIdle.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        context.registerReceiver(this, ifIdle);
        commonReceiversRegistered = true;
    }

    private void registerConnectivityChanges() {
        try {
            listenNetworkChanges();
        } catch (Exception e) {
            logw("ModulesReceiver registerConnectivityChanges", e);
            listenConnectivityChanges();
        }
        if (isRootMode()) {
            listenDefaultNetworkMetering();
        }
    }

    private void listenDefaultNetworkMetering() {
        modulesStatus.setNetworkMetered(true);
        if (!tryRegisterDefaultMeteringCallback()) {
            registerDefaultMeteringReceiver();
        }
    }

    private boolean tryRegisterDefaultMeteringCallback() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return false;
        }
        ConnectivityManager.NetworkCallback callback = createDefaultMeteringCallback();
        defaultMeteringCallback = callback;
        try {
            cm.registerDefaultNetworkCallback(callback);
            return true;
        } catch (Exception e) {
            defaultMeteringCallback = null;
            logw("ModulesReceiver register default metering callback", e);
            return false;
        }
    }

    private void registerDefaultMeteringReceiver() {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public synchronized void onReceive(Context context, Intent intent) {
                if (defaultMeteringReceiver == this && isRootMode()) {
                    modulesStatus.setNetworkMetered(NetworkChecker.isMeteredNetwork(context));
                }
            }
        };
        defaultMeteringReceiver = receiver;
        try {
            context.registerReceiver(receiver, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        } catch (Exception e) {
            defaultMeteringReceiver = null;
            logw("ModulesReceiver register default metering receiver", e);
        }
    }

    private ConnectivityManager.NetworkCallback createDefaultMeteringCallback() {
        return new ConnectivityManager.NetworkCallback() {
            private Network currentNetwork;

            private boolean isActive() {
                return defaultMeteringCallback == this && isRootMode();
            }

            @Override public synchronized void onAvailable(@NonNull Network network) {
                if (isActive() && !network.equals(currentNetwork)) {
                    currentNetwork = network;
                    modulesStatus.setNetworkMetered(true);
                }
            }

            @Override public synchronized void onCapabilitiesChanged(
                    @NonNull Network network, @NonNull NetworkCapabilities capabilities) {
                if (isActive() && network.equals(currentNetwork)) {
                    modulesStatus.setNetworkMetered(
                            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
                }
            }

            @Override public synchronized void onLost(@NonNull Network network) {
                if (isActive() && network.equals(currentNetwork)) {
                    currentNetwork = null;
                    modulesStatus.setNetworkMetered(true);
                }
            }
        };
    }

    private void unlistenDefaultNetworkMetering() {
        ConnectivityManager.NetworkCallback callback = defaultMeteringCallback;
        BroadcastReceiver receiver = defaultMeteringReceiver;
        if (callback != null) {
            synchronized (callback) {
                defaultMeteringCallback = null;
            }
        }
        if (receiver != null) {
            synchronized (receiver) {
                defaultMeteringReceiver = null;
            }
        }
        if (callback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    cm.unregisterNetworkCallback(callback);
                }
            } catch (Exception e) {
                logw("ModulesReceiver unregister default metering callback", e);
            }
        }
        if (receiver != null) {
            try {
                context.unregisterReceiver(receiver);
            } catch (Exception e) {
                logw("ModulesReceiver unregister default metering receiver", e);
            }
        }
        if (callback != null || receiver != null) {
            modulesStatus.setNetworkMetered(true);
        }
    }

    private void registerAPisOn() {
        IntentFilter apStateChanged = new IntentFilter();
        apStateChanged.addAction(AP_STATE_FILTER_ACTION);
        context.registerReceiver(this, apStateChanged);
        rootReceiversRegistered = true;
    }

    private void registerUSBModemIsOn() {
        IntentFilter apStateChanged = new IntentFilter();
        apStateChanged.addAction(TETHER_STATE_FILTER_ACTION);
        context.registerReceiver(this, apStateChanged);
        rootReceiversRegistered = true;
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerPowerOFF() {
        IntentFilter powerOFF = new IntentFilter();
        powerOFF.addAction(SHUTDOWN_FILTER_ACTION);
        powerOFF.addAction(POWER_OFF_FILTER_ACTION);
        powerOFF.addAction(REBOOT_FILTER_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(this, powerOFF, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(this, powerOFF);
        }
        rootReceiversRegistered = true;
    }

    private void registerPackageChanged() {
        // Events may have been missed while this receiver was not registered.
        invalidateListOfInstalledApps();
        IntentFilter ifPackage = new IntentFilter();
        ifPackage.addAction(Intent.ACTION_PACKAGE_ADDED);
        ifPackage.addAction(Intent.ACTION_PACKAGE_REMOVED);
        ifPackage.addAction(Intent.ACTION_PACKAGE_REPLACED);
        ifPackage.addAction(Intent.ACTION_PACKAGE_CHANGED);
        ifPackage.addDataScheme("package");
        context.registerReceiver(this, ifPackage);
    }

    private void registerUserProfilesChanged() {
        IntentFilter ifProfile = new IntentFilter();
        ifProfile.addAction(Intent.ACTION_MANAGED_PROFILE_ADDED);
        ifProfile.addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED);
        ifProfile.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE);
        ifProfile.addAction(Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ifProfile.addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE);
            ifProfile.addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE);
            ifProfile.addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED);
            ifProfile.addAction(Intent.ACTION_USER_UNLOCKED);
        }
        context.registerReceiver(this, ifProfile);
    }

    private void listenNetworkChanges() {

        logi("ModulesReceiver start listening to network changes");

        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkRequest.Builder builder = new NetworkRequest.Builder();
        builder.addTransportType(TRANSPORT_WIFI)
                .addTransportType(TRANSPORT_ETHERNET)
                .addTransportType(TRANSPORT_CELLULAR)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                builder.addTransportType(NetworkCapabilities.TRANSPORT_SATELLITE);
            } catch (IllegalArgumentException e) {
                logw("ModulesReceiver satellite transport is unavailable");
            }
        }

        if (isVpnMode()) {
            builder.removeTransportType(NetworkCapabilities.TRANSPORT_VPN);
        } else {
            builder.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
        }

        builder.removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);

        ConnectivityManager.NetworkCallback nc = createNetworkCallback(cm,
                Build.VERSION.SDK_INT < Build.VERSION_CODES.O);

        if (cm != null) {
            setNetworkAvailable(false);
            cm.registerNetworkCallback(builder.build(), nc);
            commonNetworkCallback = nc;
        }
    }

    private ConnectivityManager.NetworkCallback createNetworkCallback(
            ConnectivityManager cm, boolean trackLegacyLinks
    ) {
        return new ConnectivityManager.NetworkCallback() {
            private final Pattern SIGNAL_STRENGTH_PATTERN = Pattern.compile("SignalStrength: ?-(\\d+)");
            private static final int SIGNAL_STRENGTH_THRESHOLD = 20;
            private volatile Boolean connected = null;
            private final Set<Integer> validated = new HashSet<>();
            private final Map<Integer, List<InetAddress>> networkToDns = new HashMap<>();
            private final Map<Integer, String> networkToNat64 = new HashMap<>();
            private final Map<Network, LinkProperties> legacyLinks = new HashMap<>();
            // A cached network can become active again without any new link properties.
            private Network lastRecoveredNetwork;
            private LinkProperties lastRecoveredLinks;
            private Network probeNetwork;
            private final Object dnsRestartLock = new Object();
            private boolean dnsChanged;
            private String desiredNat64 = "";
            private Object restartTask;
            private volatile int activeNetwork = 0;
            private final Map<Network, Integer> networks = new HashMap<>();
            private final Map<Network, NetworkCapabilities> capabilitiesByNetwork = new HashMap<>();
            private volatile int savedSignalStrength = 0;

            @Override
            public void onAvailable(@NonNull Network network) {

                Boolean lastConnected = connected;

                if (isExcludedNetwork(network)) {
                    logi("ModulesReceiver available excluded network=" + network + " connected=" + lastConnected);
                    return;
                } else {
                    logi("ModulesReceiver available network=" + network + " connected=" + lastConnected);
                }

                int lastActiveNetwork = activeNetwork;
                int networkId = getNetworkId(network);
                boolean active = isActiveNetwork(cm, network);
                boolean selectedNetwork = networks.isEmpty()
                        || !networks.containsValue(lastActiveNetwork)
                        || active
                        || networkId < activeNetwork;
                if (selectedNetwork) {
                    activeNetwork = networkId;
                    updateProbeNetwork(network);
                }
                
                if (lastActiveNetwork != activeNetwork) {
                    manageNat64AndDns(
                            networkToNat64.get(activeNetwork),
                            networkToDns.get(activeNetwork),
                            networkToDns.get(lastActiveNetwork)
                    );
                }

                setNetworkAvailable(true);

                if (lastConnected == null || !lastConnected) {
                    if (isVpnMode() || isRootMode()) {
                        setInternetAvailable(true);
                    }
                }

                connected = true;

                if (isVpnMode() && !vpnRevoked) {
                    reload(VPNReason.NETWORK_AVAILABLE, context);
                } else if (isRootMode()) {
                    updateIptablesRules(false);
                    resetArpScanner(true);
                } else if (isProxyMode() || vpnRevoked) {
                    resetArpScanner(true);
                }

                // Availability can select a preferred transport before Android activates it.
                // Keep the previous baseline so activation still reconciles cached properties.
                if (trackLegacyLinks && active) {
                    rememberLegacyRecovery(network);
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !networks.containsKey(network)) {
                    PrivateDnsProxyManager.INSTANCE.checkPrivateDNSAndProxy(
                            context, null, isPreventDnsLeaks()
                    );
                }

                networks.put(network, networkId);
                if (!isRootMode()) {
                    updateNetworkMetering();
                }
            }

            @Override
            public void onLinkPropertiesChanged(@NonNull Network network, @NonNull LinkProperties linkProperties) {

                logi("ModulesReceiver changed link properties=" + linkProperties);

                if (isExcludedNetwork(network)) {
                    return;
                }

                int networkId = getNetworkId(network);
                boolean legacyLinkChanged = false;
                LinkProperties lastLink = trackLegacyLinks ? legacyLinks.get(network) : null;
                if (trackLegacyLinks && (!linkProperties.equals(lastLink)
                        // Older LinkProperties.equals compares only the IPs, not their prefixes/flags.
                        || lastLink.getLinkAddresses().size() != linkProperties.getLinkAddresses().size()
                        || !new HashSet<>(lastLink.getLinkAddresses()).containsAll(linkProperties.getLinkAddresses()))) {
                    legacyLinkChanged = true;
                    // Include stacked links (for example CLAT), addresses, routes and MTU.
                    // The public SDK has no LinkProperties copy constructor.
                    Parcel parcel = Parcel.obtain();
                    try {
                        linkProperties.writeToParcel(parcel, 0);
                        parcel.setDataPosition(0);
                        legacyLinks.put(network, LinkProperties.CREATOR.createFromParcel(parcel));
                    } finally {
                        parcel.recycle();
                    }
                }

                boolean active = isActiveNetwork(cm, network);
                if (networks.isEmpty() || active) {
                    activeNetwork = networkId;
                    connected = true;
                    updateProbeNetwork(network);
                }

                setNetworkAvailable(true);

                // Make sure the right DNS servers are being used
                List<InetAddress> dns = linkProperties.getDnsServers();

                String nat64 = getNat64Prefix(linkProperties);

                String lastNat64 = networkToNat64.get(networkId);
                if (lastNat64 == null) {
                    lastNat64 = "";
                }
                networkToNat64.put(networkId, nat64);

                List<InetAddress> lastDns = networkToDns.get(networkId);
                networkToDns.put(networkId, dns);

                networks.put(network, networkId);
                if (!isRootMode()) {
                    updateNetworkMetering();
                }

                if (networkId == activeNetwork
                        && (legacyLinkChanged || !same(lastDns, dns) || !lastNat64.equals(nat64)
                        || trackLegacyLinks && active && !network.equals(lastRecoveredNetwork))) {

                    logi("DNS cur: " + TextUtils.join(",", dns) +
                            " prv: " + TextUtils.join(",", lastDns != null ? lastDns : Collections.emptyList()) +
                            " NAT64 cur: " + nat64 + " prev: " + lastNat64);

                    connectionCheckerInteractor.get().onNetworkChanged();

                    if (active) {
                        manageNat64AndDns(nat64, dns,
                                trackLegacyLinks && lastRecoveredLinks != null
                                        ? lastRecoveredLinks.getDnsServers() : lastDns);
                    }

                    if (isRootMode()) {
                        updateIptablesRules(false);
                    }

                    if (isVpnMode() && !vpnRevoked) {
                        setInternetAvailable(false);
                        reload(VPNReason.LINK_PROPERTIES_CHANGED, context);
                    } else if (isRootMode() || vpnRevoked) {
                        resetArpScanner();
                        checkInternetConnection();
                    } else if (isProxyMode()) {
                        resetArpScanner();
                    }

                    if (trackLegacyLinks && active) {
                        rememberLegacyRecovery(network);
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        PrivateDnsProxyManager.INSTANCE.checkPrivateDNSAndProxy(
                                context, linkProperties, isPreventDnsLeaks()
                        );
                    }
                }

            }

            private void rememberLegacyRecovery(Network network) {
                lastRecoveredNetwork = network;
                // Reuse the immutable snapshot; later cache updates must not change this baseline.
                lastRecoveredLinks = legacyLinks.get(network);
            }

            private int getNetworkId(Network network) {
                int current = networkToId(cm, network);
                Integer cached = networks.get(network);
                return current == UNKNOWN_NETWORK_HASH && cached != null ? cached : current;
            }

            private boolean isExcludedNetwork(Network network) {
                NetworkCapabilities capabilities = capabilitiesByNetwork.get(network);
                if (capabilities == null && cm != null) {
                    capabilities = cm.getNetworkCapabilities(network);
                    if (capabilities != null) {
                        capabilitiesByNetwork.put(network, capabilities);
                    }
                }
                return capabilities != null
                        && (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        || isServiceOnlyCellularNetwork(capabilities));
            }

            private void updateProbeNetwork(@Nullable Network network) {
                if (!Objects.equals(network, probeNetwork)) {
                    probeNetwork = network;
                    connectionCheckerInteractor.get().onNetworkChanged();
                }
            }

            private void updateNetworkMetering() {
                boolean metered = true;
                boolean selectedValidated = false;
                int selectedTransport = UNKNOWN_NETWORK_HASH;
                for (Map.Entry<Network, Integer> entry : networks.entrySet()) {
                    int transport = entry.getValue();
                    if (transport == UNKNOWN_NETWORK_HASH) {
                        continue;
                    }
                    NetworkCapabilities capabilities = capabilitiesByNetwork.get(entry.getKey());
                    if (isServiceOnlyCellularNetwork(capabilities)) {
                        continue;
                    }
                    boolean networkValidated = capabilities != null
                            && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    boolean networkMetered = capabilities == null
                            || !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                    // Match the VPN's validated-first Ethernet/Wi-Fi/cellular/satellite preference.
                    if (networkValidated && !selectedValidated
                            || networkValidated == selectedValidated && transport < selectedTransport) {
                        selectedValidated = networkValidated;
                        selectedTransport = transport;
                        metered = networkMetered;
                    } else if (networkValidated == selectedValidated && transport == selectedTransport) {
                        metered |= networkMetered;
                    }
                }
                modulesStatus.setNetworkMetered(metered);
            }

            private String getNat64Prefix(LinkProperties linkProperties) {
                if (isRootMode() || isDNSCryptBlockIPv6()) {
                    return "";
                }
                String prefix = "";
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (linkProperties.getNat64Prefix() != null) {
                        prefix = linkProperties.getNat64Prefix().toString();
                    }
                } else {
                    return Utils.getNat64PrefixFromLegacyLinkProperties(linkProperties.toString());
                }
                return Utils.isValidDns64Prefix(prefix) ? prefix : "";
            }

            private void manageNat64AndDns(
                    String nat64,
                    @Nullable List<InetAddress> dns,
                    @Nullable List<InetAddress> lastDns
            ) {

                if (nat64 == null) {
                    nat64 = "";
                }

                synchronized (dnsRestartLock) {
                    // Update even when this target matches the saved configuration: a pending
                    // write may still be applying a different network's prefix.
                    desiredNat64 = nat64;
                    dnsChanged |= isRestartNeeded(lastDns, dns);
                    boolean prefixChanged = nat64.isEmpty() ? isNat64Active()
                            : !isNat64Active() || !nat64.equals(getSavedNat64Prefix());
                    if (restartTask != null || (!prefixChanged && !dnsChanged)) {
                        return;
                    }
                    Object task = new Object();
                    restartTask = task;
                    boolean posted = handler.get().postDelayed(() ->
                            executor.submit("ModulesReceiver reconcile DNS", () -> {
                                reconcileNat64AndDns(task);
                                return null;
                            }).invokeOnCompletion(error -> {
                                synchronized (dnsRestartLock) {
                                    // Also release a job cancelled before its worker starts.
                                    if (restartTask == task) restartTask = null;
                                }
                                return null;
                            }), RESTART_DNSCRYPT_DELAY_SEC * 1000);
                    if (!posted) restartTask = null;
                }
            }

            private void reconcileNat64AndDns(Object task) {
                boolean restart = false;
                while (true) {
                    String prefix;
                    synchronized (dnsRestartLock) {
                        prefix = desiredNat64;
                        restart |= dnsChanged;
                        dnsChanged = false;
                    }
                    // One worker owns all writes; callbacks never wait for file I/O.
                    if (prefix.isEmpty() && isNat64Active()) {
                        restart |= updateDNSCryptNat64Prefix(false, getSavedNat64Prefix());
                    } else if (!prefix.isEmpty()
                            && (!isNat64Active() || !prefix.equals(getSavedNat64Prefix()))) {
                        restart |= updateDNSCryptNat64Prefix(true, prefix);
                    }
                    synchronized (dnsRestartLock) {
                        if (prefix.equals(desiredNat64) && !dnsChanged) {
                            if (restartTask == task) restartTask = null;
                            break;
                        }
                    }
                }
                if (restart) restartDNSCryptIfRunning();
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities networkCapabilities) {

                if (!networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                    return;
                }

                if (isServiceOnlyCellularNetwork(networkCapabilities)) {
                    if (networks.containsKey(network)) {
                        onLost(network);
                    }
                    capabilitiesByNetwork.put(network, networkCapabilities);
                    return;
                }
                NetworkCapabilities previousCapabilities = capabilitiesByNetwork.put(network, networkCapabilities);
                if (isServiceOnlyCellularNetwork(previousCapabilities)) {
                    onAvailable(network);
                }

                int networkId = networkToId(networkCapabilities);
                Integer cachedId = networks.get(network);
                if (networkId == UNKNOWN_NETWORK_HASH && cachedId != null) networkId = cachedId;
                boolean legacyHandover = trackLegacyLinks && !network.equals(lastRecoveredNetwork);
                boolean active = isActiveNetwork(cm, network);
                if (networks.isEmpty() || active) {
                    activeNetwork = networkId;
                    connected = true;
                    updateProbeNetwork(network);
                }

                Boolean lastConnected = connected;

                setNetworkAvailable(true);

                boolean networkValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);

                int validatedNetworksCount = validated.size();
                if (networkValidated) {
                    validated.add(networkId);
                } else {
                    validated.remove(networkId);
                }

                if ((lastConnected == null || !lastConnected || validatedNetworksCount != validated.size()
                        || legacyHandover) && active) {

                    connectionCheckerInteractor.get().onNetworkChanged();

                    if (legacyHandover) {
                        LinkProperties cached = legacyLinks.get(network);
                        if (cached != null) {
                            manageNat64AndDns(getNat64Prefix(cached), cached.getDnsServers(),
                                    lastRecoveredLinks == null ? null : lastRecoveredLinks.getDnsServers());
                        }
                    }

                    if (isVpnMode()) {
                        if (vpnRevoked) {
                            resetArpScanner();
                            checkInternetConnection();
                        } else {
                            setInternetAvailable(false);
                            reload(VPNReason.CONNECTED_STATE_CHANGED, context);
                        }
                        logi("ModulesReceiver changed capabilities=" + network);
                    } else if (isRootMode()) {
                        updateIptablesRules(false);
                        resetArpScanner();
                        checkInternetConnection();
                        logi("ModulesReceiver changed capabilities=" + network);
                    } else if (isProxyMode()) {
                        resetArpScanner();
                        logi("ModulesReceiver changed capabilities=" + network);
                    }
                    if (trackLegacyLinks) {
                        rememberLegacyRecovery(network);
                    }
                } else if (modulesStatus.getTorState() == RUNNING
                        && (isVpnMode() || isRootMode())) {
                    Matcher matcher = SIGNAL_STRENGTH_PATTERN.matcher(networkCapabilities.toString());
                    if (matcher.find()) {
                        String signalStrength = matcher.group(1);
                        if (signalStrength != null) {
                            int signal_strength = Integer.parseInt(signalStrength);
                            if (Math.abs(signal_strength - savedSignalStrength) > SIGNAL_STRENGTH_THRESHOLD
                                    && isCheckingInternetConnection.compareAndSet(false, true)) {
                                checkInternetConnectionWithDelay();
                                logi("ModulesReceiver changed signal strength. "
                                        + "Network " + network + " "
                                        + "SignalStrength " + signalStrength);
                            }
                            savedSignalStrength = signal_strength;
                        }
                    } else if (isActiveNetwork(cm, network)
                            && isCheckingInternetConnection.compareAndSet(false, true)) {
                        checkInternetConnectionWithDelay();
                        logi("ModulesReceiver network has changed. "
                                + "Network " + network);
                    }
                }

                networks.put(network, networkId);
                if (!isRootMode()) {
                    updateNetworkMetering();
                }

            }

            @Override
            public void onLost(@NonNull Network network) {

                capabilitiesByNetwork.remove(network);
                Integer lostId = networks.remove(network);
                if (lostId == null) {
                    logi("ModulesReceiver lost untracked network=" + network);
                    return;
                }
                logi("ModulesReceiver lost network=" + network + " connected=false");

                legacyLinks.remove(network);
                if (network.equals(lastRecoveredNetwork)) {
                    lastRecoveredNetwork = null;
                    lastRecoveredLinks = null;
                }
                if (!networks.containsValue(lostId)) validated.remove(lostId);
                int lastActiveNetwork = activeNetwork;
                if (networks.size() == 1) {
                    activeNetwork = networks.values().iterator().next();
                } else {
                    int hash = getActiveNetworkHash(cm);
                    if (hash != UNKNOWN_NETWORK_HASH) {
                        activeNetwork = getActiveNetworkHash(cm);
                    }
                }
                connected = !networks.isEmpty();
                if (!connected) {
                    savedSignalStrength = 0;
                }
                setNetworkAvailable(connected);
                if (!isRootMode()) {
                    updateNetworkMetering();
                }

                if (network.equals(probeNetwork)) {
                    updateProbeNetwork(null);
                }

                if (isNetworkAvailable() && !networks.isEmpty() && lastActiveNetwork != activeNetwork) {
                    manageNat64AndDns(
                            networkToNat64.get(activeNetwork),
                            networkToDns.get(activeNetwork),
                            networkToDns.get(lastActiveNetwork)
                    );
                }

                if (isVpnMode() && !vpnRevoked) {
                    setInternetAvailable(false);
                    reload(VPNReason.NETWORK_LOST, context);
                } else if (isVpnMode() && vpnRevoked) {
                    setInternetAvailable(false);
                    resetArpScanner(false);
                } else if (isRootMode()) {
                    setInternetAvailable(false);
                    updateIptablesRules(false);
                    resetArpScanner(false);
                } else if (isProxyMode()) {
                    resetArpScanner(false);
                }
            }

            boolean same(List<InetAddress> last, List<InetAddress> current) {
                if (last == null || current == null)
                    return false;
                if (last.size() != current.size())
                    return false;

                for (int i = 0; i < current.size(); i++)
                    if (!last.get(i).equals(current.get(i)))
                        return false;

                return true;
            }

            boolean isRestartNeeded(
                    @Nullable List<InetAddress> last,
                    @Nullable List<InetAddress> current
            ) {
                //Do not restart after the app start or if the network does not propagate DNS
                if (last == null || current == null) {
                    return false;
                }
                //Do not restart if network just advertises additional DNS
                for (InetAddress address : current) {
                    if (last.contains(address)) {
                        return false;
                    }
                }
                if (last.size() != current.size()) {
                    return true;
                }
                return !new HashSet<>(last).containsAll(current);
            }

            boolean isNat64Active() {
                return defaultPreferences.get().getBoolean(DNSCRYPT_DNS64, false);
            }

            void saveNat64Active(boolean active) {
                defaultPreferences.get().edit().putBoolean(DNSCRYPT_DNS64, active).apply();
            }

            String getSavedNat64Prefix() {
                return defaultPreferences.get().getString(DNSCRYPT_DNS64_PREFIX, "64:ff9b::/96");
            }

            void saveNat64Prefix(String prefix) {
                defaultPreferences.get().edit().putString(DNSCRYPT_DNS64_PREFIX, prefix).apply();
            }

            boolean isDNSCryptBlockIPv6() {
                return defaultPreferences.get().getBoolean(DNSCRYPT_BLOCK_IPv6, false);
            }

            boolean updateDNSCryptNat64Prefix(boolean active, String prefix) {
                if (active && !Utils.isValidDns64Prefix(prefix)) {
                    return false;
                }
                boolean consumed = false;
                Pattern pattern = Pattern.compile("#?prefix ?= ?\\['" + IPv6_REGEX_NO_BOUNDS + "/\\d+']");
                List<String> conf = FileManager.readTextFileSynchronous(
                        context,
                        pathVars.get().getDnscryptConfPath()
                );
                String prefixLine;
                if (active) {
                    prefixLine = "prefix = ['" + prefix + "']";
                } else {
                    prefixLine = "#prefix = ['" + prefix + "']";
                }
                if (!pattern.matcher(prefixLine).matches()) {
                    return false;
                }
                for (int i = 0; i < conf.size(); i++) {
                    String line = conf.get(i);
                    if (pattern.matcher(line).matches() && !line.equals(prefixLine)) {
                        conf.set(i, prefixLine);
                        consumed = true;
                        break;
                    }
                }

                if (consumed) {
                    if (!FileManager.writeTextFileSynchronous(
                            context,
                            pathVars.get().getDnscryptConfPath(),
                            conf
                    )) return false;
                    saveNat64Active(active);
                    saveNat64Prefix(prefix);
                }

                return consumed;
            }

            private void restartDNSCryptIfRunning() {
                if (modulesStatus.getDnsCryptState() == RUNNING
                        && modulesStatus.isDnsCryptReady()
                        && isNetworkAvailable()) {
                    logi("Restart DNSCrypt on network DNS change");
                    ModulesRestarter.restartDNSCrypt(context);
                }
            }
        };
    }

    private boolean isPreventDnsLeaks() {
        return defaultPreferences.get().getBoolean(PREVENT_DNS_LEAKS, false);
    }

    private void unlistenNetworkChanges() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            cm.unregisterNetworkCallback((ConnectivityManager.NetworkCallback) commonNetworkCallback);
            setNetworkAvailable(false);
        }
    }

    private void listenConnectivityChanges() {
        logi("ModulesReceiver start listening to connectivity changes");
        setNetworkAvailable(false);
        IntentFilter ifConnectivity = new IntentFilter();
        ifConnectivity.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        context.registerReceiver(this, ifConnectivity);
        commonReceiversRegistered = true;
    }

    private void registerFirewallReceiver() {
        FirewallNotification receiver = firewallNotification.get();
        receiver.registerFirewallReceiver(context);
        firewallNotificationReceiver = receiver;
    }

    private void unregisterFirewallReceiver() {

        try {
            FirewallNotification.unregisterFirewallReceiver(context, firewallNotificationReceiver);
        } catch (Exception e) {
            logw("ModulesReceiver unregisterFirewallReceiver", e);
        }

        firewallNotificationReceiver = null;
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerVpnRevokeReceiver() {
        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(VPN_REVOKE_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(this, intentFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(this, intentFilter);
        }
    }

    private void listenVpnConnectivityChanges() {

        logi("ModulesReceiver start listening to vpn connectivity changes");

        vpnConnectivityReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int networkType = intent.getIntExtra(
                        ConnectivityManager.EXTRA_NETWORK_TYPE,
                        ConnectivityManager.TYPE_DUMMY
                );
                if (networkType == ConnectivityManager.TYPE_VPN) {
                    if (isVpnMode()) {
                        checkVpnRestoreAfterRevoke();
                    } else if (isRootMode()
                            && !modulesStatus.isUseModulesWithRoot()
                            && !modulesStatus.isFixTTL()) {
                        connectivityStateChanged(new Intent("VPN connectivity changed"));
                    }
                }
            }
        };

        IntentFilter ifConnectivity = new IntentFilter();
        ifConnectivity.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        context.registerReceiver(vpnConnectivityReceiver, ifConnectivity);
    }

    private void unlistenVpnConnectivityChanges() {

        if (vpnConnectivityReceiver != null) {
            logi("ModulesReceiver stop listening to vpn connectivity changes");
            try {
                context.unregisterReceiver(vpnConnectivityReceiver);
            } catch (Exception e) {
                logw("ModulesReceiver unlistenVpnConnectivityChanges", e);
            } finally {
                vpnConnectivityReceiver = null;
            }
        }
    }

    private void registerInteractiveStateReceiver() {
        IntentFilter screenIntentFilter = new IntentFilter();
        screenIntentFilter.addAction(SCREEN_ON_ACTION);
        screenIntentFilter.addAction(SCREEN_OFF_ACTION);
        context.registerReceiver(this, screenIntentFilter);
        setCurrentInteractiveState();
        commonReceiversRegistered = true;
    }

    private void setCurrentInteractiveState() {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        updateInteractiveState(pm != null ? pm.isInteractive() : modulesStatus.isDeviceInteractive());
    }

    private void updateInteractiveState(boolean interactive) {
        boolean changed = modulesStatus.isDeviceInteractive() != interactive;
        modulesStatus.setDeviceInteractive(interactive);
        if (changed) {
            connectionCheckerInteractor.get().onInteractiveStateChanged();
        }
        UsageStatistic statistic = usageStatistic;
        if (statistic != null) {
            statistic.onInteractiveStateChanged();
        }
    }

    private void idleStateChanged() {

        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            logi("ModulesReceiver device idle=" + pm.isDeviceIdleMode());
        }

        if (pm != null && !pm.isDeviceIdleMode()) {
            if (isVpnMode() && !vpnRevoked) {
                setInternetAvailable(false);
                reload(VPNReason.IDLE_STATE_CHANGED, context);
            } else if (isVpnMode() && vpnRevoked) {
                resetArpScanner();
                checkInternetConnection();
            } else if (isRootMode()) {
                updateIptablesRules(false);
                resetArpScanner();
                checkInternetConnection();
            } else if (isProxyMode()) {
                resetArpScanner();
            }
        }
    }

    private void connectivityStateChanged(Intent intent) {

        if (intent == null) {
            return;
        }

        logi("ModulesReceiver connectivityStateChanged received " + intent);

        Object network = intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK_INFO);

        if (!isRootMode()) {
            modulesStatus.setNetworkMetered(NetworkChecker.isMeteredNetwork(context));
        }

        if (isVpnMode()) {
            // Filter VPN connectivity changes
            int networkType = intent.getIntExtra(ConnectivityManager.EXTRA_NETWORK_TYPE, ConnectivityManager.TYPE_DUMMY);
            if (networkType == ConnectivityManager.TYPE_VPN)
                return;

            if (network instanceof NetworkInfo) {
                setNetworkAvailable(((NetworkInfo) network).isConnectedOrConnecting());
            }

            if (vpnRevoked) {
                resetArpScanner();
                checkInternetConnection();
            } else {
                setInternetAvailable(false);
                reload(VPNReason.CONNECTIVITY_CHANGED, context);
            }

        } else if (isRootMode()) {
            if (network instanceof NetworkInfo) {
                setNetworkAvailable(((NetworkInfo) network).isConnectedOrConnecting());
            }
            updateIptablesRules(false);
            resetArpScanner();
            checkInternetConnection();
        } else if (isProxyMode()) {
            if (network instanceof NetworkInfo) {
                setNetworkAvailable(((NetworkInfo) network).isConnectedOrConnecting());
            }
            resetArpScanner();
        }
    }

    private void interactiveStateChanged(boolean interactive) {
        updateInteractiveState(interactive);
    }

    private void interactiveStateChanged(Intent intent) {

        if (SCREEN_ON_ACTION.equals(intent.getAction())) {

            ConnectionCheckerInteractor interactor = connectionCheckerInteractor.get();
            if (!interactor.getNetworkConnectionResult()) {
                interactor.checkNetworkConnection();
            }
            if (!interactor.getInternetConnectionResult()) {
                interactor.checkInternetConnection();
            } else if (interactor.getNetworkConnectionResult()
                    && modulesStatus.getTorState() == RUNNING
                    && (isVpnMode() || isRootMode())) {
                interactor.checkInternetConnectionIfStale();
            }
        }
    }

    private void listenConnectionSharingChanges() {
        setSharingChecksActive(isRootMode());
        if (isRootMode() && !sharingObserverRegistered) {
            internetSharingInteractor.addListener(sharingStateChanged);
            sharingObserverRegistered = true;
        } else if (!isRootMode() && sharingObserverRegistered) {
            internetSharingInteractor.removeListener(sharingStateChanged);
            sharingObserverRegistered = false;
        }
    }

    private void unlistenConnectionSharingChanges() {
        setSharingChecksActive(false);
        if (sharingObserverRegistered) {
            internetSharingInteractor.removeListener(sharingStateChanged);
            sharingObserverRegistered = false;
        }
    }

    private final Runnable sharingStateChanged = () -> {
        if (context != null && isRootMode()) {
            checkInternetSharingState(new Intent(AP_STATE_FILTER_ACTION));
        }
    };

    private synchronized void setSharingChecksActive(boolean active) {
        sharingChecksActive = active;
        if (!active) {
            sharingCheckToken = null;
            if (checkTetheringTask != null) {
                checkTetheringTask.cancel(null);
                checkTetheringTask = null;
            }
            lastTetheredInterfaces = Collections.emptySet();
        }
    }

    @SuppressWarnings("unchecked")
    private synchronized void checkInternetSharingState(Intent intent) {

        if (!sharingChecksActive) return;

        if (checkTetheringTask != null && !checkTetheringTask.isCompleted()) {
            if (TETHER_STATE_FILTER_ACTION.equals(intent.getAction())) {
                checkTetheringTask.cancel(new CancellationException());
            } else {
                return;
            }
        }

        final Object token = new Object();
        sharingCheckToken = token;
        checkTetheringTask = executor.execute("ModulesReceiver checkTetheringTask", () -> {
            boolean wifiAccessPointOn;
            boolean usbTetherOn;
            LocalIpv4Interface hotspot;
            Set<LocalIpv4Interface> tetheredInterfaces;
            String action = intent.getAction();

            try {

                List<String> tetherList = null;
                Serializable serializable = IntentCompat.getSerializableExtra(intent, EXTRA_ACTIVE_TETHER, Serializable.class);
                if (serializable == null) serializable = IntentCompat.getSerializableExtra(intent, "activeArray", Serializable.class);
                if (serializable instanceof List) {
                    tetherList = (List<String>) serializable;
                } else if (serializable instanceof String[]) {
                    tetherList = java.util.Arrays.asList((String[]) serializable);
                }

                TimeUnit.SECONDS.sleep(DELAY_BEFORE_CHECKING_INTERNET_SHARING_SEC);

                InternetSharingInteractor interactor = internetSharingInteractor;
                synchronized (this) {
                    if (!sharingChecksActive || sharingCheckToken != token) return null;
                    if (tetherList != null) {
                        interactor.setTetherInterfaceNames(tetherList);
                    } else if (TETHER_STATE_FILTER_ACTION.equals(action)) {
                        interactor.setTetherInterfaceNames(null);
                    }
                }
                TetheringState state = interactor.getTetheringState();
                hotspot = state.getHotspot();
                wifiAccessPointOn = hotspot != null;
                usbTetherOn = state.getUsbTetherOn();
                tetheredInterfaces = new HashSet<>(interactor.getTetheredIpv4Interfaces());

            } catch (InterruptedException ignored) {
                logi("ModulesReceiver checkInternetSharingState action " + action + " interrupted");
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                loge("ModulesReceiver checkInternetSharingState exception", e);
                return null;
            }

            synchronized (this) {
                if (!sharingChecksActive || sharingCheckToken != token) return null;

                PreferenceRepository preferences = preferenceRepository.get();

                if (!lastTetheredInterfaces.equals(tetheredInterfaces)) {
                    modulesStatus.setIptablesRulesUpdateRequested(context, true);
                }
                lastTetheredInterfaces = tetheredInterfaces;

                if (wifiAccessPointOn && !preferences.getBoolPreference(WIFI_ACCESS_POINT_IS_ON)) {
                    preferences.setBoolPreference(WIFI_ACCESS_POINT_IS_ON, true);
                    modulesStatus.setIptablesRulesUpdateRequested(context, true);
                } else if (!wifiAccessPointOn && preferences.getBoolPreference(WIFI_ACCESS_POINT_IS_ON)) {
                    preferences.setBoolPreference(WIFI_ACCESS_POINT_IS_ON, false);
                    modulesStatus.setIptablesRulesUpdateRequested(context, true);
                }

                if (usbTetherOn && !preferences.getBoolPreference(PreferenceKeys.USB_MODEM_IS_ON)) {
                    preferences.setBoolPreference(PreferenceKeys.USB_MODEM_IS_ON, true);
                    ModulesStatus.getInstance().setIptablesRulesUpdateRequested(context, true);
                } else if (!usbTetherOn && preferences.getBoolPreference(PreferenceKeys.USB_MODEM_IS_ON)) {
                    preferences.setBoolPreference(PreferenceKeys.USB_MODEM_IS_ON, false);
                    ModulesStatus.getInstance().setIptablesRulesUpdateRequested(context, true);
                }
            }

            logi("ModulesReceiver " +
                    "WiFi Access Point state is " + (wifiAccessPointOn ? "ON" : "OFF") + "\n"
                    + " USB modem state is " + (usbTetherOn ? "ON" : "OFF"));
            return null;
        });
    }

    private void powerOFFDetected() {

        boolean killSwitch = defaultPreferences.get().getBoolean(KILL_SWITCH, false);
        if (killSwitch) {

            List<String> commands = new ArrayList<>(2);
            commands.add("svc wifi disable");
            commands.add("svc data disable");

            boolean networkAvailable = false;

            if (NetworkChecker.isWifiActive(context, true)) {
                networkAvailable = true;
                preferenceRepository.get().setBoolPreference(WIFI_ON_REQUESTED, true);
                logi("Disabling WiFi due to a kill switch");
            }
            if (NetworkChecker.isCellularActive(context, true)) {
                networkAvailable = true;
                preferenceRepository.get().setBoolPreference(GSM_ON_REQUESTED, true);
                logi("Disabling GSM due to a kill switch");
            }

            if (networkAvailable) {
                RootCommands.execute(context, commands, NULL_MARK);
            }
        }

        ModulesAux.saveDNSCryptStateRunning(false);
        ModulesAux.saveTorStateRunning(false);
        ModulesAux.saveITPDStateRunning(false);

        ModulesAux.stopModulesIfRunning(context);
    }

    private void packageChanged(Intent intent) {

        logi("ModulesReceiver packageChanged " + intent);

        invalidateListOfInstalledApps();

        if (isVpnMode()) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                return;
            }
            if (Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) {
                reload(VPNReason.PACKAGE_ADDED, context);
            } else if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())) {
                reload(VPNReason.PACKAGE_REMOVED, context);
            }
        } else if (isRootMode()) {

            if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                updateIptablesRules(true);
            }

            if (!modulesStatus.isFixTTL()) {
                installedAppNamesStorage.get().updateAppUidToNames();
            }
        }
    }

    private void vpnRevoked(boolean vpnRevoked) {
        this.vpnRevoked = vpnRevoked;

        if (vpnRevoked) {
            listenVpnConnectivityChanges();
            resetArpScanner();
        } else {
            unlistenVpnConnectivityChanges();
        }
    }

    private void checkVpnRestoreAfterRevoke() {
        handler.get().postDelayed(() -> {
            if (vpnRevoked && !NetworkChecker.isVpnActive(context)) {
                startVPNService();
            }
        }, DELAY_BEFORE_STARTING_VPN_SEC * 1000);
    }

    private void startVPNService() {

        if (!defaultPreferences.get().getBoolean(VPN_SERVICE_ENABLED, false)
                && (modulesStatus.getDnsCryptState() == RUNNING
                || modulesStatus.getTorState() == RUNNING
                || modulesStatus.getFirewallState() == STARTING
                || modulesStatus.getFirewallState() == RUNNING)
                && VpnService.prepare(context) == null
        ) {
            defaultPreferences.get().edit().putBoolean(VPN_SERVICE_ENABLED, true).apply();
            ServiceVPNHelper.start(
                    VPNReason.VPN_REVOKE_RECOVERY,
                    context
            );
        }
    }

    private void updateIptablesRules(boolean forceUpdate) {

        boolean refreshRules = defaultPreferences.get().getBoolean(REFRESH_RULES, false);
        boolean fixTTL = modulesStatus.isFixTTL();

        if (!refreshRules && !forceUpdate && !fixTTL && !isFirewallEnabled()) {
            return;
        }

        if (modulesStatus.getMode() == ROOT_MODE
                && !modulesStatus.isUseModulesWithRoot()
                && !lock) {

            executor.submit("ModulesReceiver updateIptablesRules", () -> {
                if (!lock) {

                    lock = true;

                    try {
                        TimeUnit.SECONDS.sleep(DELAY_BEFORE_UPDATING_IPTABLES_RULES_SEC);
                    } catch (InterruptedException e) {
                        logw("ModulesReceiver sleep interruptedException " + e.getMessage());
                    }

                    if (modulesStatus.getMode() == ROOT_MODE && !modulesStatus.isUseModulesWithRoot()) {
                        modulesStatus.setIptablesRulesUpdateRequested(context, true);
                    }

                    lock = false;
                }
                return null;
            });
        }
    }

    private void resetArpScanner(boolean connectionAvailable) {
        if (defaultPreferences.get().getBoolean(ARP_SPOOFING_DETECTION, false)) {
            try {
                ArpScanner.getArpComponent().get().reset(connectionAvailable);
            } catch (Exception e) {
                loge("ModulesReceiver resetArpScanner", e);
            }
        }
    }

    private void resetArpScanner() {
        if (context != null && defaultPreferences.get().getBoolean(ARP_SPOOFING_DETECTION, false)) {
            ConnectionCheckerInteractor interactor = connectionCheckerInteractor.get();
            interactor.checkNetworkConnection();
            try {
                ArpScanner.getArpComponent().get().reset(interactor.getNetworkConnectionResult());
            } catch (Exception e) {
                loge("ModulesReceiver resetArpScanner", e);
            }
        }
    }

    private void setInternetAvailable(boolean available) {
        ConnectionCheckerInteractor interactor = connectionCheckerInteractor.get();
        interactor.setInternetConnectionResult(available);
        interactor.checkNetworkConnection();
        interactor.checkInternetConnection();
    }

    private void checkInternetConnection() {
        ConnectionCheckerInteractor interactor = connectionCheckerInteractor.get();
        interactor.setInternetConnectionResult(false);
        interactor.checkInternetConnection();
    }

    private void checkInternetConnectionWithDelay() {
        if (!handler.get().postDelayed(() -> {
            try {
                connectionCheckerInteractor.get().checkInternetConnectionIfStale();
            } finally {
                isCheckingInternetConnection.set(false);
            }
        }, CHECK_INTERNET_CONNECTION_DELAY_SEC * 1000)) {
            isCheckingInternetConnection.set(false);
        }

    }

    @Override
    @SuppressLint("UnsafeOptInUsageWarning")
    public void onConnectionChecked(boolean available) {

        if (modulesStatus.getTorState() == RUNNING) {
            if (available) {
                torRestarterReconnector.get().stopRestarterCounters();
            } else if (isNetworkAvailable()) {
                torRestarterReconnector.get().startRestarterCounter();
            }
        }

        if (isVpnMode()) {
            return;
        }

        if (available) {
            logi("ModulesReceiver - Internet is available due to confirmation.");
        } else {
            logi("ModulesReceiver - Internet is not available due to confirmation.");
        }
    }

    @Override
    public boolean isActive() {
        return true;
    }

    private boolean isVpnMode() {
        return modulesStatus.getMode().equals(VPN_MODE);
    }

    private boolean isRootMode() {
        return modulesStatus.getMode().equals(ROOT_MODE);
    }

    private boolean isProxyMode() {
        return modulesStatus.getMode().equals(PROXY_MODE);
    }

    private boolean isNetworkAvailable() {
        connectionCheckerInteractor.get().checkNetworkConnection();
        return connectionCheckerInteractor.get().getNetworkConnectionResult();
    }

    private void setNetworkAvailable(boolean available) {
        if (!available && !isRootMode()) {
            modulesStatus.setNetworkMetered(true);
        }
        connectionCheckerInteractor.get().setNetworkConnectionResult(available);
    }

    private boolean isFirewallEnabled() {
        return preferenceRepository.get().getBoolPreference(FIREWALL_ENABLED);
    }

    private void invalidateListOfInstalledApps() {
        appsRepository.get().invalidate();
    }

}
