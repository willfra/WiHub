package com.wihub.tv.player

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import okhttp3.Call
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import kotlin.math.min

@OptIn(UnstableApi::class)
class OkHttpStreamDataSource private constructor(
    private val callFactory: Call.Factory,
    private val userAgent: String?,
    private val defaultRequestProperties: HttpDataSource.RequestProperties?
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    class Factory(
        private val callFactory: Call.Factory,
        private val userAgent: String? = null
    ) : HttpDataSource.Factory {
        private val defaultRequestProperties = HttpDataSource.RequestProperties()

        override fun setDefaultRequestProperties(
            defaultRequestProperties: Map<String, String>
        ): HttpDataSource.Factory {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
            return this
        }

        override fun createDataSource(): HttpDataSource {
            return OkHttpStreamDataSource(callFactory, userAgent, defaultRequestProperties)
        }
    }

    private val requestProperties = HttpDataSource.RequestProperties()
    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseByteStream: InputStream? = null
    private var opened = false
    private var bytesToRead: Long = 0L
    private var bytesRead: Long = 0L

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    override fun getResponseCode(): Int {
        val r = response
        return if (r == null || r.code <= 0) -1 else r.code
    }

    override fun getResponseHeaders(): Map<String, List<String>> {
        return response?.headers?.toMultimap() ?: emptyMap()
    }

    override fun getUri(): Uri? {
        val currentResponse = response
        return if (currentResponse != null) {
            Uri.parse(currentResponse.request.url.toString())
        } else {
            dataSpec?.uri
        }
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        this.bytesRead = 0L
        this.bytesToRead = 0L
        transferInitializing(dataSpec)

        val request = buildRequest(dataSpec)
        val resp: Response = try {
            callFactory.newCall(request).execute()
        } catch (e: IOException) {
            runCatching {
                Log.w(TAG, "IO open ${dataSpec.uri.host}${dataSpec.uri.encodedPath}: ${e.message}")
            }
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        this.response = resp

        val code = resp.code
        if (!resp.isSuccessful) {
            if (code == 416 && dataSpec.position > 0L && dataSpec.length == C.LENGTH_UNSET.toLong()) {
                val docSize = HttpUtil.getDocumentSize(resp.header("Content-Range"))
                if (docSize != C.LENGTH_UNSET.toLong() && dataSpec.position == docSize) {
                    closeConnectionQuietly()
                    opened = true
                    transferStarted(dataSpec)
                    return 0L
                }
            }

            val errorBytes = readErrorBodyBounded(resp)
            val headersMap = resp.headers.toMultimap()
            val message = resp.message
            closeConnectionQuietly()

            runCatching {
                Log.w(TAG, "HTTP $code ${dataSpec.uri.host}${dataSpec.uri.encodedPath}")
            }
            val cause: IOException? = if (code == 416) {
                androidx.media3.datasource.DataSourceException(
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                )
            } else {
                null
            }
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                message,
                cause,
                headersMap,
                dataSpec,
                errorBytes
            )
        }

        val body = resp.body
        if (body == null) {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException(
                "Empty HTTP response body",
                dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        responseByteStream = body.byteStream()
        bytesToRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            HttpUtil.getContentLength(
                resp.header("Content-Length"),
                resp.header("Content-Range")
            )
        }

        opened = true
        transferStarted(dataSpec)
        return bytesToRead
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val activeSpec = dataSpec ?: return C.RESULT_END_OF_INPUT
        val stream = responseByteStream ?: return C.RESULT_END_OF_INPUT

        val toRead = if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            min(length.toLong(), remaining).toInt()
        } else {
            length
        }

        val read = try {
            stream.read(buffer, offset, toRead)
        } catch (e: IOException) {
            runCatching {
                Log.w(TAG, "IO read ${activeSpec.uri.host}${activeSpec.uri.encodedPath}: ${e.message}")
            }
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                activeSpec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }

        if (read == -1) return C.RESULT_END_OF_INPUT
        bytesRead += read
        bytesTransferred(read)
        return read
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun close() {
        val wasOpened = opened
        opened = false
        closeConnectionQuietly()
        dataSpec = null
        if (wasOpened) {
            transferEnded()
        }
    }

    private fun buildRequest(dataSpec: DataSpec): Request {
        val mergedHeaders = LinkedHashMap<String, String>()
        defaultRequestProperties?.snapshot?.forEach { (k, v) -> mergedHeaders[k] = v }
        requestProperties.snapshot.forEach { (k, v) -> mergedHeaders[k] = v }
        dataSpec.httpRequestHeaders.forEach { (k, v) -> mergedHeaders[k] = v }

        val builder = Request.Builder().url(dataSpec.uri.toString())
        var hasUserAgent = false
        for ((k, v) in mergedHeaders) {
            if (k.equals("User-Agent", ignoreCase = true)) {
                hasUserAgent = true
            }
            builder.header(k, v)
        }
        if (!hasUserAgent && !userAgent.isNullOrBlank()) {
            builder.header("User-Agent", userAgent)
        }

        HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)?.let { rangeHeader ->
            builder.header("Range", rangeHeader)
        }
        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            builder.header("Accept-Encoding", "identity")
        }

        val reqBody = when (dataSpec.httpMethod) {
            DataSpec.HTTP_METHOD_POST -> (dataSpec.httpBody ?: ByteArray(0)).toRequestBody(null)
            else -> null
        }
        builder.method(dataSpec.httpMethodString, reqBody)
        return builder.build()
    }

    private fun readErrorBodyBounded(resp: Response): ByteArray {
        return runCatching {
            val stream = resp.body?.byteStream() ?: return@runCatching ByteArray(0)
            val buf = ByteArray(4096)
            var total = 0
            while (total < buf.size) {
                val r = stream.read(buf, total, buf.size - total)
                if (r <= 0) break
                total += r
            }
            if (total == buf.size) buf else buf.copyOf(total)
        }.getOrDefault(ByteArray(0))
    }

    private fun closeConnectionQuietly() {
        runCatching { responseByteStream?.close() }
        responseByteStream = null
        runCatching { response?.close() }
        response = null
    }

    companion object {
        private const val TAG = "WiHubDataSource"
    }
}
