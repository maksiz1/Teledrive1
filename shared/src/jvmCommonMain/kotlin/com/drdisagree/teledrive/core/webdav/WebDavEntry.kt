package com.drdisagree.teledrive.core.webdav

/**
 * Lightweight description of a file or folder exposed over the local WebDAV endpoint.
 */
data class WebDavEntry(
    val id: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val mimeType: String = DEFAULT_MIME,
    val modifiedAtMs: Long = 0L
) {
    companion object {
        const val DEFAULT_MIME = "application/octet-stream"
        const val DIRECTORY_MIME = "httpd/unix-directory"
    }
}
