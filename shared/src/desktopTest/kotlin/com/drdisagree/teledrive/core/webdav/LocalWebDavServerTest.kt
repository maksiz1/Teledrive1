package com.drdisagree.teledrive.core.webdav

import com.drdisagree.teledrive.core.media.MediaByteSource
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWebDavServerTest {

    private val videoBytes = Random(42).nextBytes(400_000)
    private var closedCount = 0

    private val provider = object : WebDavProvider {
        private val root = WebDavEntry("root", "TeleDrive", isDirectory = true)
        private val docs = WebDavEntry("docs", "Docs & Notes", isDirectory = true, modifiedAtMs = 1_700_000_000_000L)
        private val clip = WebDavEntry(
            id = "clip",
            name = "sample video.mp4",
            isDirectory = false,
            sizeBytes = videoBytes.size.toLong(),
            mimeType = "video/mp4",
            modifiedAtMs = 1_700_000_100_000L
        )
        private val note = WebDavEntry(
            id = "note",
            name = "hello.txt",
            isDirectory = false,
            sizeBytes = 5L,
            mimeType = "text/plain",
            modifiedAtMs = 1_700_000_200_000L
        )

        override suspend fun find(path: String): WebDavEntry? = when (path) {
            "" -> root
            "Docs & Notes" -> docs
            "sample video.mp4" -> clip
            "Docs & Notes/hello.txt" -> note
            else -> null
        }

        override suspend fun list(path: String): List<WebDavEntry>? = when (path) {
            "" -> listOf(docs, clip)
            "Docs & Notes" -> listOf(note)
            else -> null
        }

        override suspend fun openSource(entry: WebDavEntry): MediaByteSource? {
            val data = when (entry.id) {
                "clip" -> videoBytes
                "note" -> "hello".toByteArray(StandardCharsets.UTF_8)
                else -> return null
            }
            return object : MediaByteSource {
                override suspend fun size(): Long = data.size.toLong()
                override suspend fun read(position: Long, count: Int): ByteArray {
                    val end = minOf(data.size.toLong(), position + count).toInt()
                    return data.copyOfRange(position.toInt(), end)
                }
                override fun close() {
                    closedCount++
                }
            }
        }
    }

    private val server = LocalWebDavServer(provider, requireToken = true)

    @After
    fun tearDown() = server.stop()

    @Test
    fun `OPTIONS advertises read-only WebDAV support`() {
        val baseUrl = server.start()
        val response = rawRequest(baseUrl, "OPTIONS")

        assertTrue(response.statusLine.startsWith("HTTP/1.1 200"))
        assertEquals("1", response.headers["dav"])
        assertEquals("OPTIONS, PROPFIND, GET, HEAD", response.headers["allow"])
    }

    @Test
    fun `PROPFIND depth 1 lists root entries with escaped XML`() {
        val baseUrl = server.start()
        val response = rawRequest(baseUrl, "PROPFIND", headers = mapOf("Depth" to "1"))
        val xml = String(response.body, StandardCharsets.UTF_8)

        assertTrue(response.statusLine.startsWith("HTTP/1.1 207"))
        assertTrue(xml.contains("Docs &amp; Notes"))
        assertTrue(xml.contains("sample video.mp4"))
        assertTrue(xml.contains("<D:collection/>"))
        assertTrue(xml.contains("<D:getcontentlength>${videoBytes.size}</D:getcontentlength>"))
    }

    @Test
    fun `GET supports full downloads and HTTP Range requests`() {
        val baseUrl = server.start()
        val full = rawRequest("${baseUrl}sample%20video.mp4", "GET")
        assertTrue(full.statusLine.startsWith("HTTP/1.1 200"))
        assertArrayEquals(videoBytes, full.body)

        val partial = rawRequest(
            "${baseUrl}sample%20video.mp4",
            "GET",
            headers = mapOf("Range" to "bytes=100-4999")
        )
        assertTrue(partial.statusLine.startsWith("HTTP/1.1 206"))
        assertEquals("bytes 100-4999/${videoBytes.size}", partial.headers["content-range"])
        assertArrayEquals(videoBytes.copyOfRange(100, 5000), partial.body)
        assertTrue(closedCount >= 2)
    }

    @Test
    fun `write methods are rejected with 405`() {
        val baseUrl = server.start()
        val response = rawRequest("${baseUrl}new.txt", "PUT")

        assertTrue(response.statusLine.startsWith("HTTP/1.1 405"))
    }

    @Test
    fun `requests without token or with traversal are refused`() {
        val baseUrl = server.start()
        val url = URL(baseUrl)
        val noToken = rawRequest("http://${url.host}:${url.port}/Docs%20&%20Notes/", "PROPFIND")
        assertTrue(noToken.statusLine.startsWith("HTTP/1.1 404"))

        assertNull(server.stripTokenAndNormalize("${url.path}../secret"))
        assertFalse(server.isRunning.not())
    }

    private data class RawResponse(
        val statusLine: String,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    private fun rawRequest(
        fullUrl: String,
        method: String,
        headers: Map<String, String> = emptyMap()
    ): RawResponse {
        val parsed = URL(fullUrl)
        Socket(parsed.host, parsed.port).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val req = buildString {
                append("$method ${parsed.file.ifEmpty { "/" }} HTTP/1.1\r\n")
                append("Host: ${parsed.host}:${parsed.port}\r\n")
                headers.forEach { (k, v) -> append("$k: $v\r\n") }
                append("Connection: close\r\n\r\n")
            }
            out.write(req.toByteArray(StandardCharsets.US_ASCII))
            out.flush()

            val bytes = socket.getInputStream().readBytes()
            val sep = findHeaderEnd(bytes)
            val headText = String(bytes, 0, sep, StandardCharsets.US_ASCII)
            val lines = headText.split("\r\n")
            val statusLine = lines.first()
            val headerMap = lines.drop(1)
                .mapNotNull { line ->
                    val idx = line.indexOf(':')
                    if (idx <= 0) null else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
                }
                .toMap()
            val bodyStart = (sep + 4).coerceAtMost(bytes.size)
            return RawResponse(statusLine, headerMap, bytes.copyOfRange(bodyStart, bytes.size))
        }
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == '\r'.code.toByte() &&
                bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() &&
                bytes[i + 3] == '\n'.code.toByte()
            ) return i
        }
        return ByteArrayOutputStream().size()
    }
}
