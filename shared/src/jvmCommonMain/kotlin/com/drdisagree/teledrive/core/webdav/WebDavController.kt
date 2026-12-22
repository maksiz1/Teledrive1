package com.drdisagree.teledrive.core.webdav

import com.drdisagree.teledrive.core.media.MediaSourceFactory
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.dao.FolderDao
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

data class WebDavState(
    val running: Boolean = false,
    val url: String? = null,
    val activeChatId: Long? = null
)

/**
 * Shared Android & Desktop lifecycle manager for [LocalWebDavServer]. Exposes the loopback URL
 * (`http://127.0.0.1:<port>/<token>/`) for mounting or opening the active channel in external
 * file managers and media players.
 */
class WebDavController(
    private val fileDao: FileDao,
    private val folderDao: FolderDao,
    private val mediaSourceFactory: MediaSourceFactory,
    private val settingsRepository: SettingsRepository
) {
    private var server: LocalWebDavServer? = null
    private val _state = MutableStateFlow(WebDavState())
    val state: StateFlow<WebDavState> = _state.asStateFlow()

    suspend fun start(port: Int = 0): String {
        val chatId = settingsRepository.preferences.first().storageChatId
        return startForChat(chatId, port)
    }

    @Synchronized
    fun startForChat(chatId: Long?, port: Int = 0): String {
        val current = _state.value
        val existingServer = server
        if (current.running && current.activeChatId == chatId && existingServer != null && current.url != null) {
            return current.url
        }
        stop()
        val provider = RepositoryWebDavProvider(
            fileDao = fileDao,
            folderDao = folderDao,
            mediaSourceFactory = mediaSourceFactory,
            chatId = chatId
        )
        val created = LocalWebDavServer(provider, requireToken = true)
        val url = created.start(port)
        server = created
        _state.value = WebDavState(
            running = true,
            url = url,
            activeChatId = chatId
        )
        return url
    }

    @Synchronized
    fun stop() {
        server?.stop()
        server = null
        _state.value = WebDavState()
    }
}
