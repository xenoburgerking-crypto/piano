package com.qinpan.coach.ui

import android.annotation.SuppressLint
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.qinpan.coach.AppController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale

object Colors {
    val ink = Color(0xFF0A0F11)
    val panel = Color(0xFF0E1617)
    val panelHi = Color(0xFF121C1D)
    val line = Color(0x1AE9E3D5)
    val line2 = Color(0x33E9E3D5)
    val paper = Color(0xFFE9E3D5)
    val paperDim = Color(0x9EE9E3D5)
    val muted = Color(0xFF77868A)
    val brass = Color(0xFFD8A850)
    val jade = Color(0xFF63C39A)
    val clay = Color(0xFFD96A5F)
    val brassDark = Color(0xFF1A1206)
}

@Composable
fun AppUi(controller: AppController) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                var name = "score"
                try {
                    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
                        if (cur.moveToFirst()) {
                            val idx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) name = cur.getString(idx) ?: name
                        }
                    }
                } catch (_: Exception) { }
                if (bytes != null) controller.loadScoreFromBytes(bytes, name)
                else controller.toast("读取文件失败", 3000)
            } catch (e: Exception) {
                controller.toast(e.message ?: "读取文件失败", 3000)
            }
        }
    }

    var panelOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Colors.ink)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(controller, onOpenPanel = { panelOpen = true })
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                StageArea(controller, onOpenPanel = { panelOpen = true }, modifier = Modifier.fillMaxSize())
            }
        }
        if (panelOpen) {
            PanelDialog(
                controller,
                onPickFile = {
                    panelOpen = false
                    picker.launch(arrayOf("*/*"))
                },
                onDemo = {
                    controller.loadDemo()
                    panelOpen = false
                },
                onClose = { panelOpen = false }
            )
        }
        if (controller.bleDialogOpen) {
            BleDialog(controller)
        }
        if (controller.showReport) {
            ReportDialog(controller)
        }
    }

    BackHandler(enabled = controller.showReport || controller.bleDialogOpen) {
        if (controller.showReport) controller.hideReport()
        else controller.closeBleDialog()
    }
}

/* ------------------------------ 顶栏 ------------------------------ */

@Composable
private fun TopBar(c: AppController, onOpenPanel: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Colors.panel)) {
        Row(
            Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "琴判",
                color = Colors.paper,
                fontFamily = FontFamily.Serif,
                fontSize = 19.sp,
                letterSpacing = 2.sp,
                modifier = Modifier.padding(end = 14.dp)
            )
            Box(Modifier.width(1.dp).height(26.dp).background(Colors.line))
            Row(
                Modifier.weight(1f).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    c.pieceTitle,
                    color = Colors.paper,
                    fontFamily = FontFamily.Serif,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(10.dp))
                Text(c.pieceMeta, color = Colors.muted, fontSize = 11.5.sp, maxLines = 1)
            }
            Row(
                Modifier.clip(RoundedCornerShape(3.dp))
                    .clickable { c.openBleDialog() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val ledColor = when (c.ledState) {
                    1 -> Colors.jade
                    2 -> Colors.clay
                    else -> Color(0xFF3C4648)
                }
                Box(Modifier.size(8.dp).clip(CircleShape).background(ledColor))
                Spacer(Modifier.width(8.dp))
                Text(c.deviceName, color = Colors.paperDim, fontSize = 12.5.sp, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(34.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .border(1.dp, Colors.line2, RoundedCornerShape(3.dp))
                    .clickable { onOpenPanel() },
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.size(16.dp)) {
                    val col = Colors.paperDim
                    val sw = 1.6.dp.toPx()
                    for (i in 0..2) {
                        val y = size.height * (0.2f + i * 0.3f)
                        drawLine(col, Offset(size.width * 0.1f, y), Offset(size.width * 0.9f, y), sw, StrokeCap.Round)
                    }
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = Colors.line)
    }
}

/* ------------------------------ 舞台 ------------------------------ */

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SheetWebView(c: AppController, xmlKey: String, modifier: Modifier = Modifier) {
    var pageReady by remember { mutableStateOf(false) }
    val webRef = remember { mutableStateOf<WebView?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = true
                setBackgroundColor(0xFFF7F4EC.toInt())
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        pageReady = true
                    }
                }
                addJavascriptInterface(object {
                    @JavascriptInterface
                    fun getXml(): String = c.scoreXml ?: ""
                    @JavascriptInterface
                    fun getFallbackXml(): String = c.getOrBuildFallbackXml()
                    @JavascriptInterface
                    fun onStatus(s: String) {
                        Log.d("Sheet", s)
                    }
                    @JavascriptInterface
                    fun onMeasureClick(measure: Int) {
                        c.requestPlayMeasure(measure)
                    }
                }, "AndroidSheet")
                loadUrl("file:///android_asset/sheet/index.html")
                webRef.value = this
            }
        },
        onRelease = { it.destroy() }
    )
    LaunchedEffect(pageReady, xmlKey) {
        if (!pageReady) return@LaunchedEffect
        webRef.value?.evaluateJavascript("renderXml()", null)
    }
    LaunchedEffect(pageReady, xmlKey) {
        if (!pageReady) return@LaunchedEffect
        var last: String? = null
        while (isActive) {
            val st = c.currentSheetState()
            if (st != null && st != last) {
                last = st
                webRef.value?.evaluateJavascript("setPlayState('$st')", null)
            }
            delay(60)
        }
    }
}

@Composable
private fun StageArea(c: AppController, onOpenPanel: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.background(Colors.ink)) {
        val keyH = maxOf(64.dp, minOf(maxHeight * 0.24f, 118.dp))
        AndroidView(
            factory = { ctx -> PianoStageView(ctx, c) },
            modifier = Modifier.fillMaxSize()
        )
        val xml = c.scoreXml
        if (xml != null) {
            SheetWebView(
                c = c,
                xmlKey = xml,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 40.dp, bottom = keyH + 1.dp)
            )
        }
        // 顶部进度线
        Box(Modifier.fillMaxWidth().height(1.dp).background(Colors.line)) {
            val f = c.progressPct.coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth(if (f <= 0f) 0.0001f else f).height(1.dp).background(Colors.brass.copy(alpha = 0.8f)))
        }
        // HUD + 播放图标
        Row(
            Modifier.fillMaxWidth().height(40.dp).padding(start = 16.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(c.hudMeasure, color = Colors.paperDim, fontSize = 13.sp)
            Spacer(Modifier.width(10.dp))
            Text(
                c.hudHint,
                color = Colors.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            PlayPauseIcon(c)
            Spacer(Modifier.width(6.dp))
            StopIcon(c)
            Spacer(Modifier.width(6.dp))
            PanelIcon { onOpenPanel() }
        }
        // 空状态
        if (!c.hasScore) {
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("把谱子放进来", color = Colors.paper.copy(alpha = 0.55f), fontFamily = FontFamily.Serif, fontSize = 22.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "点右上角菜单，选择 MusicXML 或 MIDI 文件，或者点「载入示例」先试试手感。",
                    color = Colors.muted,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
        // Toast
        val toast = c.toastMsg
        if (toast != null) {
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = 44.dp, start = 16.dp, end = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    toast,
                    color = Colors.paper,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0xF50E1617))
                        .border(1.dp, Colors.line2, RoundedCornerShape(3.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }
}

/* ------------------------------ 侧栏 ------------------------------ */

@Composable
private fun PButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    small: Boolean = false
) {
    val fg = if (primary) Colors.brassDark else Colors.paper
    Box(
        modifier
            .clip(RoundedCornerShape(2.dp))
            .background(if (primary) Colors.brass else Color.Transparent)
            .border(1.dp, if (primary) Colors.brass else Colors.line2, RoundedCornerShape(2.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (small) 8.dp else 12.dp, vertical = if (small) 5.dp else 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) fg else fg.copy(alpha = 0.35f),
            fontSize = if (small) 12.sp else 13.sp,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun PCheck(text: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clickable { onChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = Colors.brass,
                uncheckedColor = Colors.line2,
                checkmarkColor = Colors.brassDark
            ),
            modifier = Modifier.size(26.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(text, color = Colors.paperDim, fontSize = 13.sp)
    }
}

@Composable
private fun RailSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(title, color = Colors.paperDim, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 10.dp))
        content()
    }
}

@Composable
private fun PanelDialog(c: AppController, onPickFile: () -> Unit, onDemo: () -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Colors.panel)
                .border(1.dp, Colors.line2, RoundedCornerShape(4.dp))
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "控制面板",
                    color = Colors.paper,
                    fontFamily = FontFamily.Serif,
                    fontSize = 18.sp,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    Modifier.size(30.dp).clip(CircleShape).clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(Modifier.size(12.dp)) {
                        val col = Colors.paperDim
                        val sw = 1.6.dp.toPx()
                        drawLine(col, Offset(0f, 0f), Offset(size.width, size.height), sw, StrokeCap.Round)
                        drawLine(col, Offset(size.width, 0f), Offset(0f, size.height), sw, StrokeCap.Round)
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = Colors.line)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        // 乐谱
        RailSection("乐谱") {
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(2.dp))
                    .border(1.dp, Colors.line2, RoundedCornerShape(2.dp))
                    .clickable { onPickFile() }
                    .padding(vertical = 16.dp, horizontal = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("选择乐谱文件", color = Colors.paper, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(3.dp))
                Text(".musicxml / .xml / .mxl / .mid / .midi", color = Colors.muted, fontSize = 11.sp)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PButton("载入示例", onClick = onDemo, modifier = Modifier.weight(1f))
                PButton(c.handLabel, onClick = { c.cycleHand() }, enabled = c.handEnabled, modifier = Modifier.weight(1f))
            }
        }
        HorizontalDivider(thickness = 1.dp, color = Colors.line)

        // 自动弹奏
        RailSection("自动弹奏") {
            PlayTrack(c)
            Spacer(Modifier.height(4.dp))
            Text(c.playTime, color = Colors.muted, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("速度", color = Colors.paperDim, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                SpeedPicker(c)
                Spacer(Modifier.weight(1f))
                PChatLoop(c)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                c.playHint,
                color = if (c.playHintClickable) Colors.brass else Colors.muted,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.clickable(enabled = c.playHintClickable) { c.switchHandAllFromHint() }
            )
        }
        HorizontalDivider(thickness = 1.dp, color = Colors.line)

        // 输入方式
        RailSection("输入方式") {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(2.dp)).border(1.dp, Colors.line2, RoundedCornerShape(2.dp))
            ) {
                val modes = listOf("ble" to "电钢琴", "touch" to "触屏", "keys" to "键盘")
                modes.forEachIndexed { idx, (mode, label) ->
                    val selected = c.inputMode == mode
                    Box(
                        Modifier.weight(1f)
                            .background(if (selected) Colors.brass else Color.Transparent)
                            .clickable { c.setMode(mode, true) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            color = if (selected) Colors.brassDark else Colors.paperDim,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                    if (idx < modes.size - 1) {
                        Box(Modifier.width(1.dp).height(34.dp).background(Colors.line))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("当前组 ${c.groupLabel()}", color = Colors.paperDim, fontSize = 12.5.sp)
                Text("第 ${c.group} 组", color = Colors.muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(modeHint(c), color = Colors.muted, fontSize = 11.5.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PChatSound(c)
                Spacer(Modifier.width(8.dp))
                Slider(
                    value = c.volume,
                    onValueChange = { c.updateVolume(it) },
                    enabled = c.soundEnabled,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = Colors.brass,
                        activeTrackColor = Colors.brass,
                        inactiveTrackColor = Colors.line2,
                        disabledThumbColor = Colors.brass.copy(alpha = 0.3f)
                    )
                )
            }
            Text(c.soundSrc, color = Colors.muted, fontSize = 10.5.sp)
            Spacer(Modifier.height(4.dp))
            Text("空格键＝延音踏板（触屏 / 键盘模式）", color = Colors.muted.copy(alpha = 0.75f), fontSize = 10.sp)
        }
        HorizontalDivider(thickness = 1.dp, color = Colors.line)

        // 练习范围
        RailSection("练习范围") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("第", color = Colors.paperDim, fontSize = 13.sp)
                NumField(c.rangeFromText, { c.onRangeFromChange(it) }, c)
                Text("–", color = Colors.muted, fontSize = 13.sp)
                NumField(c.rangeToText, { c.onRangeToChange(it) }, c)
                Text("小节", color = Colors.paperDim, fontSize = 13.sp)
            }
            Spacer(Modifier.height(6.dp))
            PChatLoopText(c)
            PChatStrict(c)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PButton("从头开始", onClick = { c.restart() }, enabled = c.hasScore, primary = true, modifier = Modifier.weight(1f))
                PButton("跳过当前", onClick = { c.skipCurrent() }, enabled = c.hasScore, modifier = Modifier.weight(1f))
            }
        }
        HorizontalDivider(thickness = 1.dp, color = Colors.line)

        // 这一遍
        RailSection("这一遍") {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(c.accNum, color = Colors.paper, fontSize = 50.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.width(4.dp))
                Text("%", color = Colors.muted, fontSize = 20.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
            Text(c.accCap, color = Colors.muted, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            MetricRow("弹对", c.mCorrect, Colors.jade)
            MetricRow("错音", c.mWrong, Colors.clay)
            MetricRow("漏音", c.mMissed, Colors.brass)
            MetricRow("进度", c.mProgress, null)
        }
        HorizontalDivider(thickness = 1.dp, color = Colors.line)

                HelpSection()
            }
        }
    }
}

@Composable
private fun PChatLoop(c: AppController) {
    PChat("循环", c.loop, { c.updateLoop(it) })
}

@Composable
private fun PChatLoopText(c: AppController) {
    PChat("循环练习这一段", c.loop, { c.updateLoop(it) }, Modifier.padding(top = 6.dp))
}

@Composable
private fun PChatStrict(c: AppController) {
    PChat("多弹的音也算错", c.strict, { c.updateStrict(it) }, Modifier.padding(top = 4.dp))
}

@Composable
private fun PChatSound(c: AppController) {
    PChat("弹奏音效", c.soundEnabled, { c.updateSoundEnabled(it) })
}

@Composable
private fun PChat(text: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = Colors.brass,
                uncheckedColor = Colors.line2,
                checkmarkColor = Colors.brassDark
            ),
            modifier = Modifier.size(26.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(text, color = Colors.paperDim, fontSize = 12.sp)
    }
}

@Composable
private fun MetricRow(label: String, value: String, valueColor: Color?) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Colors.paperDim, fontSize = 13.sp)
        Text(value, color = valueColor ?: Colors.paper, fontSize = 15.sp)
    }
    HorizontalDivider(thickness = 1.dp, color = Colors.line)
}

@Composable
private fun PanelIcon(onClick: () -> Unit) {
    IconCircle(enabled = true, primary = false, onClick = onClick) { col ->
        Canvas(Modifier.size(13.dp)) {
            val sw = 1.6.dp.toPx()
            for (i in 0..2) {
                val y = size.height * (0.18f + i * 0.32f)
                drawLine(col, Offset(0f, y), Offset(size.width, y), sw, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun IconCircle(enabled: Boolean, primary: Boolean, onClick: () -> Unit, content: @Composable (Color) -> Unit) {
    val bg = if (primary) Colors.brass.copy(alpha = if (enabled) 1f else 0.3f) else Color.Transparent
    val fg = when {
        !enabled -> (if (primary) Colors.brassDark else Colors.paperDim).copy(alpha = 0.35f)
        primary -> Colors.brassDark
        else -> Colors.paperDim
    }
    Box(
        Modifier.size(28.dp).clip(CircleShape)
            .background(bg)
            .border(1.dp, if (primary) Color.Transparent else Colors.line2, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { content(fg) }
}

@Composable
private fun PlayPauseIcon(c: AppController) {
    val playing = c.playBtnText == "暂停"
    IconCircle(enabled = c.playEnabled, primary = true, onClick = { c.playbackToggle() }) { col ->
        Canvas(Modifier.size(12.dp)) {
            if (playing) {
                val bw = size.width * 0.3f
                val rad = CornerRadius(1.dp.toPx())
                drawRoundRect(col, Offset(0f, 0f), Size(bw, size.height), rad)
                drawRoundRect(col, Offset(size.width - bw, 0f), Size(bw, size.height), rad)
            } else {
                val p = Path()
                p.moveTo(size.width * 0.08f, 0f)
                p.lineTo(size.width * 0.95f, size.height * 0.5f)
                p.lineTo(size.width * 0.08f, size.height)
                p.close()
                drawPath(p, col)
            }
        }
    }
}

@Composable
private fun StopIcon(c: AppController) {
    IconCircle(enabled = c.playStopEnabled, primary = false, onClick = { c.playbackStop(true) }) { col ->
        Canvas(Modifier.size(10.dp)) {
            drawRoundRect(col, Offset.Zero, Size(size.width, size.height), CornerRadius(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun PlayTrack(c: AppController) {
    var trackW by remember { mutableIntStateOf(1) }
    Box(
        Modifier.fillMaxWidth().height(22.dp).onSizeChanged { trackW = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures { off -> c.playbackSeek(off.x / trackW) }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Colors.line))
        val f = c.playFill.coerceIn(0f, 1f)
        Box(Modifier.fillMaxWidth(if (f <= 0f) 0.0001f else f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Colors.brass))
    }
}

private fun speedLabel(s: Float): String = when {
    kotlin.math.abs(s - 1f) < 0.001f -> "1×"
    kotlin.math.abs(s - 0.5f) < 0.001f -> "0.5×"
    kotlin.math.abs(s - 0.75f) < 0.001f -> "0.75×"
    kotlin.math.abs(s - 1.25f) < 0.001f -> "1.25×"
    else -> String.format(Locale.US, "%.2g×", s)
}

@Composable
private fun SpeedPicker(c: AppController) {
    var open by remember { mutableStateOf(false) }
    Box {
        PButton(speedLabel(c.playSpeed), onClick = { open = true }, small = true)
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = Colors.panelHi
        ) {
            listOf(0.5f, 0.75f, 1f, 1.25f).forEach { s ->
                DropdownMenuItem(
                    text = { Text(speedLabel(s), color = Colors.paper, fontSize = 13.sp) },
                    onClick = {
                        c.updatePlaySpeed(s)
                        open = false
                    }
                )
            }
        }
    }
}

@Composable
private fun NumField(value: String, onChange: (String) -> Unit, c: AppController) {
    BasicTextField(
        value = value,
        onValueChange = {
            if (it.length <= 4 && it.all { ch -> ch.isDigit() }) onChange(it)
        },
        singleLine = true,
        textStyle = TextStyle(color = Colors.paper, fontSize = 13.sp, textAlign = TextAlign.Center),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        cursorBrush = SolidColor(Colors.brass),
        modifier = Modifier.width(54.dp).onFocusChanged { c.textFieldFocused = it.isFocused },
        decorationBox = { inner ->
            Box(
                Modifier.border(1.dp, Colors.line, RoundedCornerShape(2.dp)).padding(vertical = 6.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) { inner() }
        }
    )
}

private fun modeHint(c: AppController): String {
    return when (c.inputMode) {
        "ble" -> (if (c.bleConnectedDevice != null) "用琴键弹。" else "还没连上琴。点右上角连接蓝牙电钢琴，或先换「触屏」。") +
            "音效只在触屏、键盘模式下响。"
        "touch" -> "点下面的琴键发声，按得越靠下越响。"
        else -> "A S D F G H J 弹当前组的 7 个白键，Shift 加半音，数字 1–7 换组，空格＝延音踏板。"
    }
}

@Composable
private fun HelpSection() {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(
            (if (open) "− " else "＋ ") + "怎么连我的电钢琴",
            color = Colors.muted,
            fontSize = 12.5.sp,
            modifier = Modifier.clickable { open = !open }.padding(vertical = 2.dp)
        )
        if (open) {
            Spacer(Modifier.height(8.dp))
            Text("Roland FP-30 / FP-30X", color = Colors.paperDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "1. 打开琴的电源，并开启琴的蓝牙。\n" +
                    "2. 点右上角的设备状态 →「开始搜索」→ 选择名字里带 FP-30 的设备。\n" +
                    "3. 不要在平板的系统蓝牙设置里先配对，直接在这里连接。\n" +
                    "4. 蓝牙 MIDI 有几十毫秒延迟，节奏分仅供参考；音高和错漏音判定不受影响。\n" +
                    "5. 连接失败时先确认琴没连着别的设备，再重试。",
                color = Colors.muted,
                fontSize = 11.5.sp,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "没有琴也能试：切到「触屏」直接点屏幕上的琴键；电脑键盘模式 A S D F G H J 弹当前组的 7 个白键。",
                color = Colors.muted,
                fontSize = 11.5.sp,
                lineHeight = 18.sp
            )
        }
    }
}

/* ------------------------------ 报告 ------------------------------ */

@Composable
private fun ReportDialog(c: AppController) {
    val r = c.report ?: return
    val cap = when {
        r.accuracy >= 95 -> "几乎没错，可以往下走了"
        r.accuracy >= 85 -> "已经成型，剩下的是熟练度"
        r.accuracy >= 60 -> "结构对了，个别地方要抠"
        else -> "先慢下来，分手练这一段"
    }
    Dialog(onDismissRequest = { c.hideReport() }) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(Colors.panel)
                .border(1.dp, Colors.line2, RoundedCornerShape(4.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 22.dp)
        ) {
            Text("这一遍的评定", color = Colors.paper, fontFamily = FontFamily.Serif, fontSize = 20.sp)
            Spacer(Modifier.height(2.dp))
            Text(c.reportSubTitle, color = Colors.muted, fontSize = 12.sp)
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(r.accuracy.toString(), color = Colors.paper, fontSize = 60.sp, fontWeight = FontWeight.Light)
                Spacer(Modifier.width(4.dp))
                Text("%", color = Colors.muted, fontSize = 20.sp, modifier = Modifier.padding(bottom = 10.dp))
            }
            Text(cap, color = Colors.muted, fontSize = 12.sp)
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(thickness = 1.dp, color = Colors.line)

            MetricRow("弹对", r.stats.correct.toString(), Colors.jade)
            MetricRow("错音", r.stats.wrong.toString(), if (r.stats.wrong > 0) Colors.clay else null)
            MetricRow("漏音", r.stats.missed.toString(), if (r.stats.missed > 0) Colors.brass else null)
            r.rhythm?.let { rh ->
                MetricRow("平均速度", "${rh.bpm} bpm", null)
                MetricRow("节奏波动", "±${rh.driftMs} ms", null)
            }

            Spacer(Modifier.height(16.dp))
            val weak = r.weakest.filter { it.rate < 100 }.take(4)
            if (weak.isEmpty()) {
                Text("没有明显薄弱的小节", color = Colors.paperDim, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            } else {
                Text("最该再练的小节", color = Colors.paperDim, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                for (m in weak) {
                    val pct = m.rate.coerceIn(0, 100)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("第 ${m.measure} 小节", color = Colors.paper, fontSize = 13.sp, modifier = Modifier.width(88.dp))
                        Box(Modifier.weight(1f).height(3.dp).background(Colors.line)) {
                            Box(Modifier.fillMaxWidth(if (pct <= 0) 0.0001f else pct / 100f).height(3.dp).background(Colors.brass))
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("$pct%", color = Colors.muted, fontSize = 12.sp, modifier = Modifier.width(42.dp), textAlign = TextAlign.End)
                    }
                    HorizontalDivider(thickness = 1.dp, color = Colors.line)
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PButton("再来一遍", onClick = { c.restart() }, primary = true, modifier = Modifier.weight(1f))
                PButton("关闭", onClick = { c.hideReport() }, modifier = Modifier.weight(1f))
            }
        }
    }
}

/* ------------------------------ 蓝牙对话框 ------------------------------ */

@Composable
private fun BleDialog(c: AppController) {
    Dialog(onDismissRequest = { c.closeBleDialog() }) {
        Column(
            Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(Colors.panel)
                .border(1.dp, Colors.line2, RoundedCornerShape(4.dp))
                .padding(20.dp)
        ) {
            Text("连接蓝牙电钢琴", color = Colors.paper, fontFamily = FontFamily.Serif, fontSize = 19.sp)
            Spacer(Modifier.height(2.dp))
            Text("BLE MIDI · 支持 Roland FP-30 / FP-30X 等", color = Colors.muted, fontSize = 11.5.sp)
            Spacer(Modifier.height(14.dp))

            val connected = c.bleConnectedDevice
            if (connected != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Colors.jade))
                    Spacer(Modifier.width(8.dp))
                    Text("已连接：$connected", color = Colors.paper, fontSize = 14.sp)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PButton("断开连接", onClick = { c.disconnectBle(); c.closeBleDialog() }, modifier = Modifier.weight(1f))
                    PButton("关闭", onClick = { c.closeBleDialog() }, modifier = Modifier.weight(1f))
                }
            } else {
                if (!c.ble.hasPermissions()) {
                    Text("需要蓝牙权限才能搜索电钢琴。", color = Colors.paperDim, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PButton("授予蓝牙权限", onClick = { c.onNeedPermission?.invoke() }, primary = true, modifier = Modifier.weight(1f))
                        PButton("关闭", onClick = { c.closeBleDialog() }, modifier = Modifier.weight(1f))
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PButton(
                            if (c.bleScanning) "搜索中…" else "开始搜索",
                            onClick = { c.startBleScan() },
                            enabled = !c.bleScanning,
                            primary = true,
                            modifier = Modifier.weight(1f)
                        )
                        PButton("关闭", onClick = { c.closeBleDialog() }, modifier = Modifier.weight(1f))
                    }
                    if (c.hasLastBle && c.lastBleName != null) {
                        Spacer(Modifier.height(8.dp))
                        PButton(
                            "连接上次：${c.lastBleName}",
                            onClick = { c.connectLastBle() },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    if (c.bleConnecting) {
                        Text("正在连接…", color = Colors.brass, fontSize = 12.5.sp)
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        "先打开琴的电源和蓝牙；不要在系统蓝牙设置里配对，直接在这里连接。",
                        color = Colors.muted,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    val list = c.bleDevices
                    Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                        if (list.isEmpty()) {
                            Text(
                                if (c.bleScanning) "正在搜索附近的蓝牙设备…" else "点「开始搜索」查找电钢琴。",
                                color = Colors.muted,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        } else {
                            for (d in list) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(2.dp))
                                        .clickable { c.connectBle(d) }
                                        .padding(vertical = 9.dp, horizontal = 6.dp)
                                ) {
                                    Text(d.name, color = Colors.paper, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${d.address}  ·  信号 ${d.rssi} dBm", color = Colors.muted, fontSize = 11.sp)
                                }
                                HorizontalDivider(thickness = 1.dp, color = Colors.line)
                            }
                        }
                    }
                }
            }
        }
    }
}
