package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbDiscoveryTest {

    @Test
    fun `a discovery timeout allows trying the saved port`() {
        val connected = discoverAdb {
            throw InterruptedException("Timed out while trying to find a valid host address and port")
        }
        assertFalse(connected)
    }

    @Test(expected = InterruptedException::class)
    fun `cancelling discovery prevents a second connection attempt`() {
        discoverAdb { throw InterruptedException() }
    }

    @Test
    fun `a connected wireless session needs no fallback`() {
        assertTrue(discoverAdb { true })
    }
}
