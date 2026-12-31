package com.ideagram.autoreact

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ideagram.autoreact.engine.OutfitStore
import com.ideagram.autoreact.engine.PackLoader
import com.ideagram.autoreact.model.*
import com.ideagram.autoreact.service.RenderForegroundService
import com.ideagram.autoreact.ui.LivePreviewStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val BgDark = Color(0xFF070B14)
private val CardDark = Color(0xFF0F172A)
private val ElevDark = Color(0xFF162036)
private val BorderDark = Color(0xFF1E293B)
private val Gold = Color(0xFFEAB308)
private val Blue = Color(0xFF3B82F6)
private val Green = Color(0xFF10B981)
private val Red = Color(0xFFEF4444)
private val TxtMain = Color(0xFFF1F5F9)
private val TxtMuted = Color(0xFF94A3B8)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101) }
        }
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Gold,
                        secondary = Blue,
                        background = BgDark,
                        surface = CardDark,
                        onBackground = TxtMain,
                        onSurface = TxtMain
                    )
                ) {
                    AutoReactApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoReactApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var loadedPack by remember { mutableStateOf<LoadedPack?>(null) }
    var selectedTargetId by remember { mutableStateOf("main") }

    var guestUri by remember { mutableStateOf<Uri?>(null) }
    var guestInfo by remember { mutableStateOf("ویدیوی کامل مصاحبه کارشناس را انتخاب کنید") }

    var talkUriOrPath by remember { mutableStateOf<String?>(null) }
    var talkInfo by remember { mutableStateOf("ویدیوی صحبت شما (حین تحلیل لوپ می‌شود)") }

    var listenUriOrPath by remember { mutableStateOf<String?>(null) }
    var listenInfo by remember { mutableStateOf("ویدیوی گوش دادن شما (کنار کارشناس)") }

    var outfits by remember { mutableStateOf(OutfitStore.listOutfits(context)) }
    var activeOutfitId by remember { mutableStateOf<String?>(null) }
    var showOutfitDialog by remember { mutableStateOf(false) }
    var newOutfitName by remember { mutableStateOf("") }

    var settings by remember { mutableStateOf(RenderSettings()) }
    var loadingPack by remember { mutableStateOf(false) }

    var previewTimeSec by remember { mutableDoubleStateOf(0.0) }
    var previewPlaying by remember { mutableStateOf(false) }

    val renderState by RenderForegroundService.progress.collectAsState()

    val pickPack = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loadingPack = true
            scope.launch {
                try {
                    val pack = withContext(Dispatchers.IO) { PackLoader.loadPackFromUri(context, uri) }
                    loadedPack = pack
                    selectedTargetId = pack.targets.firstOrNull()?.id ?: "main"
                    previewTimeSec = 0.0
                    previewPlaying = false
                    settings = settings.copy(
                        speakerNameOverride = pack.speakerName,
                        sourceCreditOverride = pack.sourceCredit,
                        channelNameOverride = pack.channelName
                    )
                    Toast.makeText(context, "✅ پک با ${pack.readyAudioCount}/${pack.talkEntries.size} صوت لود شد", Toast.LENGTH_SHORT).show()
                } catch (e: Throwable) {
                    Toast.makeText(context, "خطا در پک: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    loadingPack = false
                }
            }
        }
    }

    val pickGuest = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            guestUri = uri
            val name = PackLoader.getDisplayName(context, uri)
            val dur = PackLoader.probeUriDurationSec(context, uri)
            guestInfo = "✅ $name" + (dur?.let { " (${TimeFormat.formatSec(it)})" } ?: "")
        }
    }

    val pickTalk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            talkUriOrPath = uri.toString()
            activeOutfitId = null
            talkInfo = "✅ ${PackLoader.getDisplayName(context, uri)}"
        }
    }

    val pickListen = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            listenUriOrPath = uri.toString()
            activeOutfitId = null
            listenInfo = "✅ ${PackLoader.getDisplayName(context, uri)}"
        }
    }

    val activeTarget = loadedPack?.targets?.firstOrNull { it.id == selectedTargetId } ?: loadedPack?.targets?.firstOrNull()

    // Pause live preview whenever leaving Tab 1 or starting render
    LaunchedEffect(selectedTab, renderState.isRunning) {
        if (selectedTab != 1 || renderState.isRunning) {
            previewPlaying = false
        }
    }

    Scaffold(
        containerColor = BgDark,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0B1224)),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(Gold, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("AR", color = BgDark, fontWeight = FontWeight.Black, fontSize = 14.sp)
                        }
                        Column {
                            Text("AutoReact Studio v1.1", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = TxtMain)
                            Text("Native FFmpeg • Live Preview", fontSize = 10.sp, color = Gold)
                        }
                    }
                },
                actions = {
                    val readyBadge = loadedPack != null && guestUri != null
                    Surface(
                        color = if (readyBadge) Green.copy(alpha = 0.16f) else Gold.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, if (readyBadge) Green else Gold)
                    ) {
                        Text(
                            text = if (readyBadge) "آماده رندر" else "در انتظار فایل",
                            color = if (readyBadge) Green else Gold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0B1224)) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                    label = { Text("ورودی‌ها", fontWeight = FontWeight.Bold) }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.PlayCircle, contentDescription = null) },
                    label = { Text("پخش و کادر", fontWeight = FontWeight.Bold) }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Movie, contentDescription = null) },
                    label = { Text("رندر MP4", fontWeight = FontWeight.Bold) }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp)
        ) {
            when (selectedTab) {
                0 -> InputsTab(
                    loadedPack = loadedPack,
                    loadingPack = loadingPack,
                    guestUri = guestUri,
                    guestInfo = guestInfo,
                    talkUriOrPath = talkUriOrPath,
                    talkInfo = talkInfo,
                    listenUriOrPath = listenUriOrPath,
                    listenInfo = listenInfo,
                    outfits = outfits,
                    activeOutfitId = activeOutfitId,
                    settings = settings,
                    onPickPack = { pickPack.launch(arrayOf("application/zip", "application/json", "text/plain", "*/*")) },
                    onPickGuest = { pickGuest.launch(arrayOf("video/*")) },
                    onPickTalk = { pickTalk.launch(arrayOf("video/*")) },
                    onPickListen = { pickListen.launch(arrayOf("video/*")) },
                    onOpenSaveOutfit = {
                        if (talkUriOrPath?.startsWith("content://") == true && listenUriOrPath?.startsWith("content://") == true) {
                            newOutfitName = "ست ${outfits.size + 1}"
                            showOutfitDialog = true
                        } else {
                            Toast.makeText(context, "ابتدا ویدیوی صحبت و گوش دادن را انتخاب کنید", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onSelectOutfit = { o ->
                        activeOutfitId = o.id
                        talkUriOrPath = o.talkFilePath
                        listenUriOrPath = o.listenFilePath
                        talkInfo = "✅ ست «${o.name}» (صحبت)"
                        listenInfo = "✅ ست «${o.name}» (گوش دادن)"
                    },
                    onDeleteOutfit = { o ->
                        OutfitStore.deleteOutfit(context, o.id)
                        outfits = OutfitStore.listOutfits(context)
                        if (activeOutfitId == o.id) activeOutfitId = null
                    },
                    onUpdateSettings = { settings = it },
                    onGoPreview = { selectedTab = 1 },
                    onGoRender = { selectedTab = 2 }
                )

                1 -> FramingAndPreviewTab(
                    loadedPack = loadedPack,
                    activeTarget = activeTarget,
                    guestUri = guestUri,
                    talkUriOrPath = talkUriOrPath,
                    listenUriOrPath = listenUriOrPath,
                    settings = settings,
                    previewTimeSec = previewTimeSec,
                    onPreviewTimeChange = { previewTimeSec = it },
                    previewPlaying = previewPlaying,
                    onPlayingChange = { previewPlaying = it },
                    onSelectTarget = {
                        selectedTargetId = it
                        previewTimeSec = 0.0
                        previewPlaying = false
                    },
                    onUpdateSettings = { settings = it }
                )

                2 -> RenderTab(
                    loadedPack = loadedPack,
                    activeTarget = activeTarget,
                    guestUri = guestUri,
                    settings = settings,
                    renderState = renderState,
                    onUpdateSettings = { settings = it },
                    onStartRender = { targets, testSec ->
                        previewPlaying = false
                        if (guestUri == null || targets.isEmpty()) {
                            Toast.makeText(context, "ابتدا پک ZIP و ویدیوی کارشناس را انتخاب کنید", Toast.LENGTH_SHORT).show()
                        } else {
                            try {
                                RenderForegroundService.startRender(
                                    context,
                                    RenderJobRequest(
                                        targets = targets,
                                        guestUri = guestUri!!,
                                        talkUriOrPath = talkUriOrPath,
                                        listenUriOrPath = listenUriOrPath,
                                        settings = settings,
                                        maxTestSec = testSec
                                    )
                                )
                            } catch (t: Throwable) {
                                Toast.makeText(context, "خطای شروع رندر: ${t.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onCancelRender = { RenderForegroundService.cancelRender(context) },
                    onCopyLog = {
                        val full = buildString {
                            if (renderState.errorMessage != null) appendLine("ERROR: ${renderState.errorMessage}")
                            renderState.logs.forEach { appendLine(it) }
                        }
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("AutoReactLog", full))
                        Toast.makeText(context, "گزارش خطا کپی شد", Toast.LENGTH_SHORT).show()
                    },
                    onShareOutput = { uri ->
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "اشتراک‌گذاری ویدیو"))
                    },
                    onPlayOutput = { uri ->
                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "video/mp4")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { context.startActivity(viewIntent) }
                    }
                )
            }
        }
    }

    if (showOutfitDialog) {
        AlertDialog(
            onDismissRequest = { showOutfitDialog = false },
            containerColor = CardDark,
            title = { Text("ذخیره ست ویدیوی خودتان", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newOutfitName,
                    onValueChange = { newOutfitName = it },
                    label = { Text("نام ست (مثلاً: ست مشکی)") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    val tUri = Uri.parse(talkUriOrPath!!)
                    val lUri = Uri.parse(listenUriOrPath!!)
                    showOutfitDialog = false
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.IO) {
                                OutfitStore.saveOutfit(context, newOutfitName, tUri, lUri)
                            }
                            outfits = OutfitStore.listOutfits(context)
                            activeOutfitId = saved.id
                            talkUriOrPath = saved.talkFilePath
                            listenUriOrPath = saved.listenFilePath
                            Toast.makeText(context, "✅ ست «${saved.name}» ذخیره شد", Toast.LENGTH_SHORT).show()
                        } catch (e: Throwable) {
                            Toast.makeText(context, "خطا: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Text("ذخیره", color = BgDark, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showOutfitDialog = false }) { Text("انصراف", color = TxtMuted) }
            }
        )
    }
}

@Composable
private fun InputsTab(
    loadedPack: LoadedPack?,
    loadingPack: Boolean,
    guestUri: Uri?,
    guestInfo: String,
    talkUriOrPath: String?,
    talkInfo: String,
    listenUriOrPath: String?,
    listenInfo: String,
    outfits: List<SavedOutfit>,
    activeOutfitId: String?,
    settings: RenderSettings,
    onPickPack: () -> Unit,
    onPickGuest: () -> Unit,
    onPickTalk: () -> Unit,
    onPickListen: () -> Unit,
    onOpenSaveOutfit: () -> Unit,
    onSelectOutfit: (SavedOutfit) -> Unit,
    onDeleteOutfit: (SavedOutfit) -> Unit,
    onUpdateSettings: (RenderSettings) -> Unit,
    onGoPreview: () -> Unit,
    onGoRender: () -> Unit
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)
    ) {
        item {
            SectionCard("۱. فایل پک آماده (.zip / .txt)") {
                UploadTile(
                    title = if (loadingPack) "در حال باز کردن پک ZIP..." else "انتخاب فایل پک (ZIP شامل صداها و تایم‌لاین)",
                    subtitle = loadedPack?.let {
                        "✅ ${it.sourceFileName} — ${it.readyAudioCount}/${it.talkEntries.size} صوت آماده"
                    } ?: "فایل .zip یا .json را انتخاب کنید",
                    loaded = loadedPack != null,
                    onClick = onPickPack
                )
                if (loadedPack != null) {
                    Spacer(Modifier.height(8.dp))
                    Surface(color = Green.copy(alpha = 0.12f), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "کارشناس: ${loadedPack.speakerName} | ${loadedPack.readyAudioCount}/${loadedPack.talkEntries.size} صوت | ${loadedPack.targets.size} خروجی",
                            color = Color(0xFFA7F3D0),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        item {
            SectionCard("۲. انتخاب ویدیوها") {
                UploadTile("ویدیوی اصلی کارشناس (Source)", guestInfo, guestUri != null, onPickGuest)
                Spacer(Modifier.height(8.dp))
                UploadTile("ویدیوی حرف زدن شما (Talk)", talkInfo, !talkUriOrPath.isNullOrBlank(), onPickTalk)
                Spacer(Modifier.height(8.dp))
                UploadTile("ویدیوی گوش دادن شما (Listen)", listenInfo, !listenUriOrPath.isNullOrBlank(), onPickListen)
            }
        }

        if (loadedPack != null && guestUri != null) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onGoPreview,
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("▶️ پیش‌نمایش و کادر", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp) }
                    Button(
                        onClick = onGoRender,
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = BgDark),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("🎬 برو به رندر ←", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp) }
                }
            }
        }

        item {
            SectionCard("👔 ست‌های ویدیوی ذخیره‌شده شما") {
                Button(
                    onClick = onOpenSaveOutfit,
                    colors = ButtonDefaults.buttonColors(containerColor = ElevDark, contentColor = Gold),
                    border = BorderStroke(1.dp, Gold.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("💾 ذخیره ویدیوهای Talk و Listen فعلی به‌عنوان ست")
                }
                if (outfits.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    outfits.forEach { o ->
                        val isAct = o.id == activeOutfitId
                        Surface(
                            color = ElevDark,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, if (isAct) Gold else BorderDark),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(o.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("${String.format(Locale.US, "%.1f MB", o.totalSizeMb)}", fontSize = 11.sp, color = TxtMuted)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(
                                        onClick = { onSelectOutfit(o) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isAct) Gold else Blue,
                                            contentColor = if (isAct) BgDark else Color.White
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) { Text(if (isAct) "فعال" else "انتخاب", fontSize = 12.sp) }
                                    IconButton(onClick = { onDeleteOutfit(o) }) {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = Red)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            SectionCard("🛡️ نام کانال و منبع روی کادر") {
                OutlinedTextField(
                    value = settings.speakerNameOverride,
                    onValueChange = { onUpdateSettings(settings.copy(speakerNameOverride = it)) },
                    label = { Text("نام کارشناس") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = settings.sourceCreditOverride,
                    onValueChange = { onUpdateSettings(settings.copy(sourceCreditOverride = it)) },
                    label = { Text("منبع اصلی") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = settings.channelNameOverride,
                    onValueChange = { onUpdateSettings(settings.copy(channelNameOverride = it)) },
                    label = { Text("نام کانال شما") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun FramingAndPreviewTab(
    loadedPack: LoadedPack?,
    activeTarget: RenderTarget?,
    guestUri: Uri?,
    talkUriOrPath: String?,
    listenUriOrPath: String?,
    settings: RenderSettings,
    previewTimeSec: Double,
    onPreviewTimeChange: (Double) -> Unit,
    previewPlaying: Boolean,
    onPlayingChange: (Boolean) -> Unit,
    onSelectTarget: (String) -> Unit,
    onUpdateSettings: (RenderSettings) -> Unit
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)
    ) {
        item {
            LivePreviewStage(
                activeTarget = activeTarget,
                guestUri = guestUri,
                talkUriOrPath = talkUriOrPath,
                listenUriOrPath = listenUriOrPath,
                settings = settings,
                previewTimeSec = previewTimeSec,
                onPreviewTimeChange = onPreviewTimeChange,
                isPlaying = previewPlaying,
                onPlayingChange = onPlayingChange
            )
        }

        if (loadedPack != null && loadedPack.targets.isNotEmpty()) {
            item {
                SectionCard("🎯 انتخاب خروجی فعال") {
                    loadedPack.targets.forEach { t ->
                        val sel = t.id == activeTarget?.id
                        Surface(
                            color = if (sel) Gold.copy(alpha = 0.14f) else ElevDark,
                            border = BorderStroke(1.dp, if (sel) Gold else BorderDark),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clickable { onSelectTarget(t.id) }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(t.title, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(TimeFormat.formatSec(t.totalDurationSec), fontSize = 11.5.sp, color = Gold)
                            }
                        }
                    }
                }
            }
        }

        item {
            SectionCard("✂️ کراپ کارشناس (مصاحبه‌های دونفره)") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ExpertCrop.entries.forEach { crop ->
                        val act = settings.expertCrop == crop
                        OutlinedButton(
                            onClick = { onUpdateSettings(settings.copy(expertCrop = crop)) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (act) Gold.copy(alpha = 0.16f) else ElevDark,
                                contentColor = if (act) Gold else TxtMain
                            ),
                            border = BorderStroke(1.dp, if (act) Gold else BorderDark),
                            contentPadding = PaddingValues(4.dp)
                        ) { Text(crop.labelFa, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }

        item {
            SectionCard("📐 چیدمان قاب‌ها") {
                LayoutPreset.entries.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        pair.forEach { pre ->
                            val act = settings.layoutPreset == pre
                            OutlinedButton(
                                onClick = { onUpdateSettings(settings.copy(layoutPreset = pre)) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (act) Gold.copy(alpha = 0.16f) else ElevDark,
                                    contentColor = if (act) Gold else TxtMain
                                ),
                                border = BorderStroke(1.dp, if (act) Gold else BorderDark),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                            ) { Text(pre.labelFa, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
                        }
                    }
                }
            }
        }

        item {
            SectionCard("🎛️ تنظیمات صدا و افکت") {
                SwitchRow("قرینه کردن دوربین شما (Mirror)", settings.mirrorHost) {
                    onUpdateSettings(settings.copy(mirrorHost = it))
                }
                SwitchRow("تیزر سیاه‌وسفید سینمایی (B&W Noir)", settings.teaserBW) {
                    onUpdateSettings(settings.copy(teaserBW = it))
                }
                SwitchRow("پنجره کوچک کارشناس حین صحبت شما (PiP)", settings.talkPip) {
                    onUpdateSettings(settings.copy(talkPip = it))
                }

                Spacer(Modifier.height(6.dp))
                Text("صدای کارشناس: ${(settings.guestVolume * 100).toInt()}%", fontSize = 12.sp, color = TxtMuted)
                Slider(value = settings.guestVolume, onValueChange = { onUpdateSettings(settings.copy(guestVolume = it)) }, valueRange = 0.2f..1.5f)

                Text("صدای تحلیل شما: ${(settings.hostVolume * 100).toInt()}%", fontSize = 12.sp, color = TxtMuted)
                Slider(value = settings.hostVolume, onValueChange = { onUpdateSettings(settings.copy(hostVolume = it)) }, valueRange = 0.2f..1.8f)

                Text("صدای کات تیزر:", fontSize = 12.sp, color = TxtMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    listOf(SfxType.BOOM_WHIP, SfxType.WHOOSH_WIPE, SfxType.NONE).forEach { sfx ->
                        val act = settings.sfxTeaser == sfx
                        OutlinedButton(
                            onClick = { onUpdateSettings(settings.copy(sfxTeaser = sfx)) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (act) Gold.copy(alpha = 0.16f) else ElevDark,
                                contentColor = if (act) Gold else TxtMain
                            ),
                            border = BorderStroke(1.dp, if (act) Gold else BorderDark),
                            contentPadding = PaddingValues(4.dp)
                        ) { Text(sfx.labelFa, fontSize = 11.sp) }
                    }
                }
            }
        }

        if (activeTarget != null) {
            item {
                SectionCard("📑 بخش‌های تایم‌لاین (برای پرش لمس کنید — ${activeTarget.segments.size} بخش)") {
                    activeTarget.segments.take(50).forEach { seg ->
                        val tagColor = when (seg.kind) {
                            SegmentKind.TEASER -> Red
                            SegmentKind.TALK -> Gold
                            SegmentKind.SPLIT -> Blue
                        }
                        val isCur = previewTimeSec >= seg.timelineStartSec && previewTimeSec <= seg.timelineEndSec
                        Surface(
                            color = if (isCur) Gold.copy(alpha = 0.14f) else Color.Transparent,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPreviewTimeChange(seg.timelineStartSec + 0.05) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                    Surface(color = tagColor.copy(alpha = 0.18f), shape = RoundedCornerShape(6.dp)) {
                                        Text(seg.kind.name, color = tagColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                    }
                                    Text(seg.label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(TimeFormat.formatSec(seg.timelineStartSec), fontSize = 11.sp, color = TxtMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderTab(
    loadedPack: LoadedPack?,
    activeTarget: RenderTarget?,
    guestUri: Uri?,
    settings: RenderSettings,
    renderState: RenderProgressState,
    onUpdateSettings: (RenderSettings) -> Unit,
    onStartRender: (List<RenderTarget>, Double?) -> Unit,
    onCancelRender: () -> Unit,
    onCopyLog: () -> Unit,
    onShareOutput: (Uri) -> Unit,
    onPlayOutput: (Uri) -> Unit
) {
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)
    ) {
        item {
            SectionCard("⚡ تنظیمات خروجی MP4 نیتیو") {
                QualityPreset.entries.forEach { q ->
                    val act = settings.quality == q
                    Surface(
                        color = if (act) Gold.copy(alpha = 0.14f) else ElevDark,
                        border = BorderStroke(1.dp, if (act) Gold else BorderDark),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable {
                            onUpdateSettings(settings.copy(quality = q))
                        }
                    ) {
                        Text(q.labelFa, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = if (act) Gold else TxtMain, modifier = Modifier.padding(11.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                SwitchRow("شتاب‌دهنده سخت‌افزاری (MediaCodec + Fallback خودکار)", settings.useHardwareEncoder) {
                    onUpdateSettings(settings.copy(useHardwareEncoder = it))
                }
            }
        }

        item {
            SectionCard("🎬 کنترل رندر (قابل اجرا در پس‌زمینه)") {
                if (renderState.errorMessage != null) {
                    Surface(color = Red.copy(alpha = 0.15f), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("❌ ${renderState.errorMessage}", color = Color(0xFFFECACA), fontSize = 12.sp)
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(onClick = onCopyLog, border = BorderStroke(1.dp, Red)) {
                                Text("📋 کپی گزارش خطا", color = Color(0xFFFECACA), fontSize = 11.5.sp)
                            }
                        }
                    }
                }

                Button(
                    onClick = { activeTarget?.let { onStartRender(listOf(it), null) } },
                    enabled = !renderState.isRunning && loadedPack != null && guestUri != null,
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = BgDark),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("🎬 رندر خروجی فعال (${activeTarget?.title?.take(22) ?: "انتخاب نشده"})", fontWeight = FontWeight.ExtraBold)
                }

                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { activeTarget?.let { onStartRender(listOf(it), 12.0) } },
                        enabled = !renderState.isRunning && loadedPack != null && guestUri != null,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, BorderDark)
                    ) { Text("🧪 تست ۱۲ ثانیه‌ای", color = TxtMain, fontSize = 12.sp) }

                    Button(
                        onClick = { loadedPack?.targets?.let { onStartRender(it, null) } },
                        enabled = !renderState.isRunning && loadedPack != null && guestUri != null,
                        colors = ButtonDefaults.buttonColors(containerColor = Blue),
                        modifier = Modifier.weight(1f)
                    ) { Text("🚀 همه کلیپ‌ها (${loadedPack?.targets?.size ?: 0})", fontSize = 12.sp) }
                }

                if (renderState.isRunning) {
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onCancelRender,
                        colors = ButtonDefaults.buttonColors(containerColor = Red),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("⛔ لغو رندر", fontWeight = FontWeight.Bold) }
                }

                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(renderState.statusText, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("${renderState.progressPct}%", fontSize = 12.sp, color = Gold, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { renderState.progressPct / 100f },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    color = Gold,
                    trackColor = ElevDark
                )
                if (renderState.detailText.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(renderState.detailText, fontSize = 11.sp, color = TxtMuted)
                }
            }
        }

        if (renderState.lastOutputUri != null) {
            item {
                SectionCard("✅ فایل خروجی در گالری آماده است") {
                    Text(
                        "Movies/AutoReact/${renderState.lastOutputName ?: "output.mp4"} (${String.format(Locale.US, "%.1f MB", renderState.lastOutputSizeMb)})",
                        fontSize = 12.sp,
                        color = Color(0xFFA7F3D0)
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { onPlayOutput(renderState.lastOutputUri) },
                            colors = ButtonDefaults.buttonColors(containerColor = Green),
                            modifier = Modifier.weight(1f)
                        ) { Text("▶️ پخش ویدیو", fontWeight = FontWeight.Bold) }
                        Button(
                            onClick = { onShareOutput(renderState.lastOutputUri) },
                            colors = ButtonDefaults.buttonColors(containerColor = Blue),
                            modifier = Modifier.weight(1f)
                        ) { Text("📤 اشتراک‌گذاری", fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }

        if (renderState.logs.isNotEmpty()) {
            item {
                SectionCard("🖥️ گزارش فنی موتور FFmpeg") {
                    Surface(color = Color(0xFF04070D), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            renderState.logs.takeLast(20).forEach { line ->
                                Text(line, fontSize = 10.5.sp, color = Color(0xFF93C5FD))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = onCopyLog, border = BorderStroke(1.dp, BorderDark)) {
                        Text("📋 کپی گزارش", color = TxtMuted, fontSize = 11.5.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = CardDark,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, BorderDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, color = TxtMain)
            HorizontalDivider(color = BorderDark, modifier = Modifier.padding(vertical = 10.dp))
            content()
        }
    }
}

@Composable
private fun UploadTile(title: String, subtitle: String, loaded: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (loaded) Green.copy(alpha = 0.14f) else ElevDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.5.dp, if (loaded) Green else Color(0xFF334155)),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = TxtMain)
            Spacer(Modifier.height(3.dp))
            Text(subtitle, fontSize = 11.5.sp, color = if (loaded) Color(0xFFA7F3D0) else TxtMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 12.5.sp, color = TxtMain, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
