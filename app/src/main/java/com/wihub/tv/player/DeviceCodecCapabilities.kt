package com.wihub.tv.player

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log

data class CodecProfileInfo(
    val name: String,
    val mimeType: String,
    val isEncoder: Boolean,
    val isSoftwareOnly: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val supports4kSize: Boolean,
    val profileLevels: List<Pair<Int, Int>> = emptyList()
)

data class CodecCapabilitiesSnapshot(
    val maxVideoWidth: Int,
    val maxVideoHeight: Int,
    val supports4kVideo: Boolean,
    val supportsHevc4k: Boolean,
    val supportsHevcMain10_4k: Boolean,
    val supportsAvc4k: Boolean,
    val supportsDtsAudio: Boolean,
    val supportsTrueHdAudio: Boolean,
    val supportsAc3Audio: Boolean,
    val supportsEac3Audio: Boolean,
    val isLowRam: Boolean
)

object DeviceCodecCapabilities {
    private const val TAG = "WiHubCodecs"
    private const val HEVC_PROFILE_MAIN10 = 2       // CodecProfileLevel.HEVCProfileMain10
    private const val HEVC_PROFILE_MAIN10_HDR10 = 4096
    private const val HEVC_MAIN_TIER_LEVEL_5 = 65536 // CodecProfileLevel.HEVCMainTierLevel5
    private val MODERN_VIDEO_MIMES = setOf(
        "video/hevc", "video/avc", "video/x-vnd.on2.vp9", "video/av01"
    )

    @Volatile
    private var cached: CodecCapabilitiesSnapshot? = null

    fun inspect(context: Context): CodecCapabilitiesSnapshot {
        cached?.let { return it }
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val isLowRam = (am?.isLowRamDevice == true) ||
            (memInfo.totalMem in 1L..(1_400L * 1024L * 1024L))

        val collected = mutableListOf<CodecProfileInfo>()
        runCatching {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in infos) {
                if (info.isEncoder) continue
                val sw = isSoftwareCodec(info)
                for (type in info.supportedTypes) {
                    val lowType = type.lowercase()
                    if (!lowType.startsWith("video/") && !lowType.startsWith("audio/")) continue
                    val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                    val vCaps = caps.videoCapabilities
                    val maxW = vCaps?.supportedWidths?.upper ?: 0
                    val maxH = vCaps?.supportedHeights?.upper ?: 0
                    val supports4k = vCaps?.isSizeSupported(3840, 2160) == true
                    val pls = caps.profileLevels?.map { it.profile to it.level }.orEmpty()
                    collected.add(
                        CodecProfileInfo(
                            name = info.name,
                            mimeType = lowType,
                            isEncoder = false,
                            isSoftwareOnly = sw,
                            maxWidth = maxW,
                            maxHeight = maxH,
                            supports4kSize = supports4k,
                            profileLevels = pls
                        )
                    )
                }
            }
        }.onFailure { t ->
            runCatching { Log.w(TAG, "Falha ao consultar MediaCodecList: ${t.message}") }
        }

        val snapshot = evaluateCapabilities(collected, isLowRam = isLowRam)
        cached = snapshot
        runCatching {
            Log.i(
                TAG,
                "Codecs: maxVideo=${snapshot.maxVideoWidth}x${snapshot.maxVideoHeight}, " +
                    "4k=${snapshot.supports4kVideo} (hevc=${snapshot.supportsHevc4k}, main10=${snapshot.supportsHevcMain10_4k}), " +
                    "dts=${snapshot.supportsDtsAudio}, trueHd=${snapshot.supportsTrueHdAudio}, lowRam=${snapshot.isLowRam}"
            )
        }
        return snapshot
    }

    fun evaluateCapabilities(
        codecs: List<CodecProfileInfo>,
        isLowRam: Boolean
    ): CodecCapabilitiesSnapshot {
        val decoders = codecs.filter { !it.isEncoder }
        val hwModernVideo = decoders.filter {
            !it.isSoftwareOnly &&
                it.mimeType in MODERN_VIDEO_MIMES &&
                it.maxWidth in 1..16383 &&
                it.maxHeight in 1..16383
        }

        val maxW = hwModernVideo.maxOfOrNull { it.maxWidth } ?: 1920
        val maxH = hwModernVideo.maxOfOrNull { it.maxHeight } ?: 1080

        val hwHevc4kCodecs = hwModernVideo.filter { it.mimeType == "video/hevc" && it.supports4kSize }
        val supportsHevc4k = hwHevc4kCodecs.isNotEmpty()
        val supportsHevcMain10_4k = hwHevc4kCodecs.any { c ->
            c.profileLevels.any { (profile, level) ->
                (profile == HEVC_PROFILE_MAIN10 || profile == HEVC_PROFILE_MAIN10_HDR10) &&
                    level >= HEVC_MAIN_TIER_LEVEL_5
            }
        }
        val supportsAvc4k = hwModernVideo.any { it.mimeType == "video/avc" && it.supports4kSize }
        val supports4kVideo = !isLowRam && (supportsHevc4k || supportsAvc4k)

        val audioTypes = decoders.map { it.mimeType.lowercase() }.toSet()
        return CodecCapabilitiesSnapshot(
            maxVideoWidth = maxW,
            maxVideoHeight = maxH,
            supports4kVideo = supports4kVideo,
            supportsHevc4k = supportsHevc4k,
            supportsHevcMain10_4k = supportsHevcMain10_4k,
            supportsAvc4k = supportsAvc4k,
            supportsDtsAudio = "audio/vnd.dts" in audioTypes || "audio/vnd.dts.hd" in audioTypes,
            supportsTrueHdAudio = "audio/true-hd" in audioTypes,
            supportsAc3Audio = "audio/ac3" in audioTypes,
            supportsEac3Audio = "audio/eac3" in audioTypes,
            isLowRam = isLowRam
        )
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        val low = info.name.lowercase()
        if (low.startsWith("omx.google.") || low.startsWith("c2.android.")) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly
    }
}
