package com.wihub.tv.iptv

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLDecoder
import java.security.MessageDigest

object M3uParser {

    private val attrRegex = Regex("""([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"""")

    fun parse(input: InputStream, playlistName: String): List<LiveChannel> {
        val channels = mutableListOf<LiveChannel>()
        val seenUrls = HashSet<String>()

        BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
            var pendingExtInf: String? = null
            val pendingHeaders = LinkedHashMap<String, String>()
            var line: String? = reader.readLine()
            while (line != null) {
                val trimmed = line.trim().trimStart('\uFEFF')
                when {
                    trimmed.isEmpty() -> Unit
                    trimmed.startsWith("#EXTINF:", ignoreCase = true) -> {
                        pendingExtInf = trimmed
                        pendingHeaders.clear()
                    }
                    trimmed.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                        parseExtVlcOpt(trimmed, pendingHeaders)
                    }
                    trimmed.startsWith("#KODIPROP:", ignoreCase = true) -> {
                        parseKodiProp(trimmed, pendingHeaders)
                    }
                    trimmed.startsWith("#") -> {
                        // Ignore other comments/directives (#EXTM3U, #EXTGRP, etc.)
                    }
                    trimmed.startsWith("http://", ignoreCase = true) ||
                        trimmed.startsWith("https://", ignoreCase = true) -> {
                        if (seenUrls.add(trimmed)) {
                            val meta = pendingExtInf ?: ""
                            val attrs = extractAttributes(meta)
                            val commaIdx = meta.lastIndexOf(',')
                            val displayName = if (commaIdx >= 0 && commaIdx + 1 < meta.length) {
                                meta.substring(commaIdx + 1).trim()
                            } else {
                                ""
                            }.ifEmpty { attrs["tvg-name"].orEmpty() }
                                .ifEmpty { "Canal ${channels.size + 1}" }

                            val tvgId = attrs["tvg-id"].orEmpty().trim()
                            val logo = attrs["tvg-logo"].orEmpty().trim()
                            val group = attrs["group-title"].orEmpty().trim()
                                .substringBefore(";")
                                .ifEmpty { playlistName }

                            channels.add(
                                LiveChannel(
                                    id = stableId(playlistName, trimmed),
                                    playlistName = playlistName,
                                    tvgId = tvgId,
                                    name = displayName,
                                    groupTitle = group,
                                    logoUrl = logo,
                                    streamUrl = trimmed,
                                    isFavorite = false,
                                    httpHeaders = if (pendingHeaders.isEmpty()) emptyMap() else pendingHeaders.toMap()
                                )
                            )
                        }
                        pendingExtInf = null
                        pendingHeaders.clear()
                    }
                }
                line = reader.readLine()
            }
        }
        return channels
    }

    private fun parseExtVlcOpt(line: String, out: MutableMap<String, String>) {
        val body = line.substringAfter(':', "").trim()
        val eqIdx = body.indexOf('=')
        if (eqIdx <= 0) return
        val key = body.substring(0, eqIdx).trim().lowercase()
        val value = body.substring(eqIdx + 1).trim()
        if (value.isEmpty()) return
        when (key) {
            "http-user-agent" -> out["User-Agent"] = value
            "http-referrer", "http-referer" -> out["Referer"] = value
            "http-origin" -> out["Origin"] = value
        }
    }

    private fun parseKodiProp(line: String, out: MutableMap<String, String>) {
        val body = line.substringAfter(':', "").trim()
        val prefix = "inputstream.adaptive.stream_headers="
        if (!body.startsWith(prefix, ignoreCase = true)) return
        val rawHeaders = body.substring(prefix.length).trim()
        if (rawHeaders.isEmpty()) return
        rawHeaders.split('&').forEach { pair ->
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val rawKey = pair.substring(0, eqIdx).trim()
            val rawVal = pair.substring(eqIdx + 1).trim()
            val decodedKey = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey).trim()
            val decodedVal = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal).trim()
            if (decodedKey.isEmpty() || decodedVal.isEmpty()) return@forEach
            val canonicalKey = when (decodedKey.lowercase()) {
                "user-agent" -> "User-Agent"
                "referer", "referrer" -> "Referer"
                "origin" -> "Origin"
                "cookie" -> "Cookie"
                else -> decodedKey
            }
            out[canonicalKey] = decodedVal
        }
    }

    private fun extractAttributes(extInf: String): Map<String, String> {
        if (extInf.isEmpty()) return emptyMap()
        val head = extInf.substringBeforeLast(',')
        val map = HashMap<String, String>()
        attrRegex.findAll(head).forEach { m ->
            map[m.groupValues[1].lowercase()] = m.groupValues[2]
        }
        return map
    }

    private fun stableId(playlistName: String, url: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val bytes = md.digest("$playlistName|$url".toByteArray(Charsets.UTF_8))
        return bytes.take(10).joinToString("") { "%02x".format(it) }
    }
}
