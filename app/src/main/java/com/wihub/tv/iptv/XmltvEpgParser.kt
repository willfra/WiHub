package com.wihub.tv.iptv

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Streaming XMLTV parser: only keeps programmes whose channel exists in allowedChannelIds
 * and whose time window overlaps windowStartMs..windowEndMs, protecting 1 GB RAM TVs.
 */
object XmltvEpgParser {

    fun parse(
        input: InputStream,
        allowedChannelIds: Set<String>,
        windowStartMs: Long,
        windowEndMs: Long
    ): List<EpgProgram> {
        val result = mutableListOf<EpgProgram>()
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newPullParser()
        parser.setInput(input, "UTF-8")

        var inTargetProgramme = false
        var currentChannel = ""
        var currentStart = 0L
        var currentEnd = 0L
        var currentTitle: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name
                    if (tag == "programme") {
                        val ch = parser.getAttributeValue(null, "channel")?.trim().orEmpty()
                        if (ch.isNotEmpty() && (allowedChannelIds.isEmpty() || ch in allowedChannelIds)) {
                            val startMs = parseXmltvTime(parser.getAttributeValue(null, "start"))
                            val stopMs = parseXmltvTime(parser.getAttributeValue(null, "stop"))
                            if (startMs > 0L && stopMs > startMs &&
                                stopMs >= windowStartMs && startMs <= windowEndMs
                            ) {
                                inTargetProgramme = true
                                currentChannel = ch
                                currentStart = startMs
                                currentEnd = stopMs
                                currentTitle = null
                            } else {
                                inTargetProgramme = false
                            }
                        } else {
                            inTargetProgramme = false
                        }
                    } else if (inTargetProgramme && tag == "title" && currentTitle == null) {
                        currentTitle = runCatching { parser.nextText()?.trim() }.getOrNull()
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "programme" && inTargetProgramme) {
                        val title = currentTitle.orEmpty()
                        if (title.isNotEmpty()) {
                            result.add(
                                EpgProgram(
                                    channelTvgId = currentChannel,
                                    title = title,
                                    startUtcMs = currentStart,
                                    endUtcMs = currentEnd
                                )
                            )
                        }
                        inTargetProgramme = false
                    }
                }
            }
            event = parser.next()
        }
        return result
    }

    /**
     * Parses XMLTV timestamp such as "20261128013000 +0000" or "20261128013000 -0300" or "20261128013000".
     */
    private val xmltvDateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
    }
    private val xmltvTimeZoneCache = java.util.concurrent.ConcurrentHashMap<String, TimeZone>()

    fun parseXmltvTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val clean = raw.trim()
        var firstEnd = 0
        while (firstEnd < clean.length && !clean[firstEnd].isWhitespace()) firstEnd++
        val digits = if (firstEnd == clean.length) clean else clean.substring(0, firstEnd)
        if (digits.length < 12) return 0L
        val padded = if (digits.length >= 14) digits.substring(0, 14) else digits.padEnd(14, '0')

        var tzKey = "UTC"
        if (firstEnd < clean.length) {
            var secondStart = firstEnd
            while (secondStart < clean.length && clean[secondStart].isWhitespace()) secondStart++
            if (secondStart < clean.length) {
                var secondEnd = secondStart
                while (secondEnd < clean.length && !clean[secondEnd].isWhitespace()) secondEnd++
                val tzPart = clean.substring(secondStart, secondEnd)
                if ((tzPart.startsWith("+") || tzPart.startsWith("-")) && tzPart.length == 5) {
                    tzKey = "GMT$tzPart"
                }
            }
        }

        val fmt = xmltvDateFormat.get() ?: SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        fmt.timeZone = xmltvTimeZoneCache.getOrPut(tzKey) { TimeZone.getTimeZone(tzKey) }
        return runCatching { fmt.parse(padded)?.time ?: 0L }.getOrDefault(0L)
    }
}
