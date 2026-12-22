package com.vasmarfas.UniversalAmbientLight.common.util

internal object ReleaseVersion {
    private val mStable = Regex("""v?([0-9]+)\.([0-9]+)\.([0-9]+)""")

    fun newer(tag: String, current: String): String? {
        val candidate = mStable.matchEntire(tag)?.groupValues ?: return null
        val installed = mStable.matchEntire(current.substringBefore('-'))?.groupValues ?: return null
        val version = tag.removePrefix("v")
        val parts = candidate.drop(1).map { it.toIntOrNull() ?: return null }
        val currentParts = installed.drop(1).map { it.toIntOrNull() ?: return null }
        for (i in parts.indices) {
            if (parts[i] != currentParts[i]) return version.takeIf { parts[i] > currentParts[i] }
        }
        return version.takeIf { '-' in current }
    }
}
