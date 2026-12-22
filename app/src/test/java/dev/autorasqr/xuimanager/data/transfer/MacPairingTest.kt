package dev.autorasqr.xuimanager.data.transfer

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class MacPairingTest {
    private val packet = MacExport((1..6).map {
        MacProfile("Панель $it", "example.org", 8000 + it, "/${UUID.randomUUID()}/",
            "v3.0", "test", if (it == 1) "test&+" else UUID.randomUUID().toString(), it != 1)
    })

    @Test fun dedicatedFormat() {
        val json = packet.bytes().decodeToString()
        assertTrue(json.contains("xuimac1"))
        assertFalse(json.contains("ssh") || json.contains("panelToken"))
        val frames = packet.frames()
        assertTrue(frames.size > 1)
        assertTrue(frames.all { it.startsWith("xuimac1:") })
        assertThrows(TransferException::class.java) { TransferCodec.QrCollector().add(frames.first()) }
    }

    @Test fun privateEndpointsOnly() {
        fun parse(ip: String) = MacInvite.parse("xuimwifi1:$ip:51234:${"f".repeat(32)}:${"a".repeat(64)}")
        for (ip in listOf("localhost","127.0.0.1","8.8.8.8","172.32.0.1","10.0.0.256","10.00.0.1","10.1.1.1@site")) {
            assertNull(parse(ip))
        }
        assertNotNull(parse("10.2.3.4"))
        assertNotNull(parse("172.31.0.1"))
        assertNotNull(parse("192.168.1.2"))
    }

    @Test fun swiftReceiver() {
        val executable = System.getenv("XUI_SWIFT_RECEIVER")
        org.junit.Assume.assumeNotNull(executable)
        val process = ProcessBuilder(executable).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            process.outputStream.bufferedWriter().use { writer ->
                val frames = packet.frames()
                for (line in listOf(frames.last()) + frames.reversed()) writer.appendLine(line)
            }
            val reader = process.inputStream.bufferedReader()
            assertEquals("frames-ok", reader.readLine())
            val code = reader.readLine()
            val invite = requireNotNull(MacInvite.parse(code))
            val wrong = requireNotNull(MacInvite.parse(code.dropLast(64) + "0".repeat(64)))
            assertThrows(java.io.IOException::class.java) {
                wrong.request(packet.bytes(), SocketFactory.getDefault()).execute().use { it.code == 204 }
            }
            assertTrue(invite.request(packet.bytes(), SocketFactory.getDefault()).execute().use { it.code == 204 })
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertThrows(java.io.IOException::class.java) {
                invite.request(packet.bytes(), SocketFactory.getDefault()).execute().use { it.code == 204 }
            }
        } finally {
            process.destroy()
        }
    }
}
