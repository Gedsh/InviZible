package pan.alexander.tordnscrypt.settings.tor_bridges

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class BridgeCheckerTest {
    private val checker = BridgeChecker()
    private val base = "meek_lite 192.0.2.20:80"
    private val legacy = "$base url=https://xxx.rsc.cdn77.org front=www.phpmyadmin.net"
    private val targets = "$base targets=https://xxx.rsc.cdn77.org|www.phpmyadmin.net+www.cdn77.org," +
        "https://xxx.netlify.app|vuejs.org+nettlify.com"

    private fun accepts(line: String): Boolean = checker.getMeekLiteBridgeChecker(line).check(line)

    @Test fun acceptsBothRequestedFormats() {
        assertTrue(accepts(legacy))
        assertTrue(accepts(targets))
        assertTrue(accepts("$targets utls=HelloRandomizedALPN"))
    }

    @Test fun acceptsBundledMeekLiteBridges() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        ZipInputStream(assets.open("tor.mp3")).use { archive ->
            var entry = archive.nextEntry
            while (entry != null && entry.name != "app_data/tor/bridges_default.lst") {
                entry = archive.nextEntry
            }
            checkNotNull(entry) { "Bundled bridge list is missing" }
            val bridges = archive.bufferedReader().readLines().filter { it.startsWith("meek_lite ") }
            assertTrue("No bundled meek-lite bridges found", bridges.isNotEmpty())
            bridges.forEach { assertTrue("Rejected bundled bridge: $it", accepts(it)) }
        }
    }

    @Test fun acceptsReorderedParametersAndOptionalFingerprint() {
        assertTrue(accepts("$base utls=HelloRandomizedALPN front=www.phpmyadmin.net url=https://xxx.rsc.cdn77.org"))
        assertTrue(accepts(legacy.replace(base, "$base ${"A".repeat(40)}")))
        assertTrue(accepts(targets.replace(base, "$base ${"A".repeat(40)}")))
        assertTrue(accepts(targets.replace("192.0.2.20:80", "[2001:db8::1]:80")))
    }

    @Test fun rejectsHttpAndMissingSchemesInEitherFormat() {
        for (line in listOf(legacy, targets)) {
            assertFalse(accepts(line.replace("https://", "http://")))
            assertFalse(accepts(line.replace("https://", "")))
        }
        assertFalse(accepts(targets.replace("https://xxx.netlify.app", "http://xxx.netlify.app")))
    }

    @Test fun rejectsEmptyTargetsAndMalformedFrontLists() {
        for (value in listOf("", "https://example.com|", "https://example.com|a.example+",
            "https://example.com|+a.example", "https://example.com|a.example++b.example",
            "https://example.com|a.example,", ",https://example.com|a.example",
            "https://example.com|-bad.example", "https://example.com|bad-.example")) {
            assertFalse("Accepted malformed target: $value", accepts("$base targets=$value"))
        }
    }

    @Test fun requiresTargetsOrBothLegacyParameters() {
        for (suffix in listOf("", " utls=HelloRandomizedALPN", " url=https://example.com", " front=a.example")) {
            assertFalse(accepts(base + suffix))
        }
        assertTrue(accepts("$base targets=https://example.com/path"))
        assertTrue(accepts("$base targets=https://a.example,https://b.example|front.example"))
    }

    @Test fun acceptsDnsLabelBoundariesAndRejectsOversizedLabels() {
        assertTrue(accepts("$base url=https://example.com front=${"a".repeat(63)}.example"))
        assertFalse(accepts("$base url=https://example.com front=${"a".repeat(64)}.example"))
        assertTrue(accepts("$base url=https://example.com front=x.example."))
    }
}
