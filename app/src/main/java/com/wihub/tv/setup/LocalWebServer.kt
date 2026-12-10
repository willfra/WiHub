package com.wihub.tv.setup

import android.content.Context
import android.graphics.Bitmap
import com.wihub.tv.R
import com.wihub.tv.data.WeatherRepository
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.ui.AcrylicBackdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale

class LocalWebServer(
    private val context: Context,
    private val configStore: WiHubConfigStore,
    private val weatherRepo: WeatherRepository,
    val pin: String,
    private val onStatusUpdate: (String) -> Unit,
    private val onClientAuthenticated: (() -> Unit)? = null,
    private val onConfigSaved: (() -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val port: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): Int {
        val sock = ServerSocket(0)
        serverSocket = sock
        acceptJob = scope.launch {
            while (isActive && !sock.isClosed) {
                val client = runCatching { sock.accept() }.getOrNull() ?: break
                launch { handleClient(client) }
            }
        }
        return sock.localPort
    }

    @Volatile
    private var cachedIndexHtmlBytes: ByteArray? = null
    @Volatile
    private var cachedLogoMarkBytes: ByteArray? = null
    @Volatile
    private var cachedLogoTextBytes: ByteArray? = null
    @Volatile
    private var cachedBgSourceHash: Int = 0
    @Volatile
    private var cachedBgJpegBytes: ByteArray? = null

    fun stop() {
        runCatching { serverSocket?.close() }
        acceptJob?.cancel()
        scope.cancel()
        cachedIndexHtmlBytes = null
        cachedLogoMarkBytes = null
        cachedLogoTextBytes = null
        cachedBgSourceHash = 0
        cachedBgJpegBytes = null
    }

    private suspend fun handleClient(socket: Socket) {
        socket.soTimeout = 15_000
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readLineAscii(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val fullPath = parts[1]
            val path = fullPath.substringBefore("?")
            val query = fullPath.substringAfter("?", "")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 8 * 1024 * 1024) ?: 0
            val bodyBytes = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    val html = cachedIndexHtmlBytes ?: context.assets.open("web/index.html").use { it.readBytes() }
                        .also { cachedIndexHtmlBytes = it }
                    writeResponse(output, 200, "OK", "text/html; charset=utf-8", html)
                    onStatusUpdate("Celular conectado · abrindo painel...")
                }

                method == "GET" && path == "/bg.jpg" -> {
                    val bmp = AcrylicBackdrop.cachedAcrylicBitmap
                    if (bmp != null) {
                        val hash = (System.identityHashCode(bmp) * 31) + bmp.generationId
                        val jpegBytes = if (hash == cachedBgSourceHash && cachedBgJpegBytes != null) {
                            cachedBgJpegBytes!!
                        } else {
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                            baos.toByteArray().also {
                                cachedBgSourceHash = hash
                                cachedBgJpegBytes = it
                            }
                        }
                        writeResponse(output, 200, "OK", "image/jpeg", jpegBytes)
                    } else {
                        writeResponse(output, 404, "Not Found", "text/plain", ByteArray(0))
                    }
                }

                method == "GET" && path == "/logo-mark.webp" -> {
                    val bytes = cachedLogoMarkBytes ?: loadDrawableRawBytes(R.drawable.logo_wihub_mark_inline)
                        ?.also { cachedLogoMarkBytes = it }
                    serveCachedAsset(output, bytes, "image/webp")
                }

                method == "GET" && path == "/logo-text.webp" -> {
                    val bytes = cachedLogoTextBytes ?: loadDrawableRawBytes(R.drawable.logo_wihub_text)
                        ?.also { cachedLogoTextBytes = it }
                    serveCachedAsset(output, bytes, "image/webp")
                }

                path.startsWith("/api/") -> {
                    val providedPin = headers["x-wihub-pin"]?.trim() ?: ""
                    if (providedPin != pin) {
                        writeJson(output, 401, JSONObject().put("error", "PIN inválido"))
                        return
                    }
                    routeApi(method, path, query, bodyBytes, output)
                }

                else -> {
                    writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not found".toByteArray())
                }
            }
        } catch (_: Exception) {
            // Ignore abrupt client disconnect
        } finally {
            runCatching { socket.close() }
        }
    }

    private suspend fun routeApi(
        method: String,
        path: String,
        query: String,
        body: ByteArray,
        output: OutputStream
    ) {
        when {
            method == "GET" && path == "/api/config" -> {
                val cfg = configStore.load()
                onStatusUpdate("Celular conectado com sucesso!")
                onClientAuthenticated?.invoke()
                writeJson(output, 200, cfg.toJson())
            }

            method == "POST" && path == "/api/config" -> {
                val parsed = runCatching { WiHubConfig.fromJson(body.toString(Charsets.UTF_8)) }.getOrNull()
                if (parsed == null) {
                    writeJson(output, 400, JSONObject().put("error", "JSON inválido"))
                    return
                }
                configStore.save(parsed)
                onStatusUpdate("Configurações salvas!")
                onConfigSaved?.invoke()
                writeJson(output, 200, JSONObject().put("ok", true))
            }

            method == "GET" && path == "/api/cities" -> {
                val q = parseQueryParam(query, "q")
                val cities = weatherRepo.searchCities(q)
                val arr = JSONArray()
                cities.forEach { c ->
                    arr.put(JSONObject().apply {
                        put("name", c.name)
                        put("region", c.region)
                        put("latitude", c.latitude)
                        put("longitude", c.longitude)
                    })
                }
                writeJson(output, 200, JSONObject().put("results", arr))
            }

            method == "POST" && path == "/api/wallpaper" -> {
                if (body.size < 128) {
                    writeJson(output, 400, JSONObject().put("error", "Imagem inválida"))
                    return
                }
                configStore.saveCustomWallpaper(body)
                val updated = configStore.load().copy(wallpaperId = "custom")
                configStore.save(updated)
                onStatusUpdate("Novo papel de parede recebido!")
                onConfigSaved?.invoke()
                writeJson(output, 200, JSONObject().put("ok", true))
            }

            else -> {
                writeJson(output, 404, JSONObject().put("error", "Rota desconhecida"))
            }
        }
    }

    private fun loadDrawableRawBytes(resId: Int): ByteArray? = runCatching {
        context.resources.openRawResource(resId).use { it.readBytes() }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun serveCachedAsset(output: OutputStream, bytes: ByteArray?, contentType: String) {
        if (bytes != null && bytes.isNotEmpty()) {
            writeResponse(output, 200, "OK", contentType, bytes)
        } else {
            writeResponse(output, 404, "Not Found", "text/plain", ByteArray(0))
        }
    }

    private fun parseQueryParam(query: String, key: String): String {
        if (query.isBlank()) return ""
        query.split("&").forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0 && pair.substring(0, idx) == key) {
                return runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }
                    .getOrDefault("")
            }
        }
        return ""
    }

    private fun readLineAscii(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val arr = baos.toByteArray()
                val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.ISO_8859_1)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            else -> "Not Found"
        }
        writeResponse(output, status, reason, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeResponse(output: OutputStream, code: Int, reason: String, contentType: String, body: ByteArray) {
        val header = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }
}
