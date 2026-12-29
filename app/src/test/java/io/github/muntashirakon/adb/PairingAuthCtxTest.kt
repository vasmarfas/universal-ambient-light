package io.github.muntashirakon.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingAuthCtxTest {
    @Test
    fun `libadb pairing authenticates data in both directions`() {
        val password = "123456".toByteArray()
        val a = requireNotNull(PairingAuthCtx.createAlice(password))
        val b = requireNotNull(PairingAuthCtx.createBob(password))
        try {
            assertTrue(a.initCipher(b.msg))
            assertTrue(b.initCipher(a.msg))
            val payload = "ADB".toByteArray()
            assertArrayEquals(payload, b.decrypt(requireNotNull(a.encrypt(payload))))
            assertArrayEquals(payload, a.decrypt(requireNotNull(b.encrypt(payload))))
        } finally {
            a.destroy()
            b.destroy()
        }
    }
}
