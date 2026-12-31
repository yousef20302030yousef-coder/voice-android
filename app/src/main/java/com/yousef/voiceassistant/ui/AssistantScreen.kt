package com.yousef.voiceassistant.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yousef.voiceassistant.data.Cfg
import com.yousef.voiceassistant.voice.AssistantViewModel
import com.yousef.voiceassistant.voice.Phase

private fun statusText(phase: Phase, error: String?): String = when (phase) {
    Phase.IDLE -> "المايك مقفول"
    Phase.LISTENING -> "بتسمعك..."
    Phase.TRANSCRIBING -> "بفهم كلامك..."
    Phase.THINKING -> "بفكر..."
    Phase.SPEAKING -> "بتكلم..."
    Phase.ERROR -> error ?: "في مشكلة"
}

@Composable
fun AssistantScreen(vm: AssistantViewModel) {
    val ui by vm.ui.collectAsState()
    val ctx = LocalContext.current
    var showSettings by remember { mutableStateOf(false) }
    var cfg by remember { mutableStateOf(vm.currentCfg()) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.start() else vm.onPermissionDenied()
    }

    LaunchedEffect(Unit) {
        val granted = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) vm.start() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "المساعد الصوتي",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (ui.micOn) "المايك شغال" else "المايك مقفول",
                    color = if (ui.micOn) Color(0xFF6FD08C) else Color(0xFF8A8A8A),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { cfg = vm.currentCfg(); showSettings = true }) {
                    Text("⚙", color = Color(0xFF9FC4EE), fontSize = 22.sp)
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Orb(
                    emotion = ui.emotion,
                    level = ui.level,
                    speaking = ui.phase == Phase.SPEAKING,
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .aspectRatio(1f),
                )
            }

            Text(
                text = statusText(ui.phase, ui.error),
                color = if (ui.phase == Phase.ERROR) Color(0xFFE8837C) else Color(0xFFB9C6D6),
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            if (ui.userText.isNotBlank()) {
                Text(
                    text = "انت: ${ui.userText}",
                    color = Color(0xFF7F8C9B),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
            }
            if (ui.replyText.isNotBlank()) {
                Text(
                    text = ui.replyText,
                    color = Color.White,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ui.latencyMs > 0) {
                    Text(
                        text = "الرد في ${"%.1f".format(ui.latencyMs / 1000f)} ث",
                        color = Color(0xFF5F6B78),
                        fontSize = 11.sp,
                    )
                    Spacer(Modifier.width(14.dp))
                }
                Button(
                    onClick = { if (ui.micOn) vm.stop() else vm.start() },
                    shape = RoundedCornerShape(50),
                ) {
                    Text(if (ui.micOn) "اقفل المايك" else "افتح المايك")
                }
            }

            if (ui.selftest.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = ui.selftest,
                    color = Color(0xFF5F6B78),
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            initial = cfg,
            onDismiss = { showSettings = false },
            onSave = { new ->
                vm.saveCfg(new)
                showSettings = false
            },
        )
    }
}

@Composable
private fun SettingsDialog(initial: Cfg, onDismiss: () -> Unit, onSave: (Cfg) -> Unit) {
    var base by remember { mutableStateOf(initial.baseUrl) }
    var pass by remember { mutableStateOf(initial.pass) }
    var key by remember { mutableStateOf(initial.geminiKey) }
    var model by remember { mutableStateOf(initial.geminiModel) }
    var search by remember { mutableStateOf(initial.search) }
    var serverTts by remember { mutableStateOf(initial.ttsMode != "device") }
    var liveMode by remember { mutableStateOf(initial.liveMode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("الإعدادات") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = base,
                    onValueChange = { base = it },
                    label = { Text("عنوان الباك إند") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("كلمة السر") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("مفتاح Gemini (اختياري، أسرع رد)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("موديل Gemini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = search, onCheckedChange = { search = it })
                    Spacer(Modifier.width(10.dp))
                    Text("بحث في الإنترنت", fontSize = 14.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = liveMode, onCheckedChange = { liveMode = it })
                    Spacer(Modifier.width(10.dp))
                    Text("المساعد المباشر (Gemini Live)", fontSize = 14.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = serverTts, onCheckedChange = { serverTts = it })
                    Spacer(Modifier.width(10.dp))
                    Text("صوت احترافي من السيرفر (مع رجوع تلقائي لصوت الجهاز)", fontSize = 14.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "لو السيرفر رجّع أول جملة بسرعة هيتشغل صوته، وإلا التطبيق هيحوّل على صوت الجهاز فورًا.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    initial.copy(
                        baseUrl = base,
                        pass = pass,
                        geminiKey = key,
                        geminiModel = model,
                        search = search,
                        ttsMode = if (serverTts) "auto" else "device",
                        liveMode = liveMode,
                    ),
                )
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}
