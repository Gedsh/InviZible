package pan.alexander.tordnscrypt.settings.dnscrypt_rules

import android.os.Parcel
import android.os.Parcelable
import androidx.core.os.ParcelCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.settings.dnscrypt_rules.local.DnsRulesUpdateProgress
import pan.alexander.tordnscrypt.settings.dnscrypt_rules.remote.DnsRulesDownloadProgress

@RunWith(AndroidJUnit4::class)
class DnsRulesProgressParcelTest {
    private fun assertRoundTrip(value: Parcelable) {
        val parcel = Parcel.obtain()
        try {
            parcel.writeParcelable(value, 0)
            parcel.setDataPosition(0)
            assertEquals(value, ParcelCompat.readParcelable(
                parcel, value.javaClass.classLoader, value.javaClass
            ))
        } finally {
            parcel.recycle()
        }
    }

    @Test fun downloadProgressVariantsSurviveParceling() {
        val name = "DNS rules"
        val url = "https://example.org/rules.txt"
        val size = Int.MAX_VALUE.toLong() + 1
        assertRoundTrip(DnsRulesDownloadProgress.DownloadProgress(name, url, size, 50))
        assertRoundTrip(DnsRulesDownloadProgress.DownloadFinished(name, url, size))
        assertRoundTrip(DnsRulesDownloadProgress.DownloadFailure(name, url, "Connection failed"))
    }

    @Test fun updateProgressVariantsSurviveParceling() {
        val name = "DNS rules"
        val url = "content://example.org/rules.txt"
        val size = Int.MAX_VALUE.toLong() + 1
        assertRoundTrip(DnsRulesUpdateProgress.UpdateProgress(name, url, size, 42))
        assertRoundTrip(DnsRulesUpdateProgress.UpdateFinished(name, url, size, 42))
        assertRoundTrip(DnsRulesUpdateProgress.UpdateFailure(name, url, "Import failed"))
    }

    @Test fun updateProgressVariantsPreserveAbsentUrls() {
        assertRoundTrip(DnsRulesUpdateProgress.UpdateProgress("rules", size = 0, count = 0))
        assertRoundTrip(DnsRulesUpdateProgress.UpdateFinished("rules", size = 0, count = 0))
        assertRoundTrip(DnsRulesUpdateProgress.UpdateFailure("rules", error = "Import failed"))
    }
}
