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

package pan.alexander.tordnscrypt.utils.enums;

import androidx.annotation.Keep;

/** Reason carried with a VPN command. Enum names are also used in diagnostic logs. */
@Keep
public enum VPNReason {
    UNKNOWN,
    VPN_PREPARED,
    TILE_START,
    BOOT_COMPLETE,
    MY_PACKAGE_REPLACED,
    ALWAYS_ON_VPN,
    SHELL_SCRIPT_CONTROL,
    VPN_REVOKE_RECOVERY,
    ROOT_CONSOLE_FAILED,
    MODULES_STATE_LOOP_START_VPN_SERVICE,
    MODULES_SERVICE_DESTROYED,
    ALL_MODULES_STOPPED,
    MODULES_STATE_CHANGED,
    TTL_FIXED,
    TTL_FIX_STOPPED,
    DNSCRYPT_DNS_SELECTED,
    DNSCRYPT_DENY_SYSTEM_DNS,
    ARP_ATTACK_SETTINGS_CHANGED,
    SWITCH_TO_ROOT_MODE,
    SWITCH_TO_PROXY_MODE,
    NETWORK_AVAILABLE,
    LINK_PROPERTIES_CHANGED,
    CONNECTED_STATE_CHANGED,
    INTERNET_AVAILABLE,
    NETWORK_LOST,
    IDLE_STATE_CHANGED,
    CONNECTIVITY_CHANGED,
    PACKAGE_ADDED,
    PACKAGE_REMOVED,
    INSTALLED_APPS_CHANGED,
    VPN_DISABLED,
    ALWAYS_ON_VPN_DISABLED;

    public boolean isConnectivityChange() {
        return this == NETWORK_AVAILABLE || this == LINK_PROPERTIES_CHANGED
                || this == CONNECTED_STATE_CHANGED || this == INTERNET_AVAILABLE;
    }
}
