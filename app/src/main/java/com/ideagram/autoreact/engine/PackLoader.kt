package com.ideagram.autoreact.engine

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.ideagram.autoreact.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

object PackLoader {

    fun getDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx) ?: "file"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    fun loadPackFromUri(context: Context, uri: Uri): LoadedPack {
        val fileName = getDisplayName(context, uri)
        val workDir = File(context.cacheDir, "active_pack")
        if (workDir.exists()) workDir.deleteRecursively()
        workDir.mkdirs()

        val header = ByteArray(4)
        context.contentResolver.openInputStream(uri)?.use { it.read(header) }
        val isZip = fileName.lowercase().endsWith(".zip") ||
                (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte())

        val extractedAudioFiles = mutableMapOf<String, File>() // relative lower -> file
        val audioByBaseName = mutableMapOf<String, File>()     // basename lower -> file
        var packJsonText: String? = null

        if (isZip) {
            val candidates = mutableListOf<Pair<String, File>>()
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    val buf = ByteArray(16 * 1024)
                    while (entry != null) {
                        val name = entry.name
                        if (!entry.isDirectory && !name.startsWith("__MACOSX/") && !name.contains("/._")) {
                            val cleanRel = name.replace("\\", "/").trimStart('/')
                            val outFile = File(workDir, cleanRel.replace("/", "_"))
                            FileOutputStream(outFile).use { fos ->
                                var read: Int
                                while (zis.read(buf).also { read = it } != -1) {
                                    fos.write(buf, 0, read)
                                }
                            }
                            val lower = cleanRel.lowercase()
                            if (lower.endsWith(".wav") || lower.endsWith(".mp3") ||
                                lower.endsWith(".m4a") || lower.endsWith(".ogg") ||
                                lower.endsWith(".aac") || lower.endsWith(".webm")
                            ) {
                                extractedAudioFiles[lower] = outFile
                                val base = lower.substringAfterLast('/').substringBeforeLast('.')
                                audioByBaseName[base] = outFile
                            } else if (lower.endsWith(".json") || lower.endsWith(".txt")) {
                                candidates.add(cleanRel to outFile)
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } ?: throw IllegalStateException("فایل ZIP قابل خواندن نیست.")

            val picked = candidates.firstOrNull { it.first.lowercase().endsWith("pack.json") }
                ?: candidates.firstOrNull { it.first.lowercase().contains("pack") }
                ?: candidates.firstOrNull { it.first.lowercase().endsWith(".json") }
                ?: candidates.firstOrNull {
                    val l = it.first.lowercase()
                    l.endsWith(".txt") && !l.contains("seo") && !l.contains("thumb")
                }
                ?: throw IllegalStateException("فایل pack.json داخل ZIP پیدا نشد.")

            packJsonText = picked.second.readText(Charsets.UTF_8)
        } else {
            packJsonText = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readText()
            } ?: throw IllegalStateException("فایل پک قابل خواندن نیست.")
        }

        val root = extractJsonObject(packJsonText)
        val speakerName = root.optString("speakerName").ifBlank {
            root.optString("guestName", "Guest Analyst")
        }
        val sourceCredit = root.optString("sourceCredit").ifBlank {
            root.optString("originalSource", "Original Broadcast")
        }
        val channelName = root.optString("channelName", "Realist Geopolitics Decoded")
        val previewBanner = root.optString("teaserPreviewBanner").ifBlank {
            root.optString("previewBanner", "BREAKING GEOPOLITICAL ANALYSIS")
        }
        val outputBase = root.optString("outputFilename").ifBlank {
            root.optString("slug", "reaction_video")
        }.replace(Regex("\\.mp4$", RegexOption.IGNORE_CASE), "")

        // Collect all unique talk entries
        val talkMap = linkedMapOf<String, TalkAudioEntry>()
        fun registerTalk(seg: JSONObject, fallbackIdx: Int) {
            val id = seg.optString("id").ifBlank { seg.optString("refId", "talk_${fallbackIdx + 1}") }
            if (talkMap.containsKey(id)) return
            val label = seg.optString("label").ifBlank { seg.optString("title", id.uppercase()) }
            val text = seg.optString("text").ifBlank { seg.optString("script", "") }
            val audioField = seg.optString("audioFile", "")

            var resolvedFile: File? = null
            if (audioField.isNotBlank()) {
                resolvedFile = extractedAudioFiles[audioField.lowercase()]
            }
            if (resolvedFile == null) {
                resolvedFile = audioByBaseName[id.lowercase()]
            }
            if (resolvedFile == null) {
                resolvedFile = extractedAudioFiles.entries.firstOrNull { (k, _) ->
                    val b = k.substringAfterLast('/').substringBeforeLast('.')
                    b == id.lowercase() || b.endsWith("_${id.lowercase()}")
                }?.value
            }

            // Fallback: inline base64 audio inside JSON/TXT pack
            val b64 = seg.optString("audioBase64").ifBlank { seg.optString("audioDataUrl", "") }
            if (resolvedFile == null && b64.isNotBlank()) {
                val pureB64 = if (b64.contains(",")) b64.substringAfter(",") else b64
                val ext = if (b64.contains("wav", ignoreCase = true)) "wav" else "mp3"
                val inlineFile = File(workDir, "inline_${id}.$ext")
                val bytes = Base64.decode(pureB64.replace(Regex("\\s+"), ""), Base64.DEFAULT)
                inlineFile.writeBytes(bytes)
                resolvedFile = inlineFile
            }

            val measuredDur = resolvedFile?.let { probeDurationSec(it.absolutePath) }
            val jsonDur = seg.optDouble("duration", -1.0)
            val estWords = text.trim().split(Regex("\\s+")).size
            val dur = when {
                measuredDur != null && measuredDur > 0.2 -> measuredDur
                jsonDur > 0.5 -> jsonDur
                else -> maxOf(4.0, estWords / 2.6)
            }

            talkMap[id] = TalkAudioEntry(
                id = id,
                label = label,
                text = text,
                audioPath = resolvedFile?.absolutePath,
                durationSec = dur
            )
        }

        val mainArr = root.optJSONArray("mainTimeline") ?: root.optJSONArray("timeline") ?: JSONArray()
        for (i in 0 until mainArr.length()) {
            val s = mainArr.optJSONObject(i) ?: continue
            if (s.optString("mode") == "talk" || s.optString("type") == "talk") {
                registerTalk(s, i)
            }
        }

        val clipsArr = root.optJSONArray("longClips") ?: root.optJSONArray("clips") ?: JSONArray()
        for (ci in 0 until clipsArr.length()) {
            val clip = clipsArr.optJSONObject(ci) ?: continue
            val segs = clip.optJSONArray("timeline") ?: clip.optJSONArray("segments") ?: JSONArray()
            for (si in 0 until segs.length()) {
                val s = segs.optJSONObject(si) ?: continue
                if (s.optString("mode") == "talk" || s.optString("type") == "talk") {
                    registerTalk(s, ci * 100 + si)
                }
            }
        }

        fun compileTimeline(
            rawTeaser: JSONArray?,
            rawTimeline: JSONArray,
            defaultBanner: String
        ): Pair<List<CompiledSegment>, Double> {
            val out = mutableListOf<CompiledSegment>()
            var cursor = 0.0

            if (rawTeaser != null) {
                for (i in 0 until rawTeaser.length()) {
                    val t = rawTeaser.optJSONObject(i) ?: continue
                    val st = TimeFormat.parseTimeVal(t.opt("start"))
                    val en = TimeFormat.parseTimeVal(t.opt("end"))
                    val dur = maxOf(0.5, en - st)
                    out.add(
                        CompiledSegment(
                            kind = SegmentKind.TEASER,
                            startSec = st,
                            endSec = en,
                            durationSec = dur,
                            timelineStartSec = cursor,
                            timelineEndSec = cursor + dur,
                            headline = t.optString("previewHeadline").ifBlank { t.optString("headline", "") },
                            banner = t.optString("previewBanner").ifBlank { defaultBanner },
                            label = "Teaser #${i + 1}"
                        )
                    )
                    cursor += dur
                }
            }

            for (i in 0 until rawTimeline.length()) {
                val seg = rawTimeline.optJSONObject(i) ?: continue
                val isTeaser = seg.optBoolean("isTeaser", false) ||
                        seg.optString("type") == "teaser" ||
                        seg.optString("mode") == "teaser"
                val isTalk = seg.optString("mode") == "talk" || seg.optString("type") == "talk"

                if (isTalk) {
                    val refId = seg.optString("refId").ifBlank { seg.optString("id", "talk_${i + 1}") }
                    val tObj = talkMap[refId]
                    val dur = maxOf(1.0, tObj?.durationSec ?: 6.0)
                    out.add(
                        CompiledSegment(
                            kind = SegmentKind.TALK,
                            durationSec = dur,
                            timelineStartSec = cursor,
                            timelineEndSec = cursor + dur,
                            refId = refId,
                            audioPath = tObj?.audioPath,
                            headline = seg.optString("headline").ifBlank {
                                seg.optString("label").ifBlank { tObj?.label ?: "Commentary" }
                            },
                            banner = defaultBanner,
                            label = tObj?.label ?: refId
                        )
                    )
                    cursor += dur
                } else {
                    val st = TimeFormat.parseTimeVal(seg.opt("start"))
                    val en = TimeFormat.parseTimeVal(seg.opt("end"))
                    val dur = maxOf(0.5, en - st)
                    val kind = if (isTeaser) SegmentKind.TEASER else SegmentKind.SPLIT
                    out.add(
                        CompiledSegment(
                            kind = kind,
                            startSec = st,
                            endSec = en,
                            durationSec = dur,
                            timelineStartSec = cursor,
                            timelineEndSec = cursor + dur,
                            headline = seg.optString("previewHeadline").ifBlank { seg.optString("headline", "") },
                            banner = seg.optString("previewBanner").ifBlank { defaultBanner },
                            label = seg.optString("label").ifBlank {
                                if (isTeaser) "Teaser" else "Split (${TimeFormat.formatSec(st)}-${TimeFormat.formatSec(en)})"
                            }
                        )
                    )
                    cursor += dur
                }
            }
            return out to cursor
        }

        val targets = mutableListOf<RenderTarget>()
        val (mainSegs, mainDur) = compileTimeline(root.optJSONArray("teaser"), mainArr, previewBanner)
        targets.add(
            RenderTarget(
                id = "main",
                title = "ویدیوی کامل (FULL) — $speakerName",
                outputFilename = "${outputBase}_FULL.mp4",
                previewBanner = previewBanner,
                segments = mainSegs,
                totalDurationSec = mainDur
            )
        )

        for (ci in 0 until clipsArr.length()) {
            val clip = clipsArr.optJSONObject(ci) ?: continue
            val cid = clip.optString("id", "clip_${ci + 1}")
            val cTitle = clip.optString("title", "Clip ${ci + 1}")
            val cBanner = clip.optString("previewBanner").ifBlank {
                clip.optString("teaserPreviewBanner").ifBlank { previewBanner }
            }
            val cOut = clip.optString("outputFilename", "${outputBase}_CLIP_${ci + 1}")
                .replace(Regex("\\.mp4$", RegexOption.IGNORE_CASE), "") + ".mp4"
            val cSegsRaw = clip.optJSONArray("timeline") ?: clip.optJSONArray("segments") ?: JSONArray()
            val (cSegs, cDur) = compileTimeline(clip.optJSONArray("teaser"), cSegsRaw, cBanner)
            targets.add(
                RenderTarget(
                    id = cid,
                    title = "کلیپ ${ci + 1} — $cTitle",
                    outputFilename = cOut,
                    previewBanner = cBanner,
                    segments = cSegs,
                    totalDurationSec = cDur
                )
            )
        }

        return LoadedPack(
            sourceFileName = fileName,
            speakerName = speakerName,
            sourceCredit = sourceCredit,
            channelName = channelName,
            previewBanner = previewBanner,
            outputBase = outputBase,
            talkEntries = talkMap.values.toList(),
            targets = targets
        )
    }

    private fun extractJsonObject(raw: String): JSONObject {
        val trimmed = raw.trim()
        runCatching { return JSONObject(trimmed) }
        val fence = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(trimmed)
        if (fence != null) {
            runCatching { return JSONObject(fence.groupValues[1].trim()) }
        }
        val first = trimmed.indexOf('{')
        val last = trimmed.lastIndexOf('}')
        if (first != -1 && last > first) {
            return JSONObject(trimmed.substring(first, last + 1))
        }
        throw IllegalArgumentException("ساختار JSON معتبر در فایل پک پیدا نشد.")
    }

    fun probeDurationSec(filePath: String): Double? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(filePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ms?.let { it / 1000.0 }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun probeUriDurationSec(context: Context, uri: Uri): Double? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ms?.let { it / 1000.0 }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
