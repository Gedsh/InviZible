package pan.alexander.tordnscrypt.settings.tor_bridges

import android.content.Context
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pan.alexander.tordnscrypt.data.bridges.RelayAddressFingerprint
import pan.alexander.tordnscrypt.domain.bridges.DefaultVanillaBridgeInteractor
import pan.alexander.tordnscrypt.domain.bridges.DefaultVanillaBridgeRepository
import pan.alexander.tordnscrypt.utils.enums.BridgeType
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BridgePingHelperTest {
    private class Fixture : AutoCloseable {
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        private val preferences = context.getSharedPreferences("meek-ping-test", Context.MODE_PRIVATE)
        val probes = mutableListOf<Pair<String, Int>>()
        var reachable: (String) -> Boolean = { true }
        val repository = object : DefaultVanillaBridgeRepository {
            override fun getTimeout(bridgeLine: String): Int = error("No live latency calls expected")
            override suspend fun getRelaysWithFingerprintAndAddress(allowIPv6Relays: Boolean): List<RelayAddressFingerprint> =
                error("No relay requests expected")
            override fun isAddressReachable(ip: String, port: Int): Boolean {
                probes.add(ip to port)
                return reachable(ip)
            }
        }
        val helper = BridgePingHelper(context, Dispatchers.Unconfined,
            DefaultVanillaBridgeInteractor(repository, Dispatchers.Unconfined), preferences)
        val matches = ConcurrentHashMap<Int, Int>()
        init { preferences.edit { clear() } }
        suspend fun measure(line: String): List<String> = helper.getRealIPFromMeekLiteBridges(
            listOf(ObfsBridge(line, BridgeType.meek_lite, false)), matches)
        override fun close() { preferences.edit { clear() } }
    }

    @Test fun legacyFormatKeepsAddressReplacementAndHashMapping(): Unit = runBlocking {
        Fixture().use { f ->
            val line = "meek_lite 192.0.2.20:80 ${"A".repeat(40)} front=8.8.8.8 url=https://example.com"
            val measured = f.measure(line).single()
            assertEquals(line.replace("192.0.2.20:80", "8.8.8.8:443"), measured)
            assertEquals(line.hashCode(), f.matches[measured.hashCode()])
            assertEquals(listOf("8.8.8.8" to 443), f.probes)
        }
    }

    @Test fun failedFirstFrontDoesNotHideAnotherReachableFront(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { f.probes.size > 1 }
            val line = "meek_lite 192.0.2.20:80 targets=https://example.com|8.8.8.8+1.1.1.1"
            val measured = f.measure(line).single()
            assertEquals(2, f.probes.size)
            assertEquals(setOf("8.8.8.8", "1.1.1.1"), f.probes.map { it.first }.toSet())
            assertEquals(line.replace("192.0.2.20:80", "${f.probes.last().first}:443"), measured)
        }
    }

    @Test fun allFrontsAreCheckedOnceBeforeUsingFallback(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "meek_lite 192.0.2.20:80 targets=https://a.example|8.8.8.8+1.1.1.1," +
                "https://b.example|8.8.8.8+9.9.9.9"
            val measured = f.measure(line).single()
            assertEquals(3, f.probes.size)
            assertEquals(setOf("8.8.8.8", "1.1.1.1", "9.9.9.9"), f.probes.map { it.first }.toSet())
            assertTrue(f.probes.all { it.second == 443 })
            assertEquals(line.replace("192.0.2.20:80", "${f.probes.first().first}:443"), measured)
        }
    }

    @Test fun targetsWithoutFrontsUseAllUrlHostnames(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "meek_lite [2001:db8::1]:80 targets=https://8.8.8.8/path,https://1.1.1.1"
            val measured = f.measure(line).single()
            assertEquals(setOf("8.8.8.8", "1.1.1.1"), f.probes.map { it.first }.toSet())
            assertEquals(line.replace("[2001:db8::1]:80", "${f.probes.first().first}:443"), measured)
            assertEquals(line.hashCode(), f.matches[measured.hashCode()])
        }
    }

    @Test fun privateOnlyFrontsDoNotProduceMeasurementOrHashMapping(): Unit = runBlocking {
        Fixture().use { f ->
            val line = "meek_lite 192.0.2.20:80 targets=https://a.example|127.0.0.1+192.168.1.1"
            assertTrue(f.measure(line).isEmpty())
            assertTrue(f.probes.isEmpty())
            assertTrue(f.matches.isEmpty())
        }
    }

    @Test fun cancellationPreventsCheckingMoreFronts(): Unit = runBlocking {
        Fixture().use { f ->
            lateinit var job: Job
            f.reachable = { job.cancel(); false }
            job = launch(start = CoroutineStart.LAZY) {
                f.measure("meek_lite 192.0.2.20:80 targets=https://a.example|8.8.8.8+1.1.1.1")
            }
            job.start()
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(1, f.probes.size)
            assertTrue(f.matches.isEmpty())
        }
    }

    @Test fun snowflakeSingleFrontKeepsResolvedFallbackBehavior(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "snowflake 192.0.2.20:80 front=8.8.8.8"
            val measured = f.helper.getRealIPFromSnowFlakeBridges(
                listOf(ObfsBridge(line, BridgeType.snowflake, false)), f.matches).single()
            assertEquals(line.replace("192.0.2.20:80", "8.8.8.8:443"), measured)
            assertEquals(listOf("8.8.8.8" to 443), f.probes)
        }
    }

    @Test fun snowflakeFailedFirstFrontDoesNotHideAnotherReachableFront(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { f.probes.size > 1 }
            val line = "snowflake 192.0.2.20:80 fronts=8.8.8.8,1.1.1.1"
            val measured = f.helper.getRealIPFromSnowFlakeBridges(
                listOf(ObfsBridge(line, BridgeType.snowflake, false)), f.matches).single()
            assertEquals(2, f.probes.size)
            assertEquals(setOf("8.8.8.8", "1.1.1.1"), f.probes.map { it.first }.toSet())
            assertEquals(line.replace("192.0.2.20:80", "${f.probes.last().first}:443"), measured)
            assertEquals(line.hashCode(), f.matches[measured.hashCode()])
        }
    }

    @Test fun snowflakeChecksDistinctFrontsBeforeUsingFallback(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "snowflake 192.0.2.20:80 fronts=8.8.8.8,1.1.1.1,8.8.8.8,9.9.9.9"
            val measured = f.helper.getRealIPFromSnowFlakeBridges(
                listOf(ObfsBridge(line, BridgeType.snowflake, false)), f.matches).single()
            assertEquals(3, f.probes.size)
            assertEquals(setOf("8.8.8.8", "1.1.1.1", "9.9.9.9"), f.probes.map { it.first }.toSet())
            assertTrue(f.probes.all { it.second == 443 })
            assertEquals(line.replace("192.0.2.20:80", "${f.probes.first().first}:443"), measured)
        }
    }

    @Test fun snowflakeCancellationPreventsCheckingMoreFronts(): Unit = runBlocking {
        Fixture().use { f ->
            lateinit var job: Job
            f.reachable = { job.cancel(); false }
            job = launch(start = CoroutineStart.LAZY) {
                f.helper.getRealIPFromSnowFlakeBridges(listOf(ObfsBridge(
                    "snowflake 192.0.2.20:80 fronts=8.8.8.8,1.1.1.1", BridgeType.snowflake, false)), f.matches)
            }
            job.start()
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(1, f.probes.size)
            assertTrue(f.matches.isEmpty())
        }
    }

    @Test fun webTunnelKeepsResolvedFallbackBehavior(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "webtunnel 192.0.2.20:80 url=https://8.8.8.8/path"
            val measured = f.helper.getRealIPFromWebTunnelBridges(
                listOf(ObfsBridge(line, BridgeType.webtunnel, false)), f.matches).single()
            assertEquals(line.replace("192.0.2.20:80", "8.8.8.8:443"), measured)
            assertEquals(listOf("8.8.8.8" to 443), f.probes)
        }
    }

    @Test fun conjureFailedFirstFrontDoesNotHideAnotherReachableFront(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { f.probes.size > 1 }
            val line = "conjure 192.0.2.20:80 url=https://example.com fronts=8.8.8.8,1.1.1.1"
            val measured = f.helper.getRealIPFromConjureBridges(
                listOf(ObfsBridge(line, BridgeType.conjure, false)), f.matches).single()
            assertEquals(2, f.probes.size)
            assertEquals(setOf("8.8.8.8", "1.1.1.1"), f.probes.map { it.first }.toSet())
            assertEquals(line.replace("192.0.2.20:80", "${f.probes.last().first}:443"), measured)
            assertEquals(line.hashCode(), f.matches[measured.hashCode()])
        }
    }

    @Test fun conjureChecksDistinctFrontsBeforeUsingFallback(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "conjure 192.0.2.20:80 url=https://example.com fronts=8.8.8.8,1.1.1.1,8.8.8.8,9.9.9.9"
            val measured = f.helper.getRealIPFromConjureBridges(
                listOf(ObfsBridge(line, BridgeType.conjure, false)), f.matches).single()
            assertEquals(3, f.probes.size)
            assertEquals(setOf("8.8.8.8", "1.1.1.1", "9.9.9.9"), f.probes.map { it.first }.toSet())
            assertTrue(f.probes.all { it.second == 443 })
            assertEquals(line.replace("192.0.2.20:80", "${f.probes.first().first}:443"), measured)
        }
    }

    @Test fun conjureCancellationPreventsCheckingMoreFronts(): Unit = runBlocking {
        Fixture().use { f ->
            lateinit var job: Job
            f.reachable = { job.cancel(); false }
            job = launch(start = CoroutineStart.LAZY) {
                f.helper.getRealIPFromConjureBridges(listOf(ObfsBridge(
                    "conjure 192.0.2.20:80 url=https://example.com fronts=8.8.8.8,1.1.1.1", BridgeType.conjure, false)), f.matches)
            }
            job.start()
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(1, f.probes.size)
            assertTrue(f.matches.isEmpty())
        }
    }

    @Test fun conjureSingleFrontKeepsResolvedFallbackBehavior(): Unit = runBlocking {
        Fixture().use { f ->
            f.reachable = { false }
            val line = "conjure 192.0.2.20:80 url=https://example.com front=8.8.8.8"
            val measured = f.helper.getRealIPFromConjureBridges(
                listOf(ObfsBridge(line, BridgeType.conjure, false)), f.matches).single()
            assertEquals(line.replace("192.0.2.20:80", "8.8.8.8:443"), measured)
            assertEquals(listOf("8.8.8.8" to 443), f.probes)
        }
    }
}
