package com.xgif.downloader.data

/**
 * Bounds for how many recent conversions are kept on disk.
 *
 * The number is a user setting, so it is validated in exactly one place: the
 * store clamps whatever comes out of preferences, and the picker only offers
 * values from [choices].
 */
object HistoryLimits {

    /** Kept until the user picks another value. */
    const val DEFAULT = 30
    const val MIN = 10
    const val MAX = 100

    /** The picker moves in these steps, so stored values stay round. */
    const val STEP = 5

    val choices: List<Int> = (MIN..MAX step STEP).toList()

    fun clamp(value: Int): Int = value.coerceIn(MIN, MAX)

    /** [value] snapped to the nearest step, then clamped. */
    fun snap(value: Int): Int = clamp(((value + STEP / 2) / STEP) * STEP)
}
