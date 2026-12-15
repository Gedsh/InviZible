package pan.alexander.tordnscrypt.utils.connectionchecker;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Parcel;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class NetworkCheckerTest {
    @SuppressWarnings("deprecation")
    private static NetworkCapabilities capabilities(int transport, boolean internet, int... roles) {
        NetworkRequest.Builder builder = new NetworkRequest.Builder().addTransportType(transport);
        if (internet) {
            builder.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }
        for (int role : roles) {
            builder.addCapability(role);
        }
        Parcel parcel = Parcel.obtain();
        try {
            builder.build().writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                return parcel.readParcelable(NetworkCapabilities.class.getClassLoader());
            }
            return NetworkCapabilities.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private static boolean matches(String classifier, NetworkCapabilities capabilities) throws Exception {
        Method method = NetworkChecker.class.getDeclaredMethod(classifier, NetworkCapabilities.class);
        method.setAccessible(true);
        return (boolean) method.invoke(NetworkChecker.INSTANCE, capabilities);
    }

    @Test public void imsOnlyCellularIsNotAnInternetConnectionOnAnySupportedApi() throws Exception {
        NetworkCapabilities ims = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false,
                NetworkCapabilities.NET_CAPABILITY_IMS);
        assertFalse(matches("hasActiveTransport", ims));
        assertFalse(matches("hasCellularTransport", ims));
    }

    @Test public void imsAndUnvalidatedInternetCellularRemainsUsable() throws Exception {
        NetworkCapabilities internet = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, true,
                NetworkCapabilities.NET_CAPABILITY_IMS);
        assertFalse(internet.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        assertTrue(matches("hasActiveTransport", internet));
        assertTrue(matches("hasCellularTransport", internet));
    }

    @Test public void wifiAndEthernetDoNotRequireInternetCapability() throws Exception {
        assertTrue(matches("hasActiveTransport", capabilities(NetworkCapabilities.TRANSPORT_WIFI, false)));
        assertTrue(matches("hasActiveTransport", capabilities(NetworkCapabilities.TRANSPORT_ETHERNET, false)));
    }

    @Test public void explicitServiceOnlyCellularNetworksAreExcluded() throws Exception {
        int[] services = {NetworkCapabilities.NET_CAPABILITY_IMS, NetworkCapabilities.NET_CAPABILITY_EIMS,
                NetworkCapabilities.NET_CAPABILITY_MMS, NetworkCapabilities.NET_CAPABILITY_SUPL};
        for (int service : services) {
            NetworkCapabilities limited = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false, service);
            assertFalse(matches("hasActiveTransport", limited));
            assertFalse(matches("hasCellularTransport", limited));
            NetworkCapabilities internet = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, true, service);
            assertTrue(matches("hasActiveTransport", internet));
            assertTrue(matches("hasCellularTransport", internet));
        }
    }

    @Test public void unknownCellularAndOtherRolesRemainAvailableWithoutInternetFlag() throws Exception {
        int[] roles = {-1, NetworkCapabilities.NET_CAPABILITY_DUN, NetworkCapabilities.NET_CAPABILITY_FOTA,
                NetworkCapabilities.NET_CAPABILITY_RCS, NetworkCapabilities.NET_CAPABILITY_XCAP,
                NetworkCapabilities.NET_CAPABILITY_IA, NetworkCapabilities.NET_CAPABILITY_CBS};
        for (int role : roles) {
            NetworkCapabilities network = role < 0
                    ? capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false)
                    : capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false, role);
            assertTrue("Network availability for role " + role, matches("hasActiveTransport", network));
            assertTrue("Cellular policy eligibility for role " + role, matches("hasCellularTransport", network));
        }
    }

    @Test public void tetheringRoleOverridesServiceOnlyExclusion() throws Exception {
        NetworkCapabilities network = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false,
                NetworkCapabilities.NET_CAPABILITY_IMS, NetworkCapabilities.NET_CAPABILITY_DUN);
        assertTrue(matches("hasActiveTransport", network));
        assertTrue(matches("hasCellularTransport", network));
    }

    @Test public void enterpriseRoleOverridesServiceOnlyExclusion() throws Exception {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S);
        NetworkCapabilities network = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false,
                NetworkCapabilities.NET_CAPABILITY_MMS, NetworkCapabilities.NET_CAPABILITY_ENTERPRISE);
        assertTrue(matches("hasActiveTransport", network));
        assertTrue(matches("hasCellularTransport", network));
    }

    @Test public void unknownCellularCanStillSelectRoamingPolicy() throws Exception {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        NetworkCapabilities network = capabilities(NetworkCapabilities.TRANSPORT_CELLULAR, false);
        assertFalse(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING));
        assertTrue(matches("hasRoamingTransport", network));
    }

    @Test public void noCellularDataDoesNotFallBackToSimRoaming() {
        int[] telephonyQueries = {0};
        Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            @Override public Object getSystemService(String name) {
                if (Context.CONNECTIVITY_SERVICE.equals(name)) {
                    return null;
                }
                if (Context.TELEPHONY_SERVICE.equals(name)) {
                    telephonyQueries[0]++;
                    return null;
                }
                return super.getSystemService(name);
            }
        };
        assertFalse(NetworkChecker.isRoaming(context));
        assertEquals(0, telephonyQueries[0]);
    }

    @Test public void liveServiceOnlyCellularNetworksAreExcludedFromSelection() throws Exception {
        org.junit.Assume.assumeTrue("Requires liveServiceOnlyCellular=true",
                "true".equals(InstrumentationRegistry.getArguments().getString("liveServiceOnlyCellular")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        org.junit.Assume.assumeNotNull(manager);
        int excluded = 0;
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (NetworkChecker.isServiceOnlyCellularNetwork(capabilities)) {
                assertFalse(matches("hasActiveTransport", capabilities));
                assertFalse(matches("hasCellularTransport", capabilities));
                for (Network selected : NetworkChecker.getAvailableNetworksSorted(context)) {
                    assertFalse("Service-only network selected: " + network, network.equals(selected));
                }
                excluded++;
                Log.i("NetworkCheckerTest", "Excluded live service-only network=" + network
                        + " validated=" + capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
            }
        }
        org.junit.Assume.assumeTrue("No service-only cellular networks visible to the test app", excluded > 0);
    }
}
