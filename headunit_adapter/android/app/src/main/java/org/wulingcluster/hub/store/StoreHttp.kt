package org.wulingcluster.hub.store

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.SSLException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.wulingcluster.theme.parseThemeJson

internal data class StoreForm(
    val file: File,
    val day: ByteArray,
    val night: ByteArray,
    val fields: Map<String, String>,
)

internal class StoreHttpException(val status: Int, message: String) : IOException(message)

private const val MIB = 1024 * 1024
private const val MAX_PREVIEW = 8 * MIB

/** The repository supplies the canonical origin. Paths are built locally, never taken from API URLs. */
internal class StoreHttp(val source: String) {
    suspend fun json(
        path: String,
        method: String = "GET",
        token: String? = null,
        form: StoreForm? = null,
        progress: (Float) -> Unit = {},
    ): JSONObject = request(path, method, token, large = form != null) { conn ->
        conn.setRequestProperty("Accept", "application/json")
        if (form != null) conn.sendForm(form, progress)
        else if (method == "POST" || method == "PUT") {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.outputStream.close()
        }
        conn.expectSuccess()
        val bytes = conn.readBytes(MIB)
        try {
            parseThemeJson(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: Exception) {
            throw StoreHttpException(conn.responseCode, "仪表源返回格式有误，请确认地址和接口版本")
        }
    }

    suspend fun image(path: String): ByteArray = request(path) { conn ->
        conn.setRequestProperty("Accept", "image/png")
        conn.expectSuccess()
        conn.readBytes(MAX_PREVIEW)
    }

    /** The caller keys private partial files by package digest and serializes writes to each file. */
    suspend fun download(
        path: String,
        file: File,
        size: Long,
        sha256: String,
        progress: (Float) -> Unit = {},
    ) {
        require(size in 1..MAX_STORE_BYTES && sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "主题文件信息无效" }
        val offset = file.length().takeIf { it in 1 until size } ?: 0L
        request(path, large = true) { conn ->
            if (offset > 0L) {
                conn.setRequestProperty("Range", "bytes=$offset-")
                if (conn.responseCode == 416) {
                    file.delete()
                    throw StoreHttpException(416, "仪表源无法续传，请重新下载")
                }
            }
            conn.expectSuccess()
            val start = when (conn.responseCode) {
                // A server without range support replies with the complete file.
                200 -> 0L
                206 -> {
                    val expectedRange = "bytes $offset-${size - 1}/$size"
                    if (conn.getHeaderField("Content-Range") != expectedRange) {
                        file.delete()
                        throw StoreHttpException(206, "续传范围不匹配，请重新下载")
                    }
                    offset
                }
                else -> throw StoreHttpException(conn.responseCode, "仪表源未返回主题包")
            }
            val remaining = size - start
            val length = conn.getHeaderField("Content-Length")
            check(length == null || length.toLongOrNull() == remaining) { "下载文件长度不匹配" }
            conn.inputStream.use { input ->
                FileOutputStream(file, start > 0).buffered().use { output ->
                    input.transfer(output, remaining) { count ->
                        if (count < remaining) progress((start + count).toFloat() / size)
                    }
                }
            }
        }
        withContext(Dispatchers.IO) {
            // Include the pre-existing prefix. An interrupted transfer may leave a corrupt prefix.
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (file.length() != size || !actual.equals(sha256, ignoreCase = true)) {
                file.delete()
                throw StoreHttpException(0, "主题文件 SHA-256 校验失败，请重新下载")
            }
            progress(1f)
        }
    }

    private suspend fun <T : Any> request(
        path: String,
        method: String = "GET",
        token: String? = null,
        large: Boolean = false,
        block: suspend (HttpURLConnection) -> T,
    ): T = withContext(Dispatchers.IO) {
        val route = path.substringBefore('?')
        require(route.split('/').all { it.matches(Regex("[A-Za-z0-9_-]+")) }) { "仪表源请求路径无效" }
        require(path.none { it <= ' ' || it == '#' }) { "仪表源请求参数无效" }
        require(token == null || (token.length in 1..1024 && token.all { it in '!'..'~' })) { "投稿凭证格式无效" }
        val conn = (URL("$source/api/v1/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 8_000
            readTimeout = if (large) 60_000 else 15_000
            setRequestProperty("Accept-Encoding", "identity")
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            withTimeoutOrNull(if (large) 600_000L else 30_000L) {
                // Disconnect a stalled blocking read/write on an IO thread on cancellation.
                val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        conn.disconnect()
                    }
                }
                try {
                    block(conn)
                } catch (e: IOException) {
                    ensureActive()
                    throw e
                } finally {
                    closer.cancel()
                }
            } ?: throw SocketTimeoutException()
        } catch (e: StoreHttpException) {
            throw e
        } catch (e: IOException) {
            val reason = when (e) {
                is SocketTimeoutException -> "连接仪表源超时，请稍后再试"
                is UnknownHostException -> "无法解析仪表源地址，请检查地址和网络"
                is SSLException -> "仪表源安全连接失败，请检查证书与系统时间"
                else -> "传输失败，请检查网络、仪表源和本地存储空间"
            }
            throw StoreHttpException(0, reason)
        }
    }
}

private suspend fun HttpURLConnection.expectSuccess() {
    val status = responseCode
    if (status in 200..299) return
    val reason = when (status) {
        in 300..399 -> "仪表源发生重定向，请填写最终地址"
        401 -> "投稿凭证已失效"
        403 -> "仪表源不允许此操作"
        404 -> "未找到资源，请检查仪表源地址"
        413 -> "上传内容过大"
        429 -> "操作过于频繁，请稍后重试"
        503 -> "仪表源暂时不可用，请稍后重试"
        else -> "仪表源请求失败（HTTP $status）"
    }
    // Only show a bounded, plain-text API explanation. Never expose raw HTML/exception bodies.
    val detail = if (status in 400..499) {
        val bytes = errorStream?.use { it.readLimited(32 * 1024) }
        if (bytes == null) null else runCatching {
            (parseThemeJson(bytes.decodeToString()).opt("error") as? String)?.trim()?.take(180)
        }.getOrNull()?.takeIf { message ->
            message.isNotBlank() && message.none { it.isISOControl() || it.category == CharCategory.FORMAT }
        }
    } else null
    throw StoreHttpException(status, detail ?: reason)
}

private suspend fun HttpURLConnection.readBytes(maxBytes: Int): ByteArray {
    check((getHeaderField("Content-Length")?.toLongOrNull() ?: 0L) <= maxBytes) { "仪表源响应过大" }
    return inputStream.use { it.readLimited(maxBytes) }
}

private suspend fun InputStream.readLimited(maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buf)
        if (n == -1) break
        check(n <= maxBytes - out.size()) { "仪表源响应过大" }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private suspend fun InputStream.transfer(out: OutputStream, size: Long, progress: (Long) -> Unit) {
    val buf = ByteArray(64 * 1024)
    var count = 0L
    var last = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buf)
        if (n == -1) break
        count += n
        check(count <= size) { "主题文件超过标注大小" }
        out.write(buf, 0, n)
        if (count - last >= size / 100 || count == size) {
            last = count
            progress(count)
        }
    }
    check(count == size) { "主题文件传输中断，可重试续传" }
}

/** Send a fixed-length multipart body without buffering the ZIP or duplicating preview images. */
private suspend fun HttpURLConnection.sendForm(form: StoreForm, progress: (Float) -> Unit) {
    val size = form.file.length()
    require(size in 1..MAX_STORE_BYTES && form.day.size <= MAX_PREVIEW && form.night.size <= MAX_PREVIEW) {
        "主题或预览图过大"
    }
    val boundary = "Wuling-${UUID.randomUUID()}"
    fun header(name: String, file: String, type: String) =
        "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"$file\"\r\nContent-Type: $type\r\n\r\n"
    val fields = buildString {
        form.fields.forEach { (key, value) ->
            require(key.matches(Regex("[a-zA-Z]+"))) { "上传字段无效" }
            append("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n")
        }
        append(header("file", "theme.wctheme.zip", "application/zip"))
    }.toByteArray()
    require(fields.size <= 64 * 1024) { "投稿资料过长" }
    val tail = buildList {
        for ((key, data) in listOf("day" to form.day, "night" to form.night)) {
            if (data.isNotEmpty()) {
                add(("\r\n" + header(key, "$key.png", "image/png")).toByteArray())
                add(data)
            }
        }
        add("\r\n--$boundary--\r\n".toByteArray())
    }
    val total = fields.size + size + tail.sumOf { it.size }
    doOutput = true
    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
    setFixedLengthStreamingMode(total.toInt())
    outputStream.buffered().use { out ->
        out.write(fields)
        form.file.inputStream().use { input ->
            input.transfer(out, size) { progress((it + fields.size).toFloat() / total) }
        }
        tail.forEach { currentCoroutineContext().ensureActive(); out.write(it) }
    }
    progress(1f)
}
