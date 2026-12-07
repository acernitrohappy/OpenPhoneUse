package com.phoneuse.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.ModelProviders
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.local.Accelerator
import com.phoneuse.model.local.LocalAccel
import com.phoneuse.model.local.LocalModel
import com.phoneuse.model.local.LocalModelFiles
import com.phoneuse.model.manager.ModelManager
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.Segmented
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/**
 * Settings → "Local model (on this phone)": download a model with the model manager (K11, on the user's yes), or
 * pick a `.litertlm` model file (system file picker, or a path typed in) and copy it into the app's own storage;
 * turn the GPU off for phones whose driver fails; load it once to test.
 */
@Composable
fun LocalModelScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    val files = remember { LocalModel.files(context) }
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(files.installed()) }
    // K51: «Ускоритель: Авто/GPU/CPU» with its protection after a native crash; a waiting notice is shown here once.
    var accel by remember { mutableStateOf(files.accel()) }
    val notice = remember { LocalModel.takeNotice(context) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var path by remember { mutableStateOf("") }
    var managerOpen by rememberSaveable { mutableStateOf(false) }
    var visionAsk by remember { mutableStateOf(false) }

    if (managerOpen) {
        val close = {
            managerOpen = false
            installed = files.installed()
        }
        BackHandler(onBack = close)
        ModelManagerScreen(onBack = close, modifier = modifier)
        return
    }

    fun copyIn(name: String, size: Long?, open: () -> InputStream?) {
        if (busy) return
        files.check(name, size)?.let { status = it; return }
        busy = true
        status = tr("Copying…", "복사하는 중…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    LocalModel.unload()
                    val input = open() ?: error(tr("The file could not be opened", "파일을 열 수 없어요"))
                    input.use { s ->
                        files.install(s, name, size) { copied ->
                            val text = tr("Copying… ", "복사하는 중… ") + mb(copied) + (size?.let { " / " + mb(it) } ?: "")
                            scope.launch(Dispatchers.Main) { status = text }
                        }
                    }
                }
            }
            installed = files.installed()
            status = result.fold(
                onSuccess = { tr("Model ready: ", "모델 준비됨: ") + it.name },
                onFailure = { tr("Not copied: ", "복사하지 못했어요: ") + (it.message ?: it.javaClass.simpleName) },
            )
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: LocalModelFiles.MODEL_NAME
        var size: Long? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) {
                    cur.getString(0)?.let { name = it }
                    if (!cur.isNull(1)) size = cur.getLong(1)
                }
            }
        }
        copyIn(name, size) { resolver.openInputStream(uri) }
    }

    Column(modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(ModelProviders.localLabel(), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                tr(
                    "The model runs on this phone: your requests and screens never leave it, and it works without internet. " +
                        "Download it here (the app suggests one for this phone), or bring the model file yourself " +
                        "(Gemma 4 E2B, gemma-4-E2B-it.litertlm, 2.59 GB); it is copied into the app. " +
                        "Needs a phone with 8 GB of memory or more.",
                    "모델이 이 휴대폰에서 실행돼요. 요청과 화면이 휴대폰 밖으로 나가지 않고 인터넷 없이도 돼요. " +
                        "여기서 내려받거나(앱이 이 휴대폰에 맞는 모델을 추천해요) 모델 파일" +
                        "(Gemma 4 E2B, gemma-4-E2B-it.litertlm, 2.59GB)을 직접 준비해 주세요. 앱 안으로 복사돼요. " +
                        "메모리 8GB 이상인 휴대폰이 필요해요.",
                ),
                fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub,
            )
            val shape = RoundedCornerShape(14.dp)
            Column(Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    installed?.let { ModelManager.installedLlm(context)?.title ?: it.name } ?: tr("No model yet", "아직 모델이 없어요"),
                    fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.text,
                )
                installed?.let { Text(mb(it.bytes) + (LocalModel.lastBackend?.let { b -> " · $b" } ?: ""), fontSize = 13.sp, color = c.textSub) }
            }
            PuButton(tr("Download a model", "모델 다운로드"), { managerOpen = true }, Modifier.fillMaxWidth(), enabled = !busy)
            PuButton(
                tr("Choose a .litertlm file", ".litertlm 파일 고르기"), { picker.launch(arrayOf("*/*")) },
                Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = !busy, loading = busy,
            )

            Text(tr("Or copy from a path on this phone", "또는 휴대폰의 경로에서 복사"), fontSize = 13.sp, color = c.textSub)
            BasicTextField(
                path, { path = it },
                Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.inputBorder, shape).padding(12.dp),
                singleLine = true,
                textStyle = TextStyle(fontSize = 14.sp, color = c.text),
                cursorBrush = SolidColor(c.text),
                decorationBox = { inner ->
                    if (path.isEmpty()) Text("/sdcard/Download/gemma-4-E2B-it.litertlm", fontSize = 14.sp, color = c.textSub)
                    inner()
                },
            )
            PuButton(
                tr("Copy from path", "경로에서 복사"),
                {
                    val f = File(path.trim())
                    if (!f.isFile) status = tr("No file at this path (or the app may not read it)", "이 경로에 파일이 없거나 앱이 읽을 수 없어요")
                    else copyIn(f.name, f.length()) { f.inputStream() }
                },
                Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = !busy && path.isNotBlank(),
            )

            notice?.let { Text(it, Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(12.dp), fontSize = 13.sp, color = c.text) }
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(LocalAccel.title, fontSize = 15.sp, color = c.text)
                Segmented(
                    Accelerator.entries.map { it to LocalAccel.choiceText(it) }, accel.choice,
                    { v ->
                        files.setAccelerator(v)
                        accel = files.accel()
                        scope.launch { LocalModel.unload() }
                    },
                )
                Text(LocalAccel.stateText(accel), fontSize = 12.sp, color = if (LocalAccel.visionOff(accel)) c.text else c.textSub)
                // K53: vision was turned off by a crash on a picture of the screen: back only by hand, after a warning.
                if (LocalAccel.visionOff(accel)) {
                    PuButton(LocalAccel.visionOnAgain, { visionAsk = true }, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = !busy)
                }
            }
            if (visionAsk) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { visionAsk = false },
                    containerColor = c.surface,
                    title = { Text(LocalAccel.visionOnAgain, color = c.text) },
                    text = { Text(LocalAccel.visionOnWarning, color = c.text2) },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            visionAsk = false
                            files.setAccelerator(Accelerator.AUTO)
                            accel = files.accel()
                            scope.launch { LocalModel.unload() }
                        }) { Text(LocalAccel.visionOnAgain, color = c.text) }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(onClick = { visionAsk = false }) { Text(tr("Cancel", "취소"), color = c.textSub) }
                    },
                )
            }

            PuButton(
                tr("Load and test", "불러와서 시험하기"),
                {
                    busy = true
                    status = tr("Loading the model…", "모델을 불러오는 중…")
                    scope.launch {
                        val started = System.currentTimeMillis()
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                LocalModel.client(context, screenshots = false)
                                    .next("Answer in one short sentence.", listOf(InputItem.UserText("Say hello.")), emptyList())
                            }
                        }
                        val seconds = (System.currentTimeMillis() - started) / 1000.0
                        status = result.fold(
                            onSuccess = { "${it.text.orEmpty().take(200)} (" + "%.1f".format(seconds) + " s" + (LocalModel.lastBackend?.let { b -> ", $b" } ?: "") + ")" },
                            onFailure = { tr("Failed: ", "실패: ") + (it.message ?: it.javaClass.simpleName) },
                        )
                        busy = false
                    }
                },
                Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = !busy && installed != null,
            )
            if (installed != null) {
                PuButton(
                    tr("Remove the model", "모델 삭제"),
                    {
                        scope.launch {
                            LocalModel.unload()
                            withContext(Dispatchers.IO) { files.remove() }
                            installed = files.installed()
                            status = tr("Model removed", "모델을 삭제했어요")
                        }
                    },
                    Modifier.fillMaxWidth(), kind = ButtonKind.DANGER, enabled = !busy,
                )
            }
            status?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = c.text2) }
        }
    }
}

private fun mb(bytes: Long): String = "%.2f GB".format(bytes / 1_073_741_824.0).takeIf { bytes >= 1L shl 30 } ?: "${bytes shr 20} MB"
