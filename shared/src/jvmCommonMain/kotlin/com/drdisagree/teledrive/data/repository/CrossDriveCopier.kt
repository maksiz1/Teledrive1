package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.core.common.AppError
import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.telegram.TelegramClient
import com.drdisagree.teledrive.core.telegram.TelegramException
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.entity.FileEntity
import com.drdisagree.teledrive.data.remote.telegram.ExtraFields
import com.drdisagree.teledrive.data.remote.telegram.ManifestCodec
import com.drdisagree.teledrive.data.remote.telegram.RemoteFileManifest
import java.util.UUID

/**
 * Copies single-message files between TeleDrive channels (drives) using Telegram's server-side
 * `copyDocument` so no bytes are downloaded or re-uploaded.
 */
class CrossDriveCopier(
    private val telegramClient: TelegramClient,
    private val fileDao: FileDao,
    private val manifestCodec: ManifestCodec
) {

    suspend fun copyFileToDrive(
        fileId: String,
        targetChatId: Long,
        targetFolderId: String? = null,
        targetFolderPath: String = ""
    ): AppResult<FileEntity> {
        val source = fileDao.byId(fileId)
            ?: return AppResult.Failure(AppError.NotFound)
        val remoteFileId = source.remoteFileId
            ?: return AppResult.Failure(AppError.NoRemoteCopy)
        if (source.chatId == targetChatId) {
            return AppResult.Failure(AppError.UnsupportedOperation("Source and target drive are the same"))
        }
        if (source.partCount > 1) {
            return AppResult.Failure(
                AppError.UnsupportedOperation("Multi-part files are not supported by server-side copy yet")
            )
        }

        val now = System.currentTimeMillis()
        val newId = UUID.randomUUID().toString()
        val manifest = RemoteFileManifest(
            fileId = newId,
            name = source.name,
            folderPath = targetFolderPath,
            folderId = targetFolderId,
            mimeType = source.mimeType,
            sizeBytes = source.sizeBytes,
            contentHash = source.contentHash,
            hidden = source.isHidden,
            archived = source.isArchived,
            favorite = source.isFavorite,
            trashedAt = null,
            encrypted = source.isEncrypted,
            createdAt = source.createdAt,
            modifiedAt = now,
            width = source.width,
            height = source.height,
            durationMs = source.durationMs,
            iconFileId = source.iconFileId,
            extra = ExtraFields.fromText(source.manifestExtra)
        )
        val caption = manifestCodec.encode(manifest, source.isEncrypted, targetChatId)

        return try {
            val copied = telegramClient.copyDocument(
                chatId = targetChatId,
                remoteFileId = remoteFileId,
                fileName = source.name,
                mimeType = source.mimeType,
                caption = caption
            )
            val newEntity = source.copy(
                id = newId,
                folderId = targetFolderId,
                chatId = copied.chatId,
                messageId = copied.messageId,
                remoteFileId = copied.remoteFileId,
                remoteUniqueId = copied.uniqueFileId,
                trashedAt = null,
                preTrashFolderId = null,
                pendingPublish = false,
                modifiedAt = now,
                addedAt = now,
                remoteBase = FileBase.of(manifest).toText()
            )
            fileDao.upsert(newEntity)
            AppResult.Success(newEntity)
        } catch (e: TelegramException) {
            if (e.isRateLimit) {
                AppResult.Failure(AppError.RateLimited(e.retryAfterSeconds ?: 0))
            } else {
                AppResult.Failure(AppError.TelegramError(e.code, e.message))
            }
        }
    }
}
