package com.nuvio.tv.core.subtitles.sources

/**
 * App-wide (not per profile) configuration of the online subtitle sources.
 * The OpenSubtitles password is never exposed here; see
 * [SubtitleSourceSettingsStore.openSubtitlesPassword].
 */
data class SubtitleSourceSettings(
    val openSubtitlesApiKey: String = "",
    val openSubtitlesUsername: String = "",
    val hasOpenSubtitlesPassword: Boolean = false,
    val subdlApiKey: String = "",
    val disabledProviders: Set<String> = emptySet()
) {
    fun isProviderEnabled(providerId: String): Boolean = providerId !in disabledProviders

    val hasOpenSubtitlesLogin: Boolean
        get() = openSubtitlesUsername.isNotBlank() && hasOpenSubtitlesPassword

    /** Never print keys or passwords, even in debug logs. */
    override fun toString(): String =
        "SubtitleSourceSettings(openSubtitlesApiKey=${if (openSubtitlesApiKey.isBlank()) "<unset>" else "<set>"}, " +
            "openSubtitlesUsername=${if (openSubtitlesUsername.isBlank()) "<unset>" else "<set>"}, " +
            "hasOpenSubtitlesPassword=$hasOpenSubtitlesPassword, " +
            "subdlApiKey=${if (subdlApiKey.isBlank()) "<unset>" else "<set>"}, " +
            "disabledProviders=$disabledProviders)"
}
