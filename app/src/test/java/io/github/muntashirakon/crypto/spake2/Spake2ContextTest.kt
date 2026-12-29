package io.github.muntashirakon.crypto.spake2

import org.bouncycastle.util.encoders.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class Spake2ContextTest {
    private val client = "adb pairing client".toByteArray()
    private val server = "adb pairing server".toByteArray()
    private val alice = Spake2Context(Spake2Role.Alice, client, server)
    private val bob = Spake2Context(Spake2Role.Bob, server, client)
    private val password = "123456".toByteArray()

    @Test
    fun `client and server derive the same pairing key`() {
        val x = alice.generateMessage(password, ByteArray(64) { it.toByte() })
        val y = bob.generateMessage(password, ByteArray(64) { it.inv().toByte() })
        assertArrayEquals(alice.processMessage(y), bob.processMessage(x))
    }

    @Test
    fun `different passwords give different pairing keys`() {
        val x = alice.generateMessage(password, ByteArray(64) { it.toByte() })
        val y = bob.generateMessage("123457".toByteArray(), ByteArray(64) { it.inv().toByte() })
        assertFalse(alice.processMessage(y).contentEquals(bob.processMessage(x)))
    }

    @Test
    fun `an invalid peer message consumes the context`() {
        alice.generateMessage(password, ByteArray(64) { it.toByte() })
        assertThrows(IllegalArgumentException::class.java) { alice.processMessage(ByteArray(32) { -1 }) }
        assertThrows(IllegalStateException::class.java) { alice.processMessage(ByteArray(32)) }
    }

    @Test
    fun `ADB client matches an Android BoringSSL server`() {
        val context = Spake2Context(
            Spake2Role.Alice, "adb pair client\u0000".toByteArray(), "adb pair server\u0000".toByteArray()
        )
        val x = context.generateMessage(password, ByteArray(64) { it.toByte() })
        assertEquals("e76f501aa675e61c7e6ae406c6675313981cade10f931023098660c6d3439a97", Hex.toHexString(x))
        // Ответ и ключ от SPAKE2_process_msg в Android BoringSSL 14.0.0+r45-3.
        val y = Hex.decode("38a4bc09d751a4ae365b3a2ce738dfda8c33762443e3603cf5a341e7cdf651d3")
        assertEquals(
            "6917589a66a723bbd4bf107845418f329b1ebbd744afee77c57dfa99b9c9f458" +
                "2dc09661b72070952d9888563fd9ac558aa4fda53ca59b93533952ed39d5e5ae",
            Hex.toHexString(context.processMessage(y))
        )
    }
}
