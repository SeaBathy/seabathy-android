package au.opendepth.app.download

import java.io.File

/**
 * Free space an offline download leaves on the phone on top of its own estimated size: the
 * estimate comes from a few sample tiles, and the map cache, tracks and settings need room too.
 */
internal const val DOWNLOAD_SPACE_MARGIN_BYTES = 200L * 1024 * 1024

/** A running download stops (keeping what it has) once free space falls below this. */
internal const val DOWNLOAD_MIN_FREE_BYTES = 100L * 1024 * 1024

/** Shown when a download can't start, or SQLite ran out of room part-way. */
internal const val NOT_ENOUGH_STORAGE_FOR_DOWNLOAD =
    "There isn't enough free storage on this phone to download this map. Free up some space and try again."

/**
 * Free bytes where [dir] is, or 0 when that can't be told. A folder not created yet is measured
 * at its nearest existing parent (Java reports 0 for a path that doesn't exist).
 */
internal fun usableSpaceFor(dir: File): Long = runCatching {
    var at: File? = dir.absoluteFile
    while (at != null && !at.exists()) at = at.parentFile
    at?.usableSpace ?: 0L
}.getOrDefault(0L)

/**
 * Why a download of about [estimatedBytes] won't fit in [usableBytes] with
 * [DOWNLOAD_SPACE_MARGIN_BYTES] to spare, or null when it will. 0 free means "unknown": not refused.
 */
internal fun notEnoughSpaceReason(estimatedBytes: Long, usableBytes: Long): String? {
    if (usableBytes <= 0L) return null
    if (estimatedBytes.coerceAtLeast(0L) + DOWNLOAD_SPACE_MARGIN_BYTES <= usableBytes) return null
    return "Not enough free storage: this map needs about ${OfflineDownloadEstimator.formatBytes(estimatedBytes)}, " +
        "the phone has ${OfflineDownloadEstimator.formatBytes(usableBytes)} free, and SeaBathy leaves " +
        "${OfflineDownloadEstimator.formatBytes(DOWNLOAD_SPACE_MARGIN_BYTES)} spare. Free up some space, " +
        "or choose a smaller area or lower the max zoom."
}

/** Whether the phone is down to its last [DOWNLOAD_MIN_FREE_BYTES]. 0 free means "unknown": not low. */
internal fun isLowOnStorage(usableBytes: Long): Boolean = usableBytes in 1 until DOWNLOAD_MIN_FREE_BYTES
