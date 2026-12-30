package org.wulingcluster.hub.store

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoreHttpTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = TestServer()
    private val http = StoreHttp("http://127.0.0.1:${server.port}/store")
    private val content = "theme data".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(content)
        .joinToString("") { "%02x".format(it) }

    @After fun tearDown() { server.stop() }

    private fun Exchange.reply(code: Int, bytes: ByteArray, chunked: Boolean = false) {
        val size = if (chunked) "Transfer-Encoding: chunked" else "Content-Length: " + bytes.size
        val headers = responseHeaders.entries.joinToString("") { it.key + ": " + it.value + "\r\n" }
        out.write("HTTP/1.1 $code Test\r\nConnection: close\r\n$size\r\n$headers\r\n".toByteArray())
        if (chunked) out.write((bytes.size.toString(16) + "\r\n").toByteArray())
        out.write(bytes)
        if (chunked) out.write("\r\n0\r\n\r\n".toByteArray())
    }

    @Test fun readsApiErrorsAndRefusesRedirects() = runBlocking {
        var followed = false
        server.createContext("/store/api/v1/info") {
            it.responseHeaders["Location"] = "/redirect"
            it.reply(302, byteArrayOf())
        }
        server.createContext("/redirect") {
            followed = true
            it.reply(200, "{}".toByteArray())
        }
        server.createContext("/store/api/v1/themes") {
            it.reply(403, """{"error":"未开放下载"}""".toByteArray())
        }
        val failure = runCatching { http.json("info", token = "test") }.exceptionOrNull()
        assertEquals(302, (failure as StoreHttpException).status)
        assertFalse(followed)
        val denied = runCatching { http.json("themes") }.exceptionOrNull()
        assertEquals("未开放下载", denied?.message)
    }

    @Test fun readsJsonAndBoundsChunkedResponses() = runBlocking {
        server.createContext("/store/api/v1/identity") {
            it.reply(201, """{"token":"${it.requestMethod}"}""".toByteArray())
        }
        server.createContext("/store/api/v1/long") {
            it.reply(200, ByteArray(1024 * 1024 + 1), chunked = true)
        }
        server.createContext("/store/api/v1/deep") {
            it.reply(200, ("{\"a\":" + "[".repeat(70) + "]".repeat(70) + "}").toByteArray())
        }
        assertEquals("POST", http.json("identity", "POST").getString("token"))
        assertTrue(runCatching { http.json("long") }.isFailure)
        assertTrue(runCatching { http.json("deep") }.isFailure)
    }

    @Test fun streamsMultipartUtf8AndBothPreviews() = runBlocking {
        server.createContext("/store/api/v1/uploads") {
            val body = it.requestBody.use { input -> input.readBytes().decodeToString() }
            val boundary = it.requestHeaders.getValue("Content-Type").substringAfter("boundary=")
            val ok = it.requestHeaders["Authorization"] == "Bearer test" &&
                it.requestHeaders.getValue("Content-Length").toInt() == body.toByteArray().size &&
                body.startsWith("--$boundary\r\n") && body.endsWith("--$boundary--\r\n") &&
                listOf("星空", "theme data", "day.png", "night.png", "sun", "moon").all { s -> s in body }
            it.reply(200, """{"ok":$ok}""".toByteArray())
        }
        val form = StoreForm(
            temp.newFile().apply { writeBytes(content) }, "sun".toByteArray(), "moon".toByteArray(),
            mapOf("name" to "星空"),
        )
        val progress = mutableListOf<Float>()
        val result = http.json("uploads", "POST", "test", form) { progress.add(it) }
        assertTrue(result.getBoolean("ok"))
        assertEquals(1f, progress.last())
    }

    @Test fun resumesChecksWholeFileAndRejectsInvalidPrefix() = runBlocking {
        val file = temp.newFile()
        server.createContext("/store/api/v1/download") {
            if (it.requestHeaders["Range"] != "bytes=4-") it.reply(400, byteArrayOf())
            else {
                it.responseHeaders["Content-Range"] = "bytes 4-9/10"
                it.reply(206, content.copyOfRange(4, content.size))
            }
        }
        file.writeText("them")
        http.download("download", file, content.size.toLong(), sha)
        assertEquals("theme data", file.readText())
        file.writeText("oops")
        val error = runCatching { http.download("download", file, content.size.toLong(), sha) }
        assertTrue(error.isFailure)
        assertFalse(file.exists())
    }

    @Test fun rejectsOutOfOrderRangeAndClearsPartialFileForRetry() = runBlocking {
        val file = temp.newFile().apply { writeText("them") }
        server.createContext("/store/api/v1/download") {
            it.responseHeaders["Content-Range"] = "bytes 6-9/10"
            it.reply(206, content.copyOfRange(6, content.size))
        }
        val failure = runCatching { http.download("download", file, content.size.toLong(), sha) }
        assertTrue(failure.isFailure)
        assertFalse(file.exists())
    }

    @Test fun retriesFullDownloadWhenRangeUnsupportedAndLimitsStream() = runBlocking {
        val file = temp.newFile().apply { writeText("old") }
        server.createContext("/store/api/v1/download") { it.reply(200, content, chunked = true) }
        http.download("download", file, content.size.toLong(), sha)
        assertEquals("theme data", file.readText())
        file.writeText("")
        assertTrue(runCatching { http.download("download", file, 3, sha) }.isFailure)
        assertTrue(file.length() <= 3L)
    }
}

// The Android unit-test compile classpath omits jdk.httpserver.
private class TestServer {
    private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port = socket.localPort
    private val handlers = ConcurrentHashMap<String, (Exchange) -> Unit>()
    private val worker = thread(isDaemon = true) {
        while (!socket.isClosed) {
            try {
                socket.accept().use { connection ->
                    connection.soTimeout = 5000
                    val input = connection.getInputStream().buffered()
                    val head = input.readHttpLine().split(' ')
                    val headers = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
                    while (true) {
                        val line = input.readHttpLine()
                        if (line.isEmpty()) break
                        headers[line.substringBefore(':')] = line.substringAfter(':').trim()
                    }
                    val length = headers["Content-Length"]?.toInt() ?: 0
                    val body = ByteArray(length)
                    java.io.DataInputStream(input).readFully(body)
                    val request = Exchange(head[0], headers, body.inputStream(), connection.getOutputStream())
                    handlers.getValue(head[1])(request)
                }
            } catch (_: SocketException) {
                // A rejected response can interrupt the server's write.
            }
        }
    }

    fun createContext(path: String, handler: (Exchange) -> Unit) { handlers[path] = handler }

    fun stop() {
        socket.close()
        worker.join(1500)
    }
}

private fun InputStream.readHttpLine(): String = buildString {
    while (true) {
        val c = read()
        check(c != -1 && length < 4096)
        if (c == 10) break
        if (c != 13) append(c.toChar())
    }
}

private class Exchange(
    val requestMethod: String,
    val requestHeaders: Map<String, String>,
    val requestBody: InputStream,
    val out: OutputStream,
) {
    val responseHeaders = mutableMapOf<String, String>()
}
