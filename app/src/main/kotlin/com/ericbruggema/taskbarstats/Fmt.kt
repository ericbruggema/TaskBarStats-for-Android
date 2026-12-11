package com.ericbruggema.taskbarstats

import java.util.Locale

object Fmt {
    private val arabic get() = Locale.getDefault().language == "ar"
    /** Getallen altijd in westerse cijfers, ook in het Arabisch: ze staan naast Latijnse eenheden. */
    private val numbers get() = if (arabic) Locale.US else Locale.getDefault()
    /** In een rechts-naar-links-zin moet "1,2 MB/s" als geheel van links naar rechts blijven staan. */
    fun ltr(s: String) = if (arabic) "\u2066$s\u2069" else s

    fun bytes(b: Long): String {
        val gb = b / 1_073_741_824.0
        return ltr(if (gb >= 1) String.format(numbers, "%.1f GB", gb)
        else if (b < 1_048_576) String.format(numbers, "%.0f KB", b / 1024.0)
        else String.format(numbers, "%.0f MB", b / 1_048_576.0))
    }

    /** Snelheid zoals het Windows-widget: KB/s of MB/s. */
    fun rate(bps: Float): String = ltr(when {
        bps >= 1_048_576f -> String.format(numbers, "%.1f MB/s", bps / 1_048_576f)
        bps >= 102_400f -> String.format(numbers, "%.0f KB/s", bps / 1024f)
        bps >= 1024f -> String.format(numbers, "%.1f KB/s", bps / 1024f)
        else -> String.format(numbers, "%.0f B/s", bps)
    })

    /** Superkort voor de statusbalk: "850B", "9.4K", "397K", "2.0M", "112M". Nooit "0K" bij echt verkeer. */
    fun rateShort(bps: Float): String = when {
        bps >= 104_857_600f -> String.format(numbers, "%.0fM", bps / 1_048_576f)
        bps >= 1_048_576f -> String.format(numbers, "%.1fM", bps / 1_048_576f)
        bps >= 102_400f -> String.format(numbers, "%.0fK", bps / 1024f)
        bps >= 1024f -> String.format(numbers, "%.1fK", bps / 1024f)
        else -> String.format(numbers, "%.0fB", bps)
    }

    fun ms(v: Int) = ltr("$v ms")
    fun temp(v: Float) = ltr(String.format(numbers, "%.0f \u00B0C", v))

    fun percent(v: Float) = ltr(String.format(numbers, "%.0f%%", v))
}
