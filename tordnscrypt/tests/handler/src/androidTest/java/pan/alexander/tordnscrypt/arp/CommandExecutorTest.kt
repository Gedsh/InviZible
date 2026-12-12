package pan.alexander.tordnscrypt.arp

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jrummyapps.android.shell.Shell
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CommandExecutorTest {
    private class Fixture : AutoCloseable {
        private val sharedConsole = Shell.SU::class.java.getDeclaredField("console")
            .apply { isAccessible = true }
        private val previousConsole = sharedConsole.get(null)
        private val consoles = mutableListOf<Shell.Console>()
        val commands = CommandExecutor()

        fun replaceSharedConsole(): Shell.Console =
            Shell.Console.Builder().setWatchdogTimeout(1).build().also {
                consoles.add(it)
                sharedConsole.set(null, it)
            }

        override fun close() {
            try {
                commands.closeRootCommandShell()
            } finally {
                sharedConsole.set(null, previousConsole)
                consoles.forEach { console ->
                    console.close()
                    val shell = Shell.Console::class.java.getDeclaredField("shell")
                        .apply { isAccessible = true }.get(console)
                    val process = Shell.Interactive::class.java.getDeclaredField("process")
                        .apply { isAccessible = true }.get(shell) as Process
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (true) {
                        try {
                            process.exitValue()
                            break
                        } catch (_: IllegalThreadStateException) {
                            assertTrue("Shell process leaked", System.nanoTime() < deadline)
                            Thread.sleep(10)
                        }
                    }
                    for (name in listOf("stdout", "stderr")) {
                        val reader = Shell.Interactive::class.java.getDeclaredField(name)
                            .apply { isAccessible = true }.get(shell) as Thread
                        reader.join(3000)
                        assertFalse("$name reader leaked", reader.isAlive)
                    }
                    val callback = Shell.Console::class.java.getDeclaredField("callbackThread")
                        .apply { isAccessible = true }.get(console) as Thread
                    callback.join(3000)
                    assertFalse("Shell callback thread leaked", callback.isAlive)
                }
            }
        }
    }

    @Test fun reacquiresConsoleClosedByAnotherConsumer() = Fixture().use { f ->
        val original = f.replaceSharedConsole()
        assertEquals(listOf("first"), f.commands.execRoot("echo first"))
        original.close()
        f.replaceSharedConsole()
        assertEquals(listOf("recovered"), f.commands.execRoot("echo recovered"))
        assertEquals(listOf("next"), f.commands.execRoot("echo next"))
    }

    @Test fun reacquiresConsoleAfterCommandTimeout() = Fixture().use { f ->
        val original = f.replaceSharedConsole()
        f.commands.execRoot("exec sleep 60")
        assertTrue(original.isClosed)
        f.replaceSharedConsole()
        assertEquals(listOf("recovered"), f.commands.execRoot("echo recovered"))
    }

    @Test fun keepsHealthyConsoleAndItsShellState() = Fixture().use { f ->
        val original = f.replaceSharedConsole()
        f.commands.execRoot("arp_test_value=retained")
        assertEquals(listOf("retained"), f.commands.execRoot("echo \"\$arp_test_value\""))
        assertFalse(original.isClosed)
    }
}
