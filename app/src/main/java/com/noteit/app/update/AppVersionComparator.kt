package com.noteit.app.update

object AppVersionComparator {

    fun normalize(raw: String): String {
        return raw.trim().removePrefix("v").removePrefix("V").trim()
    }

    fun parseParts(raw: String): List<Int> {
        val cleaned = normalize(raw)
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split(".")
            .map { segment ->
                val digitsOnly = segment.takeWhile { it.isDigit() }
                digitsOnly.toIntOrNull() ?: return emptyList()
            }
    }

    /**
     * Returns true strictly when [remoteTag] represents a newer numeric version than [currentVersion].
     */
    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = parseParts(remoteTag)
        val currentParts = parseParts(currentVersion)
        if (remoteParts.isEmpty() || currentParts.isEmpty()) return false

        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
