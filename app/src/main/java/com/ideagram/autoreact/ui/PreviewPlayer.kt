package com.ideagram.autoreact.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ideagram.autoreact.engine.OverlayGenerator
import com.ideagram.autoreact.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(UnstableApi::class)
@Composable
fun LivePreviewStage(
    activeTarget: RenderTarget?,
    guestUri: Uri?,
    talkUriOrPath: String?,
    listenUriOrPath: String?,
    settings: RenderSettings,
    previewTimeSec: Double,
    onPreviewTimeChange: (Double) -> Unit,
    isPlaying: Boolean,
    onPlayingChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val totalDur = (activeTarget?.totalDurationSec ?: 0.0).coerceAtLeast(1.0)

    val currentSeg = remember(activeTarget, previewTimeSec) {
        activeTarget?.segments?.firstOrNull {
            previewTimeSec >= it.timelineStartSec && previewTimeSec <= it.timelineEndSec
        } ?: activeTarget?.segments?.lastOrNull()
            ?: CompiledSegment(kind = SegmentKind.SPLIT, durationSec = 10.0, timelineStartSec = 0.0, timelineEndSec = 10.0)
    }

    // Generate broadcast overlay PNG matching current segment & framing
    var overlayBmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(currentSeg, settings) {
        overlayBmp = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(context.cacheDir, "preview_ov.png")
                OverlayGenerator.generateSegmentOverlayPng(f, currentSeg, settings, 1280, 720)
                BitmapFactory.decodeFile(f.absolutePath)
            }.getOrNull()
        }
    }

    // Hardware ExoPlayers for Guest, Host, and Talk Audio
    val guestPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }
    val hostPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ALL
            volume = 0f
        }
    }
    val talkAudioPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { guestPlayer.release() }
            runCatching { hostPlayer.release() }
            runCatching { talkAudioPlayer.release() }
        }
    }

    // Load Guest media
    LaunchedEffect(guestUri) {
        if (guestUri != null) {
            guestPlayer.setMediaItem(MediaItem.fromUri(guestUri))
            guestPlayer.prepare()
        }
    }

    // Load Host media (switches between Listen and Talk video)
    val desiredHostPath = if (currentSeg.kind == SegmentKind.TALK) talkUriOrPath else listenUriOrPath
    LaunchedEffect(desiredHostPath) {
        if (!desiredHostPath.isNullOrBlank()) {
            val uri = if (desiredHostPath.startsWith("content://")) Uri.parse(desiredHostPath) else Uri.fromFile(File(desiredHostPath))
            hostPlayer.setMediaItem(MediaItem.fromUri(uri))
            hostPlayer.prepare()
        }
    }

    // Load Talk audio when in TALK segment
    LaunchedEffect(currentSeg.audioPath, currentSeg.kind) {
        if (currentSeg.kind == SegmentKind.TALK && !currentSeg.audioPath.isNullOrBlank() && File(currentSeg.audioPath).exists()) {
            talkAudioPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(currentSeg.audioPath))))
            talkAudioPlayer.prepare()
        } else {
            talkAudioPlayer.stop()
        }
    }

    // Sync play/pause, volume, and seek positions
    LaunchedEffect(isPlaying, currentSeg.timelineStartSec, currentSeg.kind, settings.guestVolume, settings.hostVolume) {
        val localT = (previewTimeSec - currentSeg.timelineStartSec).coerceAtLeast(0.0)
        if (currentSeg.kind == SegmentKind.TALK) {
            guestPlayer.playWhenReady = false
            guestPlayer.volume = 0f
            hostPlayer.playWhenReady = isPlaying
            talkAudioPlayer.volume = settings.hostVolume.coerceIn(0f, 1f)
            if (isPlaying) {
                talkAudioPlayer.seekTo((localT * 1000).toLong())
                talkAudioPlayer.playWhenReady = true
            } else {
                talkAudioPlayer.playWhenReady = false
            }
        } else {
            talkAudioPlayer.playWhenReady = false
            guestPlayer.volume = settings.guestVolume.coerceIn(0f, 1f)
            val targetMs = ((currentSeg.startSec + localT) * 1000).toLong()
            if (kotlin.math.abs(guestPlayer.currentPosition - targetMs) > 650) {
                guestPlayer.seekTo(targetMs)
            }
            guestPlayer.playWhenReady = isPlaying
            hostPlayer.playWhenReady = isPlaying
        }
    }

    // Advance timeline clock while playing
    LaunchedEffect(isPlaying, totalDur) {
        if (isPlaying) {
            var lastTick = System.currentTimeMillis()
            while (isPlaying) {
                delay(100)
                val now = System.currentTimeMillis()
                val dt = (now - lastTick) / 1000.0
                lastTick = now
                val next = previewTimeSec + dt
                if (next >= totalDur) {
                    onPlayingChange(false)
                    onPreviewTimeChange(0.0)
                    break
                } else {
                    onPreviewTimeChange(next)
                }
            }
        }
    }

    // Seek when user scrubs while paused
    fun seekAllTo(newTime: Double) {
        onPreviewTimeChange(newTime)
        val seg = activeTarget?.segments?.firstOrNull {
            newTime >= it.timelineStartSec && newTime <= it.timelineEndSec
        } ?: return
        val localT = (newTime - seg.timelineStartSec).coerceAtLeast(0.0)
        if (seg.kind == SegmentKind.TALK) {
            talkAudioPlayer.seekTo((localT * 1000).toLong())
        } else {
            guestPlayer.seekTo(((seg.startSec + localT) * 1000).toLong())
        }
    }

    Surface(
        color = Color(0xFF0F172A),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF334155)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            // 16:9 Live Preview Stage
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF070B14))
            ) {
                val stageW = maxWidth
                val stageH = maxHeight
                val (gBox, hBox) = OverlayGenerator.getLayoutBoxes(settings.layoutPreset, 1280, 720)
                val isTalk = currentSeg.kind == SegmentKind.TALK

                if (isTalk) {
                    // Full-screen Host Talk video
                    if (!talkUriOrPath.isNullOrBlank()) {
                        ExoSurfaceBox(
                            player = hostPlayer,
                            mirror = settings.mirrorHost,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        EmptyVideoPlaceholder("ویدیوی صحبت شما انتخاب نشده", Modifier.fillMaxSize())
                    }
                    if (settings.talkPip && guestUri != null) {
                        val pBox = OverlayGenerator.getTalkPipBox(1280, 720)
                        ExoSurfaceBox(
                            player = guestPlayer,
                            mirror = false,
                            modifier = Modifier
                                .offset(x = stageW * (pBox.x / 1280f), y = stageH * (pBox.y / 720f))
                                .size(width = stageW * (pBox.w / 1280f), height = stageH * (pBox.h / 720f))
                        )
                    }
                } else {
                    // Guest Frame
                    val gMod = Modifier
                        .offset(x = stageW * (gBox.x / 1280f), y = stageH * (gBox.y / 720f))
                        .size(width = stageW * (gBox.w / 1280f), height = stageH * (gBox.h / 720f))
                    if (guestUri != null) {
                        ExoSurfaceBox(
                            player = guestPlayer,
                            mirror = false,
                            crop = settings.expertCrop,
                            modifier = gMod
                        )
                    } else {
                        EmptyVideoPlaceholder("ویدیوی کارشناس انتخاب نشده", gMod)
                    }

                    // Host Listen Frame
                    val hMod = Modifier
                        .offset(x = stageW * (hBox.x / 1280f), y = stageH * (hBox.y / 720f))
                        .size(width = stageW * (hBox.w / 1280f), height = stageH * (hBox.h / 720f))
                    if (!listenUriOrPath.isNullOrBlank()) {
                        ExoSurfaceBox(
                            player = hostPlayer,
                            mirror = settings.mirrorHost,
                            modifier = hMod
                        )
                    } else {
                        EmptyVideoPlaceholder("ویدیوی گوش دادن شما", hMod)
                    }
                }

                // Exact Broadcast Overlay PNG on top
                overlayBmp?.let { bmp ->
                    val bwFilter = if (currentSeg.kind == SegmentKind.TEASER && settings.teaserBW) {
                        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.25f) })
                    } else null
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        colorFilter = bwFilter,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // Play/Pause + Timeline Scrubber
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = { onPlayingChange(!isPlaying) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(9.dp)
                ) {
                    Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isPlaying) "مکث" else "پخش", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Text(TimeFormat.formatSec(previewTimeSec), fontSize = 11.sp, color = Color(0xFFF1F5F9))
                Slider(
                    value = previewTimeSec.toFloat().coerceIn(0f, totalDur.toFloat()),
                    onValueChange = { seekAllTo(it.toDouble()) },
                    valueRange = 0f..totalDur.toFloat(),
                    modifier = Modifier.weight(1f)
                )
                Text(TimeFormat.formatSec(totalDur), fontSize = 11.sp, color = Color(0xFF94A3B8))
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ExoSurfaceBox(
    player: ExoPlayer,
    mirror: Boolean,
    crop: ExpertCrop = ExpertCrop.FULL,
    modifier: Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    this.player = player
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = (if (mirror) -1f else 1f) * (if (crop != ExpertCrop.FULL) 2.0f else 1f)
                    scaleY = if (crop != ExpertCrop.FULL) 1.0f else 1f
                    translationX = when (crop) {
                        ExpertCrop.LEFT -> size.width * 0.5f
                        ExpertCrop.RIGHT -> -size.width * 0.5f
                        ExpertCrop.FULL -> 0f
                    }
                }
        )
    }
}

@Composable
private fun EmptyVideoPlaceholder(label: String, modifier: Modifier) {
    Box(
        modifier = modifier.background(Color(0xFF0F172A)),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 10.sp, color = Color(0xFF64748B))
    }
}
