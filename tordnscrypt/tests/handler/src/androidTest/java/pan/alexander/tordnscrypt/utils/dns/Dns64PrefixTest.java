package pan.alexander.tordnscrypt.utils.dns;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import pan.alexander.tordnscrypt.utils.Utils;

@RunWith(AndroidJUnit4.class)
public final class Dns64PrefixTest {
    @Test public void legacyMetadataRemovesInterfaceNamesAndNumericScopes() {
        for (String scope : new String[]{"", "%wlan0", "%rmnet_data0", "%eth0", "%4",
                "%v4-rmnet_data0", "%bridge.test"}) {
            assertEquals(scope, "64:ff9b::/96", Utils.getNat64PrefixFromLegacyLinkProperties(
                    "{InterfaceName: wlan0 Nat64Prefix: 64:ff9b::" + scope + "/96}"));
        }
        assertEquals("2001:db8::/64", Utils.getNat64PrefixFromLegacyLinkProperties(
                "Nat64Prefix: 2001:db8::%7/64 DnsAddresses: []"));
        assertEquals("64:ff9b::/96", Utils.getNat64PrefixFromLegacyLinkProperties(
                "Nat64Prefix: 64:ff9b::%wlan0/96"));
    }

    @Test public void legacyMetadataRejectsMalformedScopesAndUnsupportedPrefixes() {
        for (String value : new String[]{"64:ff9b::%/96", "64:ff9b::%wlan0%4/96",
                "64:ff9b::/96%wlan0", "64:ff9b::%wlan0/80", "192.0.2.0%wlan0/32",
                "invalid%wlan0/96", "64:ff9b::%wlan0", "64:ff9b::%wlan0/96garbage"}) {
            assertEquals(value, "", Utils.getNat64PrefixFromLegacyLinkProperties(
                    "{Nat64Prefix: " + value + "}"));
        }
        assertEquals("", Utils.getNat64PrefixFromLegacyLinkProperties("{Nat64Prefix: null}"));
        assertEquals("", Utils.getNat64PrefixFromLegacyLinkProperties(
                "{LinkAddresses: [fe80::1%wlan0/64]}"));
    }

    @Test public void acceptsSupportedLengthsAndIpv6Notations() {
        for (int mask : new int[]{32, 40, 48, 56, 64, 96}) {
            assertTrue(Utils.isValidDns64Prefix("2001:db8::/" + mask));
        }
        assertTrue(Utils.isValidDns64Prefix("64:ff9b::/96"));
        assertTrue(Utils.isValidDns64Prefix("2001:0DB8:0000:0000:0000:0000:0000:0000/64"));
        assertTrue(Utils.isValidDns64Prefix("::/96"));
        assertTrue(Utils.isValidDns64Prefix("::ffff:192.0.2.0/96"));
    }

    @Test public void rejectsUnsupportedLengthsAndMissingMasks() {
        for (int mask : new int[]{0, 31, 33, 39, 41, 47, 49, 55, 57, 63, 65, 80, 95, 97, 128, 129}) {
            assertFalse(Utils.isValidDns64Prefix("2001:db8::/" + mask));
        }
        assertFalse(Utils.isValidDns64Prefix("2001:db8::"));
        assertFalse(Utils.isValidDns64Prefix("2001:db8::/"));
    }

    @Test public void rejectsIpv4HostnamesScopesAndMalformedInput() {
        for (String prefix : new String[]{null, "", "192.0.2.0/32", "example.com/64",
                "fe80::%wlan0/64", "fe80::%1/64", "2001:db8:::/64", "2001:db8:gg::/64",
                "[2001:db8::]/64", "2001:db8::/-1", "2001:db8::/96garbage",
                "64:ff9b::/96\n", " 64:ff9b::/96", "64:ff9b::/96,2001:db8::/64"}) {
            assertFalse(String.valueOf(prefix), Utils.isValidDns64Prefix(prefix));
        }
    }
}
