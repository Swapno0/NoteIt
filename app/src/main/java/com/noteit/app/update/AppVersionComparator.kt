package com.noteit.app.update

object AppVersionComparator {

    internal data class ParsedVersion(
        val core: List<Int>,
        val preRelease: List<String>
    )

    fun normalize(raw: String): String {
        return raw.trim().trimStart('v', 'V', '.', ' ').trim()
    }

    internal fun parse(raw: String): ParsedVersion? {
        val cleaned = normalize(raw)
        if (cleaned.isEmpty()) return null

        val withoutBuild = cleaned.substringBefore('+')
        if (withoutBuild.isEmpty()) return null

        val dashIndex = withoutBuild.indexOf('-')
        val coreRaw = if (dashIndex >= 0) withoutBuild.substring(0, dashIndex) else withoutBuild
        if (coreRaw.isEmpty()) return null

        val coreParts = coreRaw.split('.').map { segment ->
            if (segment.isEmpty() || !segment.all { it in '0'..'9' }) return null
            segment.toIntOrNull() ?: return null
        }

        val preReleaseParts = if (dashIndex >= 0) {
            val preRaw = withoutBuild.substring(dashIndex + 1)
            if (preRaw.isEmpty()) return null
            val parts = preRaw.split('.')
            if (parts.any { it.isEmpty() }) return null
            parts
        } else {
            emptyList()
        }

        return ParsedVersion(core = coreParts, preRelease = preReleaseParts)
    }

    fun parseParts(raw: String): List<Int> {
        return parse(raw)?.core ?: emptyList()
    }

    /**
     * Compares [remoteTag] against [currentVersion] using SemVer 2.0.0 precedence rules.
     * Returns null if either version string is malformed.
     */
    fun compare(remoteTag: String, currentVersion: String): Int? {
        val remote = parse(remoteTag) ?: return null
        val current = parse(currentVersion) ?: return null

        val maxCoreLen = maxOf(remote.core.size, current.core.size)
        for (i in 0 until maxCoreLen) {
            val r = remote.core.getOrElse(i) { 0 }
            val c = current.core.getOrElse(i) { 0 }
            if (r != c) return r.compareTo(c)
        }

        val remotePre = remote.preRelease
        val currentPre = current.preRelease
        if (remotePre.isEmpty() && currentPre.isEmpty()) return 0
        if (remotePre.isEmpty()) return 1
        if (currentPre.isEmpty()) return -1

        val sharedLen = minOf(remotePre.size, currentPre.size)
        for (i in 0 until sharedLen) {
            val cmp = comparePreReleaseIdentifier(remotePre[i], currentPre[i])
            if (cmp != 0) return cmp
        }
        return remotePre.size.compareTo(currentPre.size)
    }

    private fun comparePreReleaseIdentifier(a: String, b: String): Int {
        val aNumeric = a.all { it in '0'..'9' }
        val bNumeric = b.all { it in '0'..'9' }
        return when {
            aNumeric && bNumeric -> compareNumericStrings(a, b)
            aNumeric -> -1
            bNumeric -> 1
            else -> a.compareTo(b)
        }
    }

    private fun compareNumericStrings(a: String, b: String): Int {
        val aTrim = a.trimStart('0').ifEmpty { "0" }
        val bTrim = b.trimStart('0').ifEmpty { "0" }
        if (aTrim.length != bTrim.length) return aTrim.length.compareTo(bTrim.length)
        return aTrim.compareTo(bTrim)
    }

    /**
     * Returns true strictly when [remoteTag] represents a newer version than [currentVersion].
     */
    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        return (compare(remoteTag, currentVersion) ?: return false) > 0
    }
}
