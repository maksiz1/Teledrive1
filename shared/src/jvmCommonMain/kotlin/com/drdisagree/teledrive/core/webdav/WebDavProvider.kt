package com.drdisagree.teledrive.core.webdav

import com.drdisagree.teledrive.core.media.MediaByteSource

/**
 * Supplies directory listings and byte streams to [LocalWebDavServer] without coupling it to Room
 * or TDLib.
 */
interface WebDavProvider {
    /** Resolves a normalized path ("" for root, "Folder/file.ext" for nested entries). */
    suspend fun find(path: String): WebDavEntry?

    /** Returns direct children of a directory path, or null if the path does not exist or is a file. */
    suspend fun list(path: String): List<WebDavEntry>?

    /** Opens a readable, seekable byte source for a file entry, or null if unavailable. */
    suspend fun openSource(entry: WebDavEntry): MediaByteSource?
}
