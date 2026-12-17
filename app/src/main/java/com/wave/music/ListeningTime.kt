package com.wave.music

import java.time.Instant
import java.time.ZoneId

/**
 * Three-hour listening bucket, 0 = 00-03h ... 7 = 21-24h.
 *
 * Both writing and reading use this single function. [zone] is explicit for tests and for callers
 * that need a documented zone; the app uses the device's current zone when reading old events.
 */
internal fun hourBucketAt(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): Int =
    Instant.ofEpochMilli(epochMs).atZone(zone).hour / 3
