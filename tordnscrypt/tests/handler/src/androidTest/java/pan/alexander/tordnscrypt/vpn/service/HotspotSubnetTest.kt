package pan.alexander.tordnscrypt.vpn.service

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.connection_logs.ConnectionLogRowMapper
import pan.alexander.tordnscrypt.domain.connection_records.entities.ConnectionLogRecord
import pan.alexander.tordnscrypt.domain.connection_records.entities.PacketLogEntry
import pan.alexander.tordnscrypt.iptables.Tethering
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.tor_apps.ApplicationData
import pan.alexander.tordnscrypt.utils.apps.InstalledAppNamesStorage
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.vpn.Packet
import java.lang.reflect.Field

@RunWith(AndroidJUnit4::class)
class HotspotSubnetTest {
    private val status = ModulesStatus.getInstance()
    private val mode = status.mode
    private val useRoot = status.isUseModulesWithRoot
    private val apOn = Tethering.apIsOn
    private val usbOn = Tethering.usbTetherOn
    private val ethernetOn = Tethering.ethernetOn
    private val subnet = Tethering.wifiAPAddressesRange
    private val savedFields = mutableMapOf<Field, Any?>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("hotspot-subnet-test", Context.MODE_PRIVATE)
    private val rules = VpnRulesHolder(prefs, null, null, { null }, { null })
    private val classify = VpnRulesHolder::class.java.getDeclaredMethod("isFixTTLForPacket", Packet::class.java)
        .apply { isAccessible = true }
    private val names = InstalledAppNamesStorage(Dispatchers.Unconfined, dagger.Lazy { error("Unexpected app discovery") }).apply {
        updateAppUidToNames(listOf(ApplicationData(name = "Test app", uid = 10123)))
    }
    private val mapper = ConnectionLogRowMapper(context, { names }, prefs)

    @Before fun setUp() {
        for (name in listOf("rootAvailable", "fixTTL")) {
            val field = ModulesStatus::class.java.getDeclaredField(name).apply { isAccessible = true }
            savedFields[field] = field.get(status)
            field.set(status, true)
        }
        status.mode = OperationMode.ROOT_MODE
        status.isUseModulesWithRoot = false
        Tethering.apIsOn = true
        Tethering.usbTetherOn = false
        Tethering.ethernetOn = false
    }

    @After fun tearDown() {
        savedFields.forEach { (field, value) -> field.set(status, value) }
        status.mode = mode
        status.isUseModulesWithRoot = useRoot
        Tethering.apIsOn = apOn
        Tethering.usbTetherOn = usbOn
        Tethering.ethernetOn = ethernetOn
        Tethering.wifiAPAddressesRange = subnet
    }

    private fun check(address: String, expected: Boolean) {
        val packet = Packet().apply { saddr = address }
        assertEquals("VPN classification for $address in ${Tethering.wifiAPAddressesRange}", expected,
            classify.invoke(rules, packet))
        val output = mapper.map(ConnectionLogRecord.snapshot(
            listOf(PacketLogEntry(10123, address, "192.0.2.1", 443, 6)))).single()
        assertEquals("Log classification for $address in ${Tethering.wifiAPAddressesRange}", expected,
            output.parts.first().text.contains(" WiFi (TCP)"))
    }

    @Test fun policyAndLogsRecognizeBothHalvesOf23() {
        Tethering.wifiAPAddressesRange = "172.20.4.0/23"
        check("172.20.4.10", true)
        check("172.20.5.10", true)
        check("172.20.6.10", false)
        check("fd00::1", false)
    }

    @Test fun narrowerAndStandardSubnetsRespectBoundaries() {
        Tethering.wifiAPAddressesRange = "172.20.5.16/28"
        check("172.20.5.17", true)
        check("172.20.5.15", false)
        check("172.20.5.32", false)
        Tethering.wifiAPAddressesRange = "172.20.5.17/32"
        check("172.20.5.17", true)
        check("172.20.5.18", false)
        Tethering.wifiAPAddressesRange = "192.168.43.0/24"
        check("192.168.43.250", true)
        check("192.168.44.1", false)
    }

    @Test fun inactiveHotspotAndDisabledTtlDoNotClassifyWifiTraffic() {
        Tethering.wifiAPAddressesRange = "172.20.4.0/23"
        Tethering.apIsOn = false
        check("172.20.5.10", false)
        Tethering.apIsOn = true
        status.isFixTTL = false
        check("172.20.5.10", false)
    }
}
