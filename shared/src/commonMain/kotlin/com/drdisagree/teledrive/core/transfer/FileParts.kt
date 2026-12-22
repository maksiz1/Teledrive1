package com.drdisagree.teledrive.core.transfer

import com.drdisagree.teledrive.data.remote.telegram.RemoteFileManifest

object FileParts {

    /**
     * Default chunk size far below the per-message cap, so an interrupted upload loses only one
     * part and a seek fetches only the part it lands in.
     */
    const val PART_SIZE: Long = 512L * 1024 * 1024

    /** Lower bound for user-configured split size (16 MiB). */
    const val MIN_PART_SIZE: Long = 16L * 1024 * 1024

    /** Upper bound for user-configured split size (1 GiB). */
    const val MAX_PART_SIZE: Long = 1024L * 1024 * 1024

    /** Preset options (in MiB) suitable for a settings picker. */
    val PRESET_PART_SIZES_MB: List<Int> = listOf(64, 128, 256, 512, 1024)

    fun normalizePartSize(partSizeBytes: Long): Long =
        partSizeBytes.coerceIn(MIN_PART_SIZE, MAX_PART_SIZE)

    fun partSizeFromMb(partSizeMb: Int): Long =
        normalizePartSize(partSizeMb.toLong() * 1024 * 1024)

    fun countFor(sizeBytes: Long, partSizeBytes: Long = PART_SIZE): Int {
        if (sizeBytes <= 0) return 1
        val chunk = normalizePartSize(partSizeBytes)
        val whole = sizeBytes / chunk
        val remainder = sizeBytes % chunk
        return (whole + if (remainder > 0) 1 else 0).toInt().coerceAtLeast(1)
    }

    fun offsetOf(partIndex: Int, partSizeBytes: Long = PART_SIZE): Long =
        partIndex.toLong() * normalizePartSize(partSizeBytes)

    fun sizeOf(
        partIndex: Int,
        totalSize: Long,
        partSizeBytes: Long = PART_SIZE
    ): Long {
        val chunk = normalizePartSize(partSizeBytes)
        return (totalSize - offsetOf(partIndex, chunk)).coerceAtMost(chunk).coerceAtLeast(0)
    }

    fun indexOf(plainOffset: Long, partSizeBytes: Long = PART_SIZE): Int =
        (plainOffset / normalizePartSize(partSizeBytes)).toInt()

    fun nameFor(name: String, partIndex: Int): String =
        name + "." + (partIndex + 1).toString().padStart(3, '0')

    fun splits(sizeBytes: Long, limitBytes: Long): Boolean = sizeBytes > limitBytes

    fun asFirstPart(
        manifest: RemoteFileManifest,
        partCount: Int = countFor(manifest.sizeBytes),
        partSizeBytes: Long = PART_SIZE
    ): RemoteFileManifest = manifest.copy(
        version = RemoteFileManifest.PART_VERSION,
        partCount = partCount,
        partIndex = 0,
        partOffset = offsetOf(0, partSizeBytes),
        partSize = sizeOf(0, manifest.sizeBytes, partSizeBytes)
    )
}
