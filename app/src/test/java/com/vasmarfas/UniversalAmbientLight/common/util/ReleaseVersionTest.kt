package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseVersionTest {
    @Test
    fun `minor versions compare numerically`() {
        assertEquals("2.10.0", ReleaseVersion.newer("v2.10.0", "2.9.9"))
    }

    @Test
    fun `same release is not offered again`() {
        assertNull(ReleaseVersion.newer("v2.5.0", "2.5.0"))
    }

    @Test
    fun `older release cannot replace a newer build`() {
        assertNull(ReleaseVersion.newer("v2.9.0", "3.0.0"))
    }

    @Test
    fun `stable release replaces its release candidate`() {
        assertEquals("2.5.0", ReleaseVersion.newer("v2.5.0", "2.5.0-rc.2"))
    }

    @Test
    fun `previews are not offered`() {
        assertNull(ReleaseVersion.newer("v3.0.0-beta", "2.5.0"))
    }

    @Test
    fun `malformed patch is rejected even when the major version is newer`() {
        assertNull(ReleaseVersion.newer("v3.0.999999999999", "2.5.0"))
    }
}
