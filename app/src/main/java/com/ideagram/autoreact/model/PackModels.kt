package com.ideagram.autoreact.model

import android.net.Uri

enum class SegmentKind { TEASER, SPLIT, TALK }

enum class ExpertCrop(val labelFa: String) {
    FULL("کامل (Full)"),
    LEFT("نیمه چپ"),
    RIGHT("نیمه راست")
}

enum class LayoutPreset(val labelFa: String) {
    SPLIT_LEFT("کارشناس چپ / شما راست"),
    SPLIT_RIGHT("شما چپ / کارشناس راست"),
    EQUAL_SPLIT("تقسیم ۵۰ / ۵۰"),
    PIP_BR("قاب شناور پایین-راست")
}

enum class QualityPreset(
    val labelFa: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val videoBitrateKbps: Int,
    val audioBitrateKbps: Int
) {
    MOBILE_720P30("720p30 سریع و سبک (پیشنهادی گوشی)", 1280, 720, 30, 2200, 128),
    LITE_1080P30("1080p30 کم‌حجم (فول‌اچ‌دی)", 1920, 1080, 30, 2800, 128),
    STD_1080P30("1080p30 کیفیت بالا", 1920, 1080, 30, 4500, 160)
}

enum class SfxType(val labelFa: String) {
    NONE("خاموش"),
    BOOM_WHIP("ضربه سینمایی"),
    WHOOSH_WIPE("وایپ سریع"),
    RISER_IMPACT("رایزر و ضربه")
}

data class TalkAudioEntry(
    val id: String,
    val label: String,
    val text: String,
    val audioPath: String?,
    val durationSec: Double
)

data class CompiledSegment(
    val kind: SegmentKind,
    val startSec: Double = 0.0,
    val endSec: Double = 0.0,
    val durationSec: Double,
    val timelineStartSec: Double,
    val timelineEndSec: Double,
    val refId: String? = null,
    val audioPath: String? = null,
    val headline: String = "",
    val banner: String = "",
    val label: String = ""
)

data class RenderTarget(
    val id: String,
    val title: String,
    val outputFilename: String,
    val previewBanner: String,
    val segments: List<CompiledSegment>,
    val totalDurationSec: Double
)

data class LoadedPack(
    val sourceFileName: String,
    val speakerName: String,
    val sourceCredit: String,
    val channelName: String,
    val previewBanner: String,
    val outputBase: String,
    val talkEntries: List<TalkAudioEntry>,
    val targets: List<RenderTarget>
) {
    val readyAudioCount: Int get() = talkEntries.count { !it.audioPath.isNullOrBlank() }
}

data class SavedOutfit(
    val id: String,
    val name: String,
    val talkFilePath: String,
    val listenFilePath: String,
    val totalSizeMb: Double
)

data class RenderSettings(
    val quality: QualityPreset = QualityPreset.MOBILE_720P30,
    val layoutPreset: LayoutPreset = LayoutPreset.SPLIT_LEFT,
    val expertCrop: ExpertCrop = ExpertCrop.FULL,
    val mirrorHost: Boolean = false,
    val teaserBW: Boolean = true,
    val talkPip: Boolean = true,
    val guestVolume: Float = 1.0f,
    val hostVolume: Float = 1.0f,
    val sfxTeaser: SfxType = SfxType.BOOM_WHIP,
    val sfxCut: SfxType = SfxType.NONE,
    val useHardwareEncoder: Boolean = true,
    val speakerNameOverride: String = "",
    val sourceCreditOverride: String = "",
    val channelNameOverride: String = "Realist Geopolitics Decoded"
)

data class RenderJobRequest(
    val targets: List<RenderTarget>,
    val guestUri: Uri,
    val talkUriOrPath: String?,
    val listenUriOrPath: String?,
    val settings: RenderSettings,
    val maxTestSec: Double? = null
)

data class RenderProgressState(
    val isRunning: Boolean = false,
    val progressPct: Int = 0,
    val statusText: String = "آماده شروع رندر...",
    val detailText: String = "",
    val currentSegment: Int = 0,
    val totalSegments: Int = 0,
    val logs: List<String> = emptyList(),
    val lastOutputUri: Uri? = null,
    val lastOutputName: String? = null,
    val lastOutputSizeMb: Double = 0.0,
    val errorMessage: String? = null
)

object TimeFormat {
    fun parseTimeVal(value: Any?): Double {
        if (value == null) return 0.0
        if (value is Number) return value.toDouble()
        val s = value.toString().trim().replace(',', '.')
        if (s.contains(':')) {
            val parts = s.split(':').mapNotNull { it.toDoubleOrNull() }
            return when (parts.size) {
                3 -> parts[0] * 3600.0 + parts[1] * 60.0 + parts[2]
                2 -> parts[0] * 60.0 + parts[1]
                else -> 0.0
            }
        }
        return s.toDoubleOrNull() ?: 0.0
    }

    fun formatSec(sec: Double): String {
        val safe = if (sec.isFinite() && sec >= 0.0) sec.toLong() else 0L
        val h = safe / 3600
        val m = (safe % 3600) / 60
        val s = safe % 60
        return if (h > 0) "%02d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }
}
