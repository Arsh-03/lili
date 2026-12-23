package com.jarvis.core.agent

data class LaunchableApp(
    val label: String,
    val packageName: String
)

/**
 * Pure-Kotlin offline matcher mapping spoken app names (e.g. "WhatsApp", "Play Store",
 * "youtube") to an installed Android launcher app using PackageManager results.
 */
object AppLaunchMatcher {
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun findBestMatch(query: String, installed: List<LaunchableApp>): LaunchableApp? {
        val raw = query.trim()
        if (raw.length < 2 || installed.isEmpty()) return null
        val norm = normalize(raw)
        val compact = norm.replace(" ", "")
        if (compact.isEmpty()) return null

        // 1. Exact package name match
        installed.firstOrNull { it.packageName.equals(raw, ignoreCase = true) }?.let { return it }

        // 2. Exact normalized app label match ("WhatsApp" == "whatsapp")
        installed.firstOrNull { normalize(it.label) == norm }?.let { return it }

        // 3. Exact compact app label match ("playstore" == "Play Store")
        installed.firstOrNull { normalize(it.label).replace(" ", "") == compact }?.let { return it }

        // 4. Label prefix match (shortest label wins so "WhatsApp" beats "WhatsApp Business")
        installed
            .filter { normalize(it.label).startsWith(norm) }
            .minByOrNull { it.label.length }
            ?.let { return it }

        // 5. Label substring match (shortest label wins)
        installed
            .filter {
                val labelNorm = normalize(it.label)
                labelNorm.contains(norm) || labelNorm.replace(" ", "").contains(compact)
            }
            .minByOrNull { it.label.length }
            ?.let { return it }

        // 6. Package segment exact match (e.g. com.whatsapp -> "whatsapp")
        installed
            .filter { app ->
                app.packageName.lowercase().split('.').any { it == compact }
            }
            .minByOrNull { it.packageName.length }
            ?.let { return it }

        return null
    }

    private fun normalize(value: String): String =
        value.lowercase()
            .replace(NON_ALNUM, " ")
            .trim()
}
