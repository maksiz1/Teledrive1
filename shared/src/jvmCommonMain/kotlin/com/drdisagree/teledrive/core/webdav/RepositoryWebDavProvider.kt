package com.drdisagree.teledrive.core.webdav

import com.drdisagree.teledrive.core.media.MediaByteSource
import com.drdisagree.teledrive.core.media.MediaSourceFactory
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.dao.FolderDao
import com.drdisagree.teledrive.data.mapper.toDomain

/**
 * Exposes a single TeleDrive channel (`chatId`) through [WebDavProvider] using the local Room
 * index and [MediaSourceFactory] (including on-the-fly decryption and multi-part stitching).
 */
class RepositoryWebDavProvider(
    private val fileDao: FileDao,
    private val folderDao: FolderDao,
    private val mediaSourceFactory: MediaSourceFactory,
    private val chatId: Long?
) : WebDavProvider {

    override suspend fun find(path: String): WebDavEntry? {
        if (path.isEmpty()) {
            return WebDavEntry(
                id = ROOT_ID,
                name = "TeleDrive",
                isDirectory = true,
                mimeType = WebDavEntry.DIRECTORY_MIME
            )
        }
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        var currentFolderId: String? = null
        for (index in segments.indices) {
            val segment = segments[index]
            val isLast = index == segments.lastIndex

            val folder = folderDao.childrenOf(currentFolderId, chatId)
                .firstOrNull { !it.isHidden && !it.isArchived && it.name == segment }
            if (folder != null) {
                if (isLast) {
                    return WebDavEntry(
                        id = folder.id,
                        name = folder.name,
                        isDirectory = true,
                        mimeType = WebDavEntry.DIRECTORY_MIME,
                        modifiedAtMs = folder.modifiedAt
                    )
                }
                currentFolderId = folder.id
                continue
            }

            if (!isLast) return null
            val file = filesIn(currentFolderId)
                .firstOrNull { !it.isHidden && !it.isArchived && it.name == segment }
                ?: return null
            return WebDavEntry(
                id = file.id,
                name = file.name,
                isDirectory = false,
                sizeBytes = file.sizeBytes,
                mimeType = file.mimeType,
                modifiedAtMs = file.modifiedAt
            )
        }
        return null
    }

    override suspend fun list(path: String): List<WebDavEntry>? {
        val folderId = if (path.isEmpty()) {
            null
        } else {
            val resolved = find(path) ?: return null
            if (!resolved.isDirectory) return null
            resolved.id
        }

        val folders = folderDao.childrenOf(folderId, chatId)
            .filter { !it.isHidden && !it.isArchived }
            .map { folder ->
                WebDavEntry(
                    id = folder.id,
                    name = folder.name,
                    isDirectory = true,
                    mimeType = WebDavEntry.DIRECTORY_MIME,
                    modifiedAtMs = folder.modifiedAt
                )
            }
        val files = filesIn(folderId)
            .filter { !it.isHidden && !it.isArchived }
            .map { file ->
                WebDavEntry(
                    id = file.id,
                    name = file.name,
                    isDirectory = false,
                    sizeBytes = file.sizeBytes,
                    mimeType = file.mimeType,
                    modifiedAtMs = file.modifiedAt
                )
            }
        return (folders + files).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    override suspend fun openSource(entry: WebDavEntry): MediaByteSource? {
        if (entry.isDirectory) return null
        val entity = fileDao.byId(entry.id) ?: return null
        if (entity.trashedAt != null) return null
        return mediaSourceFactory.sourceFor(entity.toDomain())
    }

    private suspend fun filesIn(folderId: String?) =
        if (folderId == null) fileDao.filesInRoot(chatId) else fileDao.filesInFolder(folderId, chatId)

    private companion object {
        const val ROOT_ID = "__root__"
    }
}
