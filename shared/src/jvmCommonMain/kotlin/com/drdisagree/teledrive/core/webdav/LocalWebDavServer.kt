package com.drdisagree.teledrive.core.webdav

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.media.MediaByteSource
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Read-only loopback WebDAV server (`127.0.0.1`) so TeleDrive can be mounted in OS file managers
 * (Windows Explorer, Finder, Nautilus) or tools like rclone with full HTTP Range seeking support.
 *
 * Uses a random per-session path token when [requireToken] is true so other local processes that
 * discover the port cannot enumerate or read decrypted files.
 */
class LocalWebDavServer(
    private val provider: WebDavProvider,
    private val requireToken: Boolean = true
) {
    private var server: ServerSocket? = null
    private var sessionToken: String? = null
    private val pool = Executors.newCachedThreadPool { task ->
        Thread(task, "local-webdav").apply { isDaemon = true }
    }
    private val openConnections = AtomicInteger(0)
    private val readLock = Mutex()

    val isRunning: Boolean
        @Synchronized get() = server != null && server?.isClosed == false

    val isBusy: Boolean
        get() = openConnections.get() > 0

    @Synchronized
    fun start(port: Int = 0): String {
        val running = server?.takeIf { !it.isClosed }
            ?: ServerSocket(port, BACKLOG, InetAddress.getByName(LOOPBACK)).also {
                server = it
                sessionToken = if (requireToken) {
                    UUID.randomUUID().toString().replace("-", "")
                } else {
                    null
                }
                pool.execute { accept(it) }
            }
        val token = sessionToken
        return if (token != null) {
            "http://$LOOPBACK:${running.localPort}/$token/"
        } else {
            "http://$LOOPBACK:${running.localPort}/"
        }
    }

    @Synchronized
    fun stop() {
        sessionToken = null
        runCatching { server?.close() }
        server = null
    }

    private fun accept(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        openConnections.incrementAndGet()
        try {
            client.use { socket ->
                socket.soTimeout = READ_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                val output = BufferedOutputStream(socket.getOutputStream())
                val request = readRequest(input) ?: return
                respond(request, output)
            }
        } catch (e: Exception) {
            SafeLog.d(TAG, "webdav connection ended: ${e::class.simpleName} ${e.message}")
        } finally {
            openConnections.decrementAndGet()
        }
    }

    private fun respond(request: WebDavRequest, output: OutputStream) {
        val relativePath = stripTokenAndNormalize(request.rawPath)
        if (relativePath == null) {
            writeHead(output, "404 Not Found", listOf("Content-Length" to "0"))
            return
        }

        when (request.method) {
            "OPTIONS" -> {
                writeHead(
                    output,
                    "200 OK",
                    listOf(
                        "DAV" to "1",
                        "Allow" to ALLOWED_METHODS,
                        "MS-Author-Via" to "DAV",
                        "Content-Length" to "0"
                    )
                )
            }

            "PROPFIND" -> handlePropFind(relativePath, request.depth, output)
            "HEAD", "GET" -> handleGet(relativePath, request, output)
            else -> {
                writeHead(
                    output,
                    "405 Method Not Allowed",
                    listOf(
                        "Allow" to ALLOWED_METHODS,
                        "Content-Length" to "0"
                    )
                )
            }
        }
    }

    private fun handlePropFind(relativePath: String, depth: String, output: OutputStream) {
        val entry = runBlocking { provider.find(relativePath) }
        if (entry == null) {
            writeHead(output, "404 Not Found", listOf("Content-Length" to "0"))
            return
        }

        val items = buildList {
            add(relativePath to entry)
            if (entry.isDirectory && depth != "0") {
                val children = runBlocking { provider.list(relativePath) }.orEmpty()
                children.forEach { child ->
                    val childPath = if (relativePath.isEmpty()) {
                        child.name
                    } else {
                        "$relativePath/${child.name}"
                    }
                    add(childPath to child)
                }
            }
        }

        val xml = buildMultiStatusXml(items).toByteArray(StandardCharsets.UTF_8)
        writeHead(
            output,
            "207 Multi-Status",
            listOf(
                "Content-Type" to "application/xml; charset=utf-8",
                "Content-Length" to xml.size.toString()
            )
        )
        output.write(xml)
        output.flush()
    }

    private fun handleGet(relativePath: String, request: WebDavRequest, output: OutputStream) {
        val entry = runBlocking { provider.find(relativePath) }
        if (entry == null) {
            writeHead(output, "404 Not Found", listOf("Content-Length" to "0"))
            return
        }
        if (entry.isDirectory) {
            val listing = buildHtmlListing(relativePath, runBlocking { provider.list(relativePath) }.orEmpty())
                .toByteArray(StandardCharsets.UTF_8)
            writeHead(
                output,
                "200 OK",
                listOf(
                    "Content-Type" to "text/html; charset=utf-8",
                    "Content-Length" to listing.size.toString()
                )
            )
            if (request.method != "HEAD") {
                output.write(listing)
                output.flush()
            }
            return
        }

        val source = runBlocking { provider.openSource(entry) }
        if (source == null) {
            writeHead(output, "404 Not Found", listOf("Content-Length" to "0"))
            return
        }

        try {
            val size = lockedRead(source) { size() }
            val range = parseRange(request.range, size)
            if (request.range != null && range == null) {
                writeHead(
                    output,
                    "416 Range Not Satisfiable",
                    listOf(
                        "Content-Range" to "bytes */$size",
                        "Content-Length" to "0"
                    )
                )
                return
            }

            val start = range?.first ?: 0L
            val end = range?.last ?: (size - 1)
            val contentLength = (end - start + 1).coerceAtLeast(0L)
            val headers = buildList {
                add("Content-Type" to entry.mimeType.ifBlank { WebDavEntry.DEFAULT_MIME })
                add("Accept-Ranges" to "bytes")
                add("Content-Length" to contentLength.toString())
                if (entry.modifiedAtMs > 0L) {
                    add("Last-Modified" to formatHttpDate(entry.modifiedAtMs))
                }
                if (range != null) {
                    add("Content-Range" to "bytes $start-$end/$size")
                }
            }
            writeHead(output, if (range != null) "206 Partial Content" else "200 OK", headers)
            if (request.method == "HEAD" || size <= 0L) return

            var position = start
            while (position <= end) {
                val count = minOf(CHUNK.toLong(), end - position + 1).toInt()
                val data = lockedRead(source) { read(position, count) }
                if (data.isEmpty()) break
                output.write(data)
                position += data.size
            }
            output.flush()
        } finally {
            runCatching { source.close() }
        }
    }

    private fun buildMultiStatusXml(items: List<Pair<String, WebDavEntry>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<D:multistatus xmlns:D=\"DAV:\">")
        items.forEach { (path, entry) ->
            append("<D:response>")
            append("<D:href>").append(escapeXml(buildHref(path, entry.isDirectory))).append("</D:href>")
            append("<D:propstat><D:prop>")
            val displayName = if (path.isEmpty()) "TeleDrive" else entry.name
            append("<D:displayname>").append(escapeXml(displayName)).append("</D:displayname>")
            if (entry.isDirectory) {
                append("<D:resourcetype><D:collection/></D:resourcetype>")
            } else {
                append("<D:resourcetype/>")
                append("<D:getcontentlength>").append(entry.sizeBytes.coerceAtLeast(0L)).append("</D:getcontentlength>")
                append("<D:getcontenttype>")
                    .append(escapeXml(entry.mimeType.ifBlank { WebDavEntry.DEFAULT_MIME }))
                    .append("</D:getcontenttype>")
            }
            if (entry.modifiedAtMs > 0L) {
                append("<D:getlastmodified>")
                    .append(escapeXml(formatHttpDate(entry.modifiedAtMs)))
                    .append("</D:getlastmodified>")
            }
            append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>")
            append("</D:response>")
        }
        append("</D:multistatus>")
    }

    private fun buildHtmlListing(path: String, children: List<WebDavEntry>): String = buildString {
        val title = if (path.isEmpty()) "/" else "/$path/"
        append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>")
        append(escapeXml(title))
        append("</title></head><body><h1>TeleDrive ")
        append(escapeXml(title))
        append("</h1><ul>")
        if (path.isNotEmpty()) {
            val parent = path.substringBeforeLast('/', "")
            append("<li><a href=\"").append(escapeXml(buildHref(parent, true))).append("\">../</a></li>")
        }
        children.sortedWith(compareBy<WebDavEntry>({ !it.isDirectory }, { it.name.lowercase() })).forEach { child ->
            val childPath = if (path.isEmpty()) child.name else "$path/${child.name}"
            val label = if (child.isDirectory) "${child.name}/" else child.name
            append("<li><a href=\"")
                .append(escapeXml(buildHref(childPath, child.isDirectory)))
                .append("\">")
                .append(escapeXml(label))
                .append("</a></li>")
        }
        append("</ul></body></html>")
    }

    private fun buildHref(relativePath: String, isDirectory: Boolean): String {
        val prefix = synchronized(this) { sessionToken }?.let { "/$it" }.orEmpty()
        if (relativePath.isEmpty()) return "$prefix/"
        val encoded = relativePath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { segment ->
                URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
            }
        return if (isDirectory) "$prefix/$encoded/" else "$prefix/$encoded"
    }

    internal fun stripTokenAndNormalize(rawPath: String): String? {
        val withoutQuery = rawPath.substringBefore('?').substringBefore('#')
        val decodedSegments = runCatching {
            withoutQuery.split('/')
                .filter { it.isNotEmpty() }
                .map { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
        }.getOrNull() ?: return null

        if (decodedSegments.any { it == ".." || it.contains('\u0000') }) return null
        val cleaned = decodedSegments.filter { it != "." }

        val token = synchronized(this) { sessionToken }
        val pathSegments = if (token != null) {
            val first = cleaned.firstOrNull() ?: return null
            val matches = MessageDigest.isEqual(
                first.toByteArray(StandardCharsets.UTF_8),
                token.toByteArray(StandardCharsets.UTF_8)
            )
            if (!matches) return null
            cleaned.drop(1)
        } else {
            cleaned
        }

        if (pathSegments.any { it.contains('/') || it.contains('\\') }) return null
        return pathSegments.joinToString("/")
    }

    private fun readRequest(input: InputStream): WebDavRequest? {
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        var range: String? = null
        var depth = "1"
        var contentLength = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            when {
                name.equals("Range", ignoreCase = true) -> range = value
                name.equals("Depth", ignoreCase = true) -> depth = value
                name.equals("Content-Length", ignoreCase = true) -> {
                    contentLength = value.toIntOrNull()?.coerceIn(0, MAX_BODY_DISCARD) ?: 0
                }
            }
        }
        // Discard any optional PROPFIND XML body so clients don't hit TCP RST on close.
        if (contentLength > 0) {
            var remaining = contentLength
            val scratch = ByteArray(minOf(remaining, 4096))
            while (remaining > 0) {
                val read = input.read(scratch, 0, minOf(remaining, scratch.size))
                if (read <= 0) break
                remaining -= read
            }
        }
        return WebDavRequest(
            method = parts[0].uppercase(),
            rawPath = parts[1],
            range = range,
            depth = depth
        )
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next == -1) return if (bytes.size() == 0) null else bytes.toString("US-ASCII")
            if (next == '\n'.code) return bytes.toString("US-ASCII").trimEnd('\r')
            if (bytes.size() > MAX_LINE) return null
            bytes.write(next)
        }
    }

    private fun writeHead(output: OutputStream, status: String, headers: List<Pair<String, String>>) {
        val head = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        output.write(head.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun parseRange(header: String?, size: Long): LongRange? {
        val spec = header?.trim()?.takeIf { it.startsWith(RANGE_PREFIX) }
            ?.removePrefix(RANGE_PREFIX)
            ?.substringBefore(',')
            ?.trim()
            ?: return null
        val dash = spec.indexOf('-')
        if (dash < 0 || size <= 0L) return null
        val startText = spec.take(dash)
        val endText = spec.substring(dash + 1)
        if (startText.isEmpty()) {
            val suffix = endText.toLongOrNull() ?: return null
            return (size - suffix).coerceAtLeast(0L)..(size - 1)
        }
        val start = startText.toLongOrNull() ?: return null
        val end = endText.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
        return if (start > end) null else start..end
    }

    private fun <T> lockedRead(source: MediaByteSource, block: suspend MediaByteSource.() -> T): T =
        runBlocking { readLock.withLock { source.block() } }

    private fun formatHttpDate(epochMs: Long): String =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.UTC))

    private fun escapeXml(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private data class WebDavRequest(
        val method: String,
        val rawPath: String,
        val range: String?,
        val depth: String
    )

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val BACKLOG = 16
        const val CHUNK = 256 * 1024
        const val MAX_LINE = 8 * 1024
        const val MAX_BODY_DISCARD = 64 * 1024
        const val READ_TIMEOUT_MS = 60_000
        const val RANGE_PREFIX = "bytes="
        const val ALLOWED_METHODS = "OPTIONS, PROPFIND, GET, HEAD"
        const val TAG = "LocalWebDavServer"
    }
}
