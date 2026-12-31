package com.ideagram.autoreact.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.ideagram.autoreact.model.*
import java.io.File
import java.io.FileInputStream
import java.util.Locale

class RenderEngine(
    private val context: Context,
    private val onProgress: (pct: Int, status: String, detail: String, segIdx: Int, segTotal: Int) -> Unit,
    private val onLog: (String) -> Unit
) {
    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
        FFmpegKit.cancel()
    }

    private fun resolveInputForFfmpeg(uriOrPath: String): String {
        return if (uriOrPath.startsWith("content://")) {
            FFmpegKitConfig.getSafParameterForRead(context, Uri.parse(uriOrPath))
        } else {
            uriOrPath
        }
    }

    private fun stageShortHostFile(uriOrPath: String?, dest: File): String? {
        if (uriOrPath.isNullOrBlank()) return null
        if (!uriOrPath.startsWith("content://")) {
            return if (File(uriOrPath).exists()) uriOrPath else null
        }
        return try {
            context.contentResolver.openInputStream(Uri.parse(uriOrPath))?.use { inp ->
                dest.outputStream().use { out -> inp.copyTo(out, 64 * 1024) }
            }
            if (dest.exists() && dest.length() > 1024) dest.absolutePath else uriOrPath
        } catch (_: Throwable) {
            uriOrPath
        }
    }

    fun renderTarget(
        target: RenderTarget,
        guestUri: Uri,
        talkUriOrPath: String?,
        listenUriOrPath: String?,
        settings: RenderSettings,
        maxTestSec: Double? = null
    ): Pair<Uri, Double> {
        cancelled = false
        val jobDir = File(context.cacheDir, "render_job_${System.currentTimeMillis()}")
        jobDir.mkdirs()

        try {
            val segments = buildRenderSegments(target, maxTestSec)
            if (segments.isEmpty()) throw IllegalStateException("تایم‌لاین خالی است.")

            val q = settings.quality
            val W = q.width
            val H = q.height
            val fps = q.fps
            val vBitrate = "${q.videoBitrateKbps}k"
            val aBitrate = "${q.audioBitrateKbps}k"
            val totalDur = segments.sumOf { it.durationSec }.coerceAtLeast(0.1)

            val outName = if (maxTestSec != null) {
                target.outputFilename.replace(Regex("\\.mp4$", RegexOption.IGNORE_CASE), "_TEST12S.mp4")
            } else {
                target.outputFilename
            }

            onLog("شروع رندر نیتیو FFmpeg: $outName (${TimeFormat.formatSec(totalDur)} • ${segments.size} بخش)")

            val localTalkPath = stageShortHostFile(talkUriOrPath, File(jobDir, "host_talk.mp4"))
            val localListenPath = stageShortHostFile(listenUriOrPath, File(jobDir, "host_listen.mp4"))

            val sfxCache = File(context.cacheDir, "sfx_cache").apply { mkdirs() }
            val sfxTeaserFile = SfxGenerator.ensureSfxWav(sfxCache, settings.sfxTeaser)
            val sfxCutFile = SfxGenerator.ensureSfxWav(sfxCache, settings.sfxCut)
            val sfxRiserFile = SfxGenerator.ensureSfxWav(sfxCache, SfxType.RISER_IMPACT)

            val segmentFiles = mutableListOf<File>()
            var completedDur = 0.0
            var lastGuestSnapFile: File? = null

            for ((idx, seg) in segments.withIndex()) {
                if (cancelled) throw IllegalStateException("رندر توسط کاربر لغو شد.")

                val prevSeg = if (idx > 0) segments[idx - 1] else null
                val segOut = File(jobDir, "seg_%04d.mp4".format(Locale.US, idx))
                val overlayPng = OverlayGenerator.generateSegmentOverlayPng(
                    File(jobDir, "ov_%04d.png".format(Locale.US, idx)),
                    seg, settings, W, H
                )

                val sfxFile: File? = if (idx > 0) {
                    when {
                        seg.kind == SegmentKind.TEASER -> sfxTeaserFile
                        prevSeg?.kind == SegmentKind.TEASER && seg.kind != SegmentKind.TEASER -> sfxRiserFile
                        else -> sfxCutFile
                    }
                } else null

                val statusLabel = "رندر بخش ${idx + 1} از ${segments.size} (${seg.kind.name})"
                onLog("▶ $statusLabel — ${String.format(Locale.US, "%.1fs", seg.durationSec)}")

                val segErr = renderSingleSegment(
                    seg = seg,
                    segOut = segOut,
                    overlayPng = overlayPng,
                    sfxFile = sfxFile,
                    guestUri = guestUri,
                    talkUriOrPath = localTalkPath,
                    listenUriOrPath = localListenPath,
                    lastGuestSnapFile = lastGuestSnapFile,
                    settings = settings,
                    W = W, H = H, fps = fps,
                    vBitrate = vBitrate, aBitrate = aBitrate,
                    onSegProgress = { segFrac ->
                        val curSec = completedDur + seg.durationSec * segFrac
                        val overall = (curSec / totalDur * 96.0).toInt().coerceIn(0, 96)
                        onProgress(
                            overall,
                            statusLabel,
                            "${TimeFormat.formatSec(curSec)} / ${TimeFormat.formatSec(totalDur)}",
                            idx + 1,
                            segments.size
                        )
                    }
                )
                if (segErr != null) {
                    if (cancelled) throw IllegalStateException("رندر لغو شد.")
                    throw IllegalStateException("خطا در رندر بخش ${idx + 1} (${seg.label}): $segErr")
                }

                // Capture frame snapshot from guest for next Talk PiP
                if (seg.kind != SegmentKind.TALK && settings.talkPip) {
                    val snap = File(jobDir, "pip_snap.jpg")
                    val gInput = resolveInputForFfmpeg(guestUri.toString())
                    val snapTime = (seg.startSec + seg.durationSec - 0.15).coerceAtLeast(seg.startSec)
                    FFmpegKit.executeWithArguments(
                        arrayOf("-y", "-ss", fmtD(snapTime), "-i", gInput, "-frames:v", "1", "-q:v", "4", snap.absolutePath)
                    )
                    if (snap.exists() && snap.length() > 500) lastGuestSnapFile = snap
                }

                segmentFiles.add(segOut)
                completedDur += seg.durationSec
                overlayPng.delete()
            }

            if (cancelled) throw IllegalStateException("رندر لغو شد.")

            onProgress(97, "اتصال نهایی بخش‌ها (Lossless Concat)...", outName, segments.size, segments.size)
            onLog("🔗 اتصال ${segmentFiles.size} بخش بدون رندر مجدد (-c copy)...")

            val concatList = File(jobDir, "concat.txt")
            concatList.writeText(segmentFiles.joinToString("\n") { "file '${it.absolutePath}'" })
            val finalLocal = File(jobDir, outName)

            val concatSession = FFmpegKit.executeWithArguments(
                arrayOf(
                    "-y", "-f", "concat", "-safe", "0",
                    "-i", concatList.absolutePath,
                    "-c", "copy", "-movflags", "+faststart",
                    finalLocal.absolutePath
                )
            )
            if (!ReturnCode.isSuccess(concatSession.returnCode) || !finalLocal.exists()) {
                throw IllegalStateException("خطا در اتصال نهایی MP4: ${concatSession.failStackTrace ?: concatSession.output?.takeLast(250)}")
            }

            onProgress(99, "ذخیره در گالری (Movies/AutoReact)...", outName, segments.size, segments.size)
            val savedUri = saveMp4ToGallery(finalLocal, outName)
            val sizeMb = finalLocal.length() / 1048576.0

            onProgress(
                100,
                "✅ فایل MP4 آماده و در گالری ذخیره شد!",
                "$outName (${String.format(Locale.US, "%.1f MB", sizeMb)})",
                segments.size,
                segments.size
            )
            onLog("✅ ذخیره شد: Movies/AutoReact/$outName (${String.format(Locale.US, "%.1f MB", sizeMb)})")
            return savedUri to sizeMb
        } finally {
            FFmpegKitConfig.enableStatisticsCallback(null)
            jobDir.deleteRecursively()
        }
    }

    private fun renderSingleSegment(
        seg: CompiledSegment,
        segOut: File,
        overlayPng: File,
        sfxFile: File?,
        guestUri: Uri,
        talkUriOrPath: String?,
        listenUriOrPath: String?,
        lastGuestSnapFile: File?,
        settings: RenderSettings,
        W: Int, H: Int, fps: Int,
        vBitrate: String, aBitrate: String,
        onSegProgress: (Double) -> Unit
    ): String? {
        val encoders = if (settings.useHardwareEncoder) {
            listOf(
                listOf("-c:v", "h264_mediacodec", "-b:v", vBitrate),
                listOf("-c:v", "libx264", "-preset", "veryfast", "-b:v", vBitrate)
            )
        } else {
            listOf(listOf("-c:v", "libx264", "-preset", "veryfast", "-b:v", vBitrate))
        }

        val segDurMs = (seg.durationSec * 1000.0).coerceAtLeast(100.0)
        FFmpegKitConfig.enableStatisticsCallback { stats ->
            val frac = (stats.time / segDurMs).coerceIn(0.0, 0.99)
            onSegProgress(frac)
        }

        var finalErr = "FFmpeg failed"
        for ((attempt, vCodecArgs) in encoders.withIndex()) {
            if (cancelled) return "cancelled"
            val args = buildSegmentArgs(
                seg, segOut, overlayPng, sfxFile,
                guestUri, talkUriOrPath, listenUriOrPath, lastGuestSnapFile,
                settings, W, H, fps, vCodecArgs, aBitrate
            )
            val session = FFmpegKit.executeWithArguments(args)
            if (ReturnCode.isSuccess(session.returnCode) && segOut.exists() && segOut.length() > 1024) {
                onSegProgress(1.0)
                return null
            }
            val errLines = (session.output ?: "")
                .lines()
                .filter { it.isNotBlank() }
                .takeLast(6)
                .joinToString(" | ")
                .ifBlank { session.failStackTrace?.take(220) ?: "rc=${session.returnCode}" }
            finalErr = errLines.takeLast(320)
            if (attempt == 0 && encoders.size > 1) {
                onLog("⚠️ انکدر سخت‌افزاری پشتیبانی نشد، سوییچ خودکار به libx264...")
            } else {
                onLog("❌ FFmpeg error: $finalErr")
            }
        }
        return finalErr
    }

    private fun buildSegmentArgs(
        seg: CompiledSegment,
        segOut: File,
        overlayPng: File,
        sfxFile: File?,
        guestUri: Uri,
        talkUriOrPath: String?,
        listenUriOrPath: String?,
        lastGuestSnapFile: File?,
        settings: RenderSettings,
        W: Int, H: Int, fps: Int,
        vCodecArgs: List<String>, aBitrate: String
    ): Array<String> {
        val dur = fmtD(seg.durationSec)
        val args = mutableListOf("-y")
        val fc = StringBuilder()

        if (seg.kind == SegmentKind.TEASER || seg.kind == SegmentKind.SPLIT) {
            val gIn = resolveInputForFfmpeg(guestUri.toString())
            val (gBox, hBox) = OverlayGenerator.getLayoutBoxes(settings.layoutPreset, W, H)

            // 0: Guest video
            args.addAll(listOf("-ss", fmtD(seg.startSec), "-t", dur, "-i", gIn))
            // 1: Host Listen video (or dark solid fallback)
            val hasListen = !listenUriOrPath.isNullOrBlank()
            if (hasListen) {
                val lIn = resolveInputForFfmpeg(listenUriOrPath!!)
                args.addAll(listOf("-stream_loop", "-1", "-t", dur, "-i", lIn))
            } else {
                args.addAll(listOf("-f", "lavfi", "-t", dur, "-i", "color=c=0x0f172a:s=${hBox.w}x${hBox.h}:r=$fps"))
            }
            // 2: Overlay PNG
            args.addAll(listOf("-i", overlayPng.absolutePath))
            // 3 (optional): SFX WAV
            val hasSfx = sfxFile != null && sfxFile.exists()
            if (hasSfx) args.addAll(listOf("-i", sfxFile!!.absolutePath))

            val cropFilter = when (settings.expertCrop) {
                ExpertCrop.FULL -> ""
                ExpertCrop.LEFT -> "crop=iw*0.48:ih:0:0,"
                ExpertCrop.RIGHT -> "crop=iw*0.465:ih:iw*0.52:0,"
            }
            val bwFilter = if (seg.kind == SegmentKind.TEASER && settings.teaserBW) {
                ",hue=s=0,eq=contrast=1.2:brightness=-0.04"
            } else ""
            val hFlip = if (settings.mirrorHost) ",hflip" else ""

            fc.append("color=c=0x070b14:s=${W}x${H}:r=$fps:d=$dur[bg];")
            fc.append("[0:v]${cropFilter}scale=${gBox.w}:${gBox.h}:force_original_aspect_ratio=increase,crop=${gBox.w}:${gBox.h},fps=$fps${bwFilter},setsar=1[gv];")
            fc.append("[1:v]scale=${hBox.w}:${hBox.h}:force_original_aspect_ratio=increase,crop=${hBox.w}:${hBox.h},fps=$fps${hFlip}${bwFilter},setsar=1[hv];")
            fc.append("[bg][gv]overlay=${gBox.x}:${gBox.y}:eof_action=repeat[b1];")
            fc.append("[b1][hv]overlay=${hBox.x}:${hBox.y}:eof_action=repeat[b2];")
            fc.append("[b2][2:v]overlay=0:0:eof_action=repeat,format=yuv420p[vout];")

            val gVol = fmtD(settings.guestVolume.toDouble())
            val fadeOutSt = fmtD((seg.durationSec - 0.015).coerceAtLeast(0.0))
            if (hasSfx) {
                fc.append("[0:a]aresample=48000,aformat=channel_layouts=stereo,volume=$gVol,afade=t=in:d=0.015,afade=t=out:st=$fadeOutSt:d=0.015[ga];")
                fc.append("[3:a]aresample=48000,aformat=channel_layouts=stereo,volume=0.65[sa];")
                fc.append("[ga][sa]amix=inputs=2:duration=first:normalize=0[aout]")
            } else {
                fc.append("[0:a]aresample=48000,aformat=channel_layouts=stereo,volume=$gVol,afade=t=in:d=0.015,afade=t=out:st=$fadeOutSt:d=0.015[aout]")
            }

            args.addAll(listOf("-filter_complex", fc.toString(), "-map", "[vout]", "-map", "[aout]"))
        } else {
            // TALK MODE
            val hasTalk = !talkUriOrPath.isNullOrBlank()
            if (hasTalk) {
                val tIn = resolveInputForFfmpeg(talkUriOrPath!!)
                args.addAll(listOf("-stream_loop", "-1", "-t", dur, "-i", tIn))
            } else {
                args.addAll(listOf("-f", "lavfi", "-t", dur, "-i", "color=c=0x0f172a:s=${W}x${H}:r=$fps"))
            }
            val hasAudio = !seg.audioPath.isNullOrBlank() && File(seg.audioPath).exists()
            if (hasAudio) {
                args.addAll(listOf("-i", seg.audioPath!!))
            } else {
                args.addAll(listOf("-f", "lavfi", "-t", dur, "-i", "anullsrc=r=48000:cl=stereo"))
            }
            args.addAll(listOf("-i", overlayPng.absolutePath))

            var nextIdx = 3
            val pipIdx: Int? = if (settings.talkPip && lastGuestSnapFile != null && lastGuestSnapFile.exists()) {
                args.addAll(listOf("-i", lastGuestSnapFile.absolutePath))
                nextIdx++
            } else null

            val sfxIdx: Int? = if (sfxFile != null && sfxFile.exists()) {
                args.addAll(listOf("-i", sfxFile.absolutePath))
                nextIdx++
            } else null

            val hFlip = if (settings.mirrorHost) ",hflip" else ""
            fc.append("[0:v]scale=${W}:${H}:force_original_aspect_ratio=increase,crop=${W}:${H},fps=$fps${hFlip},setsar=1[tv];")
            if (pipIdx != null) {
                val pBox = OverlayGenerator.getTalkPipBox(W, H)
                fc.append("[$pipIdx:v]scale=${pBox.w}:${pBox.h}:force_original_aspect_ratio=increase,crop=${pBox.w}:${pBox.h},setsar=1[pip];")
                fc.append("[tv][pip]overlay=${pBox.x}:${pBox.y}:eof_action=repeat[tv2];")
                fc.append("[tv2][2:v]overlay=0:0:eof_action=repeat,format=yuv420p[vout];")
            } else {
                fc.append("[tv][2:v]overlay=0:0:eof_action=repeat,format=yuv420p[vout];")
            }

            val hVol = fmtD(settings.hostVolume.toDouble())
            val fadeOutSt = fmtD((seg.durationSec - 0.015).coerceAtLeast(0.0))
            if (sfxIdx != null) {
                fc.append("[1:a]atrim=0:$dur,asetpts=PTS-STARTPTS,aresample=48000,aformat=channel_layouts=stereo,volume=$hVol,afade=t=in:d=0.015,afade=t=out:st=$fadeOutSt:d=0.015[ta];")
                fc.append("[$sfxIdx:a]aresample=48000,aformat=channel_layouts=stereo,volume=0.65[sa];")
                fc.append("[ta][sa]amix=inputs=2:duration=first:normalize=0[aout]")
            } else {
                fc.append("[1:a]atrim=0:$dur,asetpts=PTS-STARTPTS,aresample=48000,aformat=channel_layouts=stereo,volume=$hVol,afade=t=in:d=0.015,afade=t=out:st=$fadeOutSt:d=0.015[aout]")
            }

            args.addAll(listOf("-filter_complex", fc.toString(), "-map", "[vout]", "-map", "[aout]"))
        }

        args.addAll(listOf("-t", dur))
        args.addAll(vCodecArgs)
        args.addAll(
            listOf(
                "-r", fps.toString(),
                "-g", (fps * 2).toString(),
                "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", aBitrate, "-ar", "48000", "-ac", "2",
                segOut.absolutePath
            )
        )
        return args.toTypedArray()
    }

    private fun buildRenderSegments(target: RenderTarget, maxTestSec: Double?): List<CompiledSegment> {
        if (maxTestSec == null) return target.segments
        val sample = mutableListOf<CompiledSegment>()
        target.segments.filter { it.kind == SegmentKind.TEASER }.take(2).forEach {
            sample.add(it.copy(durationSec = minOf(it.durationSec, 3.0)))
        }
        target.segments.firstOrNull { it.kind == SegmentKind.TALK }?.let {
            sample.add(it.copy(durationSec = minOf(it.durationSec, 3.0)))
        }
        target.segments.firstOrNull { it.kind == SegmentKind.SPLIT }?.let {
            sample.add(it.copy(durationSec = minOf(it.durationSec, 3.0)))
        }
        return if (sample.isNotEmpty()) sample else listOf(
            target.segments.first().copy(durationSec = minOf(target.segments.first().durationSec, maxTestSec))
        )
    }

    private fun saveMp4ToGallery(localFile: File, displayName: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/AutoReact")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("خطا در ایجاد فایل خروجی در گالری.")

        resolver.openOutputStream(uri)?.use { out ->
            FileInputStream(localFile).use { inp ->
                inp.copyTo(out, 64 * 1024)
            }
        } ?: throw IllegalStateException("خطا در نوشتن فایل MP4 در گالری.")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val doneValues = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, doneValues, null, null)
        }
        return uri
    }

    private fun fmtD(v: Double): String = String.format(Locale.US, "%.3f", v)
}
