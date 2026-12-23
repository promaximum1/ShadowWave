package com.shadowwave.music.download

import android.content.Context
import java.io.File

/**
 * Realm-partitioned storage, mirroring the traced design:
 *  - offline realm: filesDir/offline — locked, user-owned, never pruned.
 *  - streaming realm: cacheDir/streaming — size-limited, prunable.
 */
object Storage {
    fun offlineDir(context: Context): File =
        File(context.filesDir, "offline").apply { mkdirs() }

    fun streamingDir(context: Context): File =
        File(context.cacheDir, "streaming").apply { mkdirs() }

    fun offlineFile(context: Context, trackId: String): File =
        File(offlineDir(context), "$trackId.mp3")

    fun partialFile(context: Context, trackId: String): File =
        File(offlineDir(context), "$trackId.part")

    fun dirSize(file: File): Long =
        if (!file.exists()) 0L
        else if (file.isFile) file.length()
        else file.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    fun freeBytes(context: Context): Long = context.filesDir.usableSpace

    fun clearStreamingCache(context: Context) {
        streamingDir(context).listFiles()?.forEach { it.deleteRecursively() }
    }
}
