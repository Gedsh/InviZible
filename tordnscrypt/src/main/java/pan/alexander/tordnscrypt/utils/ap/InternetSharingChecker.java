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

package pan.alexander.tordnscrypt.utils.ap;

import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_ETHERNET_INTERFACE_NAME;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_ETHERNET_INTERFACE_NAMES;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_USB_INTERFACE_TETHER_NAMES;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_USB_MODEM_INTERFACE_NAME;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_USB_MODEM_INTERFACE_RANGE;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_VPN_ADDRESS;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_VPN_INTERFACE_NAME;
import static pan.alexander.tordnscrypt.utils.Constants.STANDARD_WIFI_INTERFACE_NAME;
import static pan.alexander.tordnscrypt.utils.logger.Logger.loge;
import static pan.alexander.tordnscrypt.utils.logger.Logger.logi;

import android.os.Build;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.List;

import javax.inject.Inject;


public class InternetSharingChecker {

    private static final String NO_INTERFACE = "";

    private static volatile String usbModemInterfaceNameFromReceiver;

    private String wifiAPAddressesRange = "192.168.43.0/24";
    private String usbModemAddressesRange = "192.168.42.0/24";

    private boolean apIsOn = false;
    private boolean usbTetherOn = false;
    private boolean ethernetOn = false;

    private String vpnInterfaceName = STANDARD_VPN_INTERFACE_NAME;
    private String wifiAPInterfaceName = STANDARD_WIFI_INTERFACE_NAME;
    private String usbModemInterfaceName = STANDARD_USB_MODEM_INTERFACE_NAME;
    private String ethernetInterfaceName = STANDARD_ETHERNET_INTERFACE_NAME;

    private final LocalNetworkRepository localNetworks;
    private LocalIpv4Interface hotspotInterface;

    @Inject
    public InternetSharingChecker(LocalNetworkRepository localNetworks) {
        this.localNetworks = localNetworks;
    }

    public void updateData() {

        LocalNetworkState localState = localNetworks.getState();
        LocalIpv4Interface hotspot = localState.getHotspot();
        hotspotInterface = hotspot;
        apIsOn = hotspot != null;
        if (hotspot != null) {
            wifiAPInterfaceName = hotspot.getName();
            wifiAPAddressesRange = hotspot.getSubnet();
        }
        boolean isLessAndroidR = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q;

        try {
            for (Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
                 en.hasMoreElements(); ) {

                if (Thread.currentThread().isInterrupted()) {
                    return;
                }

                NetworkInterface networkInterface = en.nextElement();

                if (networkInterface.isLoopback()) {
                    continue;
                }
                if (networkInterface.isVirtual()) {
                    continue;
                }
                if (!networkInterface.isUp()) {
                    continue;
                }

                setVpnInterfaceName(networkInterface);

                if (networkInterface.isPointToPoint()) {
                    continue;
                }
                if (networkInterface.getHardwareAddress() == null
                        //https://developer.android.com/training/articles/user-data-ids#mac-addresses
                        && isLessAndroidR) {
                    continue;
                }

                if (!ethernetOn) {
                    checkEthernetAvailable(networkInterface);
                }

                if (usbModemInterfaceNameFromReceiver != null
                        && !usbModemInterfaceNameFromReceiver.equals(NO_INTERFACE)) {
                    checkUsbInterfaceFromReceiver(networkInterface);
                }

                if (!usbTetherOn && usbModemInterfaceNameFromReceiver == null) {
                    checkUsbModemAvailableStandard(networkInterface);
                }
                if (!usbTetherOn&& usbModemInterfaceNameFromReceiver == null) {
                    checkUsbModemAvailableExtended(networkInterface);
                }

            }

            String logEntry = " \nWiFi Access point is " + (apIsOn ? "ON" : "OFF") + "\n" +
                    "Final WiFi AP interface name " + wifiAPInterfaceName + "\n" +
                    "WiFi AP addresses range " + wifiAPAddressesRange + "\n" +
                    "USB modem is " + (usbTetherOn ? "ON" : "OFF") + "\n" +
                    "USB modem interface name " + usbModemInterfaceName + "\n" +
                    "USB modem addresses range " + usbModemAddressesRange;
            logi(logEntry);

        } catch (SocketException e) {
            loge("Tethering SocketException", e);
        }
    }

    private void checkEthernetAvailable(NetworkInterface networkInterface) {
        String interfaceName = networkInterface.getName();
        for (String name : STANDARD_ETHERNET_INTERFACE_NAMES) {
            if (interfaceName.matches(name.replace("+", "\\d+"))) {
                ethernetOn = true;
                ethernetInterfaceName = networkInterface.getName();
                logi("LAN interface name " + ethernetInterfaceName);
                break;
            }
        }
    }

    private void checkUsbInterfaceFromReceiver(NetworkInterface networkInterface) {
        String interfaceName = networkInterface.getName();
        if (interfaceName.matches(usbModemInterfaceNameFromReceiver)) {

            for (Enumeration<InetAddress> enumIpAddr = networkInterface.getInetAddresses();
                 enumIpAddr.hasMoreElements(); ) {
                InetAddress inetAddress = enumIpAddr.nextElement();
                String hostAddress = inetAddress.getHostAddress();

                if (hostAddress != null && isNotIPv6Address(hostAddress) && isInetAddress(hostAddress)) {
                    usbTetherOn = true;
                    usbModemInterfaceName = usbModemInterfaceNameFromReceiver;
                    usbModemAddressesRange = hostAddress.replaceAll("\\.\\d+$", ".0/24");
                    logi("Receiver USB interface name " + usbModemInterfaceName);
                    return;
                }
            }
        }
    }

    private void checkUsbModemAvailableStandard(NetworkInterface networkInterface) {
        for (Enumeration<InetAddress> enumIpAddr = networkInterface.getInetAddresses();
             enumIpAddr.hasMoreElements(); ) {
            InetAddress inetAddress = enumIpAddr.nextElement();
            String hostAddress = inetAddress.getHostAddress();

            if (hostAddress != null && hostAddress.contains(STANDARD_USB_MODEM_INTERFACE_RANGE)) {
                usbTetherOn = true;
                usbModemInterfaceName = networkInterface.getName();
                logi("USB Modem interface name " + usbModemInterfaceName);
                return;
            }
        }
    }

    private void checkUsbModemAvailableExtended(NetworkInterface networkInterface) {
        String interfaceName = networkInterface.getName();
        for (String name : STANDARD_USB_INTERFACE_TETHER_NAMES) {
            if (interfaceName.matches(name.replace("+", "\\d+"))) {
                usbTetherOn = true;
                usbModemInterfaceName = networkInterface.getName();
                logi("USB Modem interface name " + usbModemInterfaceName);

                for (Enumeration<InetAddress> enumIpAddr = networkInterface.getInetAddresses();
                     enumIpAddr.hasMoreElements(); ) {
                    InetAddress inetAddress = enumIpAddr.nextElement();
                    String hostAddress = inetAddress.getHostAddress();

                    if (hostAddress != null && isNotIPv6Address(hostAddress) && isInetAddress(hostAddress)) {
                        usbModemAddressesRange = hostAddress;
                        logi("USB Modem addresses range " + usbModemAddressesRange);
                        return;
                    }
                }
                return;
            }
        }
    }

    private boolean isNotIPv6Address(String address) {
        return !address.contains(":");
    }

    private boolean isInetAddress(String address) {
        return !address.startsWith("255") && !address.endsWith("255");
    }

    private void setVpnInterfaceName(NetworkInterface intf) throws SocketException {

        if (!intf.isPointToPoint()) {
            return;
        }

        for (Enumeration<InetAddress> enumIpAddr = intf.getInetAddresses();
             enumIpAddr.hasMoreElements(); ) {
            InetAddress inetAddress = enumIpAddr.nextElement();
            String hostAddress = inetAddress.getHostAddress();

            if (hostAddress != null && hostAddress.contains(STANDARD_VPN_ADDRESS)) {
                vpnInterfaceName = intf.getName();
                logi("VPN interface name " + vpnInterfaceName);
            }
        }
    }

    public int checkApOn() {
        return localNetworks.getState().getHotspotState();
    }

    public boolean isApOn() {
        return apIsOn;
    }

    public LocalIpv4Interface getHotspotInterface() {
        return hotspotInterface;
    }

    public boolean isUsbTetherOn() {
        return usbTetherOn;
    }

    public boolean isEthernetOn() {
        return ethernetOn;
    }

    public String getWifiAPAddressesRange() {
        return wifiAPAddressesRange;
    }

    public String getUsbModemAddressesRange() {
        return usbModemAddressesRange;
    }

    public String getVpnInterfaceName() {
        return vpnInterfaceName;
    }

    public String getWifiAPInterfaceName() {
        return wifiAPInterfaceName;
    }

    public String getUsbModemInterfaceName() {
        return usbModemInterfaceName;
    }

    public String getEthernetInterfaceName() {
        return ethernetInterfaceName;
    }

    public void setTetherInterfaceName(List<String> interfaceNames) {

        if (interfaceNames == null) {
            usbModemInterfaceNameFromReceiver = null;
            return;
        }

        boolean found = false;
        outer: for (String interfaceName: interfaceNames) {
            for (String interfaceNameUsb : STANDARD_USB_INTERFACE_TETHER_NAMES) {
                if (interfaceName.matches(interfaceNameUsb.replace("+", "\\d+"))) {
                    usbModemInterfaceNameFromReceiver = interfaceName;
                    found = true;
                    break outer;
                }
            }
        }
        if (!found) {
            usbTetherOn = false;
            usbModemInterfaceNameFromReceiver = NO_INTERFACE;
        }
    }

    public static void resetTetherInterfaceNames() {
        usbModemInterfaceNameFromReceiver = null;
    }

}
