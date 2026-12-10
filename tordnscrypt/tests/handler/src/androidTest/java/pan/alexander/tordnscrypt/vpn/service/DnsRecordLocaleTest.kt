package pan.alexander.tordnscrypt.vpn.service

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.domain.connection_records.entities.DnsRecord
import pan.alexander.tordnscrypt.vpn.ResourceRecord
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class DnsRecordLocaleTest {
    private class TestService(context: Context) : ServiceVPN() {
        init { attachBaseContext(context) }
    }

    private fun recordUnderTurkishLocale(record: ResourceRecord): DnsRecord {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val component = App.instance.daggerComponent
        val service = TestService(context).apply {
            vpnPreferences = VpnPreferenceHolder(
                context.getSharedPreferences("dns-record-locale-test", Context.MODE_PRIVATE),
                component.getPreferenceRepository().get(),
                component.getPathVars().get()
            )
        }
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val addRecord = ServiceVPN::class.java.getDeclaredMethod(
                "addDnsToConnectionRecords", ResourceRecord::class.java
            ).apply { isAccessible = true }
            addRecord.invoke(service, record)
            return service.dnsQueryRawRecords.keys.single() as DnsRecord
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test fun dnsNamesUseLocaleIndependentCaseAndDecodePunycode() {
        val record = recordUnderTurkishLocale(ResourceRecord().apply {
            QName = "  INVIZIBLE.NET  "
            AName = " IP.INVIZIBLE.NET "
            CName = " XN--BCHER-KVA.EXAMPLE "
            HInfo = " TXT "
            Resource = " 192.0.2.1 "
            Rcode = 3
        })
        assertEquals("invizible.net", record.qName)
        assertEquals("ip.invizible.net", record.aName)
        assertEquals("bücher.example", record.cName)
        assertEquals("TXT", record.hInfo)
        assertEquals("192.0.2.1", record.ip)
        assertEquals(3, record.rCode)
    }

    @Test fun missingNamesRemainEmpty() {
        val record = recordUnderTurkishLocale(ResourceRecord().apply {
            QName = null
            AName = null
            CName = null
        })
        assertEquals("", record.qName)
        assertEquals("", record.aName)
        assertEquals("", record.cName)
    }
}
