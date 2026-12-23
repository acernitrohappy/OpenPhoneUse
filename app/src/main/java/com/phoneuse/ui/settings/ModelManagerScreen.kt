package com.phoneuse.ui.settings

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.i18n.tr
import com.phoneuse.model.manager.CatalogModel
import com.phoneuse.model.manager.DeviceProfile
import com.phoneuse.model.manager.FitWarning
import com.phoneuse.model.manager.ModelCatalog
import com.phoneuse.model.manager.ModelDownloader
import com.phoneuse.model.manager.ModelManager
import com.phoneuse.model.manager.ModelPurpose
import com.phoneuse.model.manager.ModelStatus
import com.phoneuse.model.manager.ProgressSteps
import com.phoneuse.model.manager.StallWatch
import com.phoneuse.model.manager.WorkSnapshot
import com.phoneuse.ui.chat.DeleteDialog
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.PuSwitch
import com.phoneuse.ui.theme.pu
import com.phoneuse.voice.SpeechPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → local model → "Download a model": the catalog with what suits this phone, and for each model its size,
 * status and Download / Cancel / Delete. Nothing is downloaded without the user's yes in a dialog that names the
 * size and the source. A finished LLM is connected as the local model by the download job itself.
 * For TalkBack: each button names its model, and the status line is a polite live region that changes only on a
 * new phase or every 10 %, so progress is read out without flooding.
 */
@Composable
fun ModelManagerScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c = pu
    val context = LocalContext.current
    val profile = remember { DeviceProfile.read(context) }
    val recommendation = remember(profile) { profile.recommend() }
    var asking by remember { mutableStateOf<CatalogModel?>(null) }
    var deleting by remember { mutableStateOf<Pair<CatalogModel, WorkSnapshot?>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    Column(modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(
                tr("Download a model", "모델 다운로드"),
                Modifier.weight(1f).semantics { heading() },
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                tr(
                    "The app downloads the model from Hugging Face or GitHub, checks the file and connects it. Only the file's address is sent: nothing about you or this phone. Wi-Fi only unless you allow mobile data.",
                    "앱이 Hugging Face나 GitHub에서 모델을 내려받아 파일을 확인하고 연결해요. 파일 주소만 보내고 나나 휴대폰에 대한 정보는 보내지 않아요. 모바일 데이터를 허용하지 않으면 Wi-Fi에서만 받아요.",
                ),
                fontSize = 13.sp, lineHeight = 19.5.sp, color = c.textSub,
            )
            PhoneCard(profile, recommendation.model, recommendation.warnings)

            for ((purpose, section) in listOf(
                ModelPurpose.LLM to tr("Language model", "언어 모델"),
                ModelPurpose.SPEECH_TO_TEXT to tr("Speech recognition", "음성 인식"),
                ModelPurpose.TEXT_TO_SPEECH to tr("Voice", "음성"),
            )) {
                Text(section, Modifier.padding(top = 6.dp).semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.text2)
                // GOLOS K41: GigaAM only on phones with 8 GB or more (or when it is already here, to delete it).
                val shown = remember(tick) {
                    ModelCatalog.all.filter { m ->
                        m.purpose == purpose && SpeechPolicy.listed(
                            modelIsAccurate = m in ModelCatalog.secondPass,
                            ramGb = profile.ramGb,
                            onPhoneOrLoading = m in ModelCatalog.secondPass && runCatching {
                                ModelManager.isReady(context, m) || ModelManager.downloader(context).partBytes(m) > 0
                            }.getOrDefault(true),
                        )
                    }
                }
                for (model in shown) {
                    ModelCard(
                        model, profile,
                        recommended = model == recommendation.model,
                        tick = tick,
                        onDownload = { asking = model },
                        onCancel = { ModelManager.cancel(context, model); tick++ },
                        onResume = { ModelManager.resume(context, model); tick++ },
                        onDelete = { work -> deleting = model to work },
                    )
                }
            }
        }
    }

    asking?.let { model ->
        DownloadDialog(
            model, profile,
            onDownload = { wifiOnly ->
                asking = null
                ModelManager.start(context, model, wifiOnly)
                tick++
            },
            onDismiss = { asking = null },
        )
    }
    deleting?.let { (model, work) ->
        DeleteDialog(
            title = tr("Delete ${model.title}?", "${model.title}을(를) 삭제할까요?"),
            body = if (model.purpose == ModelPurpose.LLM && ModelManager.isReady(context, model)) {
                tr(
                    "The local model stops working until you download or choose one again.",
                    "모델을 다시 내려받거나 고를 때까지 로컬 모델을 쓸 수 없어요.",
                )
            } else if (model.archive != null && ModelManager.isReady(context, model)) {
                tr(
                    "Voice then goes back to the system's voice services, or stays off while Only local voice is on.",
                    "그러면 음성은 시스템 음성 서비스로 돌아가요. 휴대폰 음성만 사용이 켜져 있으면 꺼진 채로 있어요.",
                )
            } else {
                tr("What was downloaded so far is removed.", "지금까지 내려받은 내용을 지워요.")
            },
            confirm = tr("Delete", "삭제"),
            onConfirm = {
                deleting = null
                scope.launch {
                    ModelManager.delete(context, model, work)
                    tick++
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun PhoneCard(profile: DeviceProfile, recommended: CatalogModel?, warnings: List<FitWarning>) {
    val c = pu
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.line, shape).padding(14.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(tr("This phone", "이 휴대폰"), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.text)
        Text(
            tr(
                "Memory ${profile.ramGb} GB · ${gb(profile.freeBytes)} free · ${profile.abis.firstOrNull().orEmpty()} · Android ${Build.VERSION.RELEASE}",
                "메모리 ${profile.ramGb}GB · 여유 공간 ${gb(profile.freeBytes)} · ${profile.abis.firstOrNull().orEmpty()} · Android ${Build.VERSION.RELEASE}",
            ),
            fontSize = 13.sp, color = c.textSub,
        )
        recommended?.let {
            Text(tr("Recommended: ${it.title}", "추천: ${it.title}"), fontSize = 14.sp, color = c.text)
        }
        recommended?.let { m -> for (w in warnings) Text(warningText(w, m, profile), fontSize = 13.sp, lineHeight = 19.sp, color = c.danger) }
    }
}

@Composable
private fun ModelCard(
    model: CatalogModel,
    profile: DeviceProfile,
    recommended: Boolean,
    tick: Int,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onDelete: (WorkSnapshot?) -> Unit,
) {
    val c = pu
    val context = LocalContext.current
    val workFlow = remember(model.id) { ModelManager.work(context, model) }
    val work by workFlow.collectAsState(initial = null)
    val status = remember(work, tick) { ModelManager.status(context, model, work) }
    val warnings = remember(profile) { profile.fit(model).warnings }

    // GOLOS K39: a download whose part file has not grown for a minute is said to have stopped, with "Continue".
    val downloading = status is ModelStatus.Downloading
    var stalled by remember(model.id) { mutableStateOf(false) }
    LaunchedEffect(model.id, downloading, tick) {
        stalled = false
        if (!downloading) return@LaunchedEffect
        val watch = StallWatch()
        while (true) {
            val size = withContext(Dispatchers.IO) { ModelManager.downloader(context).partBytes(model) }
            stalled = watch.stalled(size, SystemClock.elapsedRealtime())
            delay(StallWatch.POLL_MS)
        }
    }

    // The spoken line: changes on a new phase, and while running only at every 10 %.
    val steps = remember(model.id) { ProgressSteps(10) }
    var spoken by remember(model.id) { mutableStateOf(statusText(model, status, null)) }
    LaunchedEffect(status) {
        val running = (status as? ModelStatus.Downloading)?.percent ?: (status as? ModelStatus.Verifying)?.percent
        if (running == null) {
            steps.reset()
            spoken = statusText(model, status, null)
        } else {
            steps.next(running)?.let { spoken = statusText(model, status, it) }
        }
    }

    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, if (recommended) c.primary else c.line, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(model.title, Modifier.semantics { heading() }, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = c.text)
            if (recommended) Text(tr("Recommended for this phone", "이 휴대폰에 추천"), fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = c.primary)
            Text(details(model), fontSize = 13.sp, color = c.textSub)
            note(model)?.let { Text(it, fontSize = 13.sp, color = c.textSub) }
            if (model.downloadable) for (w in warnings) Text(warningText(w, model, profile), fontSize = 13.sp, lineHeight = 19.sp, color = c.danger)
        }
        Text(
            if (stalled && downloading) STALLED else spoken,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            fontSize = 13.5.sp, lineHeight = 19.sp,
            color = if (status is ModelStatus.Failed) c.danger else c.text2,
        )
        val fraction = when (status) {
            is ModelStatus.Downloading -> status.percent / 100f
            is ModelStatus.Verifying -> status.percent / 100f
            is ModelStatus.Waiting -> status.percent / 100f
            else -> null
        }
        if (fraction != null) {
            // Visual only: the live status line above says the same in 10 % steps.
            Box(Modifier.fillMaxWidth().height(6.dp).background(c.line, RoundedCornerShape(3.dp)).clearAndSetSemantics {}) {
                Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(c.primary, RoundedCornerShape(3.dp)))
            }
        }
        val size = model.sizeBytes?.let { gb(it) }.orEmpty()
        when (status) {
            ModelStatus.Unavailable -> Unit
            is ModelStatus.NotDownloaded, is ModelStatus.Failed -> {
                val label = if (status is ModelStatus.Failed) tr("Try again", "다시 시도") else tr("Download", "다운로드")
                PuButton(
                    label, onDownload,
                    Modifier.fillMaxWidth().semantics { contentDescription = "$label ${model.title}, $size" },
                    kind = if (recommended) ButtonKind.PRIMARY else ButtonKind.OUTLINE,
                )
                val part = (status as? ModelStatus.NotDownloaded)?.partPercent ?: (status as? ModelStatus.Failed)?.partPercent ?: 0
                if (part > 0 || status is ModelStatus.Failed) {
                    DeleteButton(model, tr("Delete the downloaded part", "내려받은 부분 삭제")) { onDelete(work) }
                }
            }
            is ModelStatus.Waiting, is ModelStatus.Downloading, is ModelStatus.Verifying -> {
                if (stalled && status is ModelStatus.Downloading) {
                    Text(resumeNote(status.percent), fontSize = 13.sp, lineHeight = 19.sp, color = c.textSub)
                    val resume = tr("Continue", "계속")
                    PuButton(
                        resume, { stalled = false; onResume() },
                        Modifier.fillMaxWidth().semantics { contentDescription = tr("Continue downloading ${model.title}", "${model.title} 이어서 내려받기") },
                        kind = ButtonKind.PRIMARY,
                    )
                }
                val label = tr("Cancel download", "다운로드 취소")
                PuButton(
                    label, onCancel,
                    Modifier.fillMaxWidth().semantics { contentDescription = tr("Cancel downloading ${model.title}", "${model.title} 다운로드 취소") },
                    kind = ButtonKind.OUTLINE,
                )
            }
            ModelStatus.Ready -> DeleteButton(model, tr("Delete", "삭제")) { onDelete(work) }
        }
    }
}

@Composable
private fun DeleteButton(model: CatalogModel, label: String, onClick: () -> Unit) {
    PuButton(
        label, onClick,
        Modifier.fillMaxWidth().semantics { contentDescription = "$label: ${model.title}" },
        kind = ButtonKind.DANGER,
    )
}

/** The consent dialog: size, source, license, what is sent, Wi-Fi only unless mobile data is allowed. */
@Composable
internal fun DownloadDialog(model: CatalogModel, profile: DeviceProfile, onDownload: (wifiOnly: Boolean) -> Unit, onDismiss: () -> Unit) {
    val c = pu
    var mobile by remember { mutableStateOf(false) }
    val warnings = remember(profile) { profile.fit(model).warnings }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(tr("Download ${model.title}?", "${model.title}을(를) 내려받을까요?"), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Size: ${gb(model.sizeBytes ?: 0)}", "크기: ${gb(model.sizeBytes ?: 0)}"), fontSize = 14.5.sp, color = c.text2)
                Text(tr("Source: ${sourceOf(model)}", "출처: ${sourceOf(model)}"), fontSize = 14.5.sp, color = c.text2)
                model.license?.let { Text(tr("License: $it", "라이선스: $it"), fontSize = 14.5.sp, color = c.text2) }
                if (model.licenseRestricted) LicenseNote(model)
                Text(
                    tr(
                        "Only the file's address is sent: nothing about you or this phone. After downloading, the file is checked (SHA-256); a damaged file is deleted.",
                        "파일 주소만 보내고 나나 휴대폰에 대한 정보는 보내지 않아요. 내려받은 뒤 파일을 확인(SHA-256)하고, 손상된 파일은 지워요.",
                    ),
                    fontSize = 14.sp, lineHeight = 20.sp, color = c.text2,
                )
                if (model.purpose == ModelPurpose.LLM) {
                    Text(
                        tr("When ready it becomes the local model, replacing the current one.", "준비되면 지금 모델 대신 로컬 모델로 연결돼요."),
                        fontSize = 14.sp, lineHeight = 20.sp, color = c.text2,
                    )
                }
                if (model.archive != null) {
                    Text(
                        tr(
                            "The archive is checked, unpacked on the phone (${gb(model.archive.unpackedBytes)}) and then deleted.",
                            "압축 파일을 확인하고 휴대폰에 풀어서(${gb(model.archive.unpackedBytes)}) 지워요.",
                        ),
                        fontSize = 14.sp, lineHeight = 20.sp, color = c.text2,
                    )
                }
                if (model.purpose == ModelPurpose.SPEECH_TO_TEXT) {
                    Text(
                        tr(
                            "It replaces the other speech recognition model of this language, if one is installed.",
                            "같은 언어의 다른 음성 인식 모델이 있으면 그 모델을 대신해요.",
                        ),
                        fontSize = 14.sp, lineHeight = 20.sp, color = c.text2,
                    )
                }
                for (w in warnings) Text(warningText(w, model, profile), fontSize = 14.sp, lineHeight = 20.sp, color = c.danger)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Allow mobile data", "모바일 데이터 허용"), fontSize = 15.sp, color = c.text)
                        Text(tr("Off: waits for Wi-Fi", "꺼짐: Wi-Fi를 기다려요"), fontSize = 12.sp, color = c.textSub)
                    }
                    PuSwitch(mobile, { mobile = it }, tr("Allow mobile data", "모바일 데이터 허용"))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDownload(!mobile) }) { Text(tr("Download", "다운로드"), color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("Cancel", "취소"), color = c.text, fontSize = 15.sp) }
        },
    )
}

/** For a license with limits on use (OpenRAIL-M): what that means in one line, and a link to its text. */
@Composable
private fun LicenseNote(model: CatalogModel) {
    val c = pu
    val uri = LocalUriHandler.current
    Text(
        tr("An open license with restrictions on how the model may be used.", "모델을 쓰는 방식에 제한이 있는 공개 라이선스예요."),
        fontSize = 14.sp, lineHeight = 20.sp, color = c.text2,
    )
    model.licenseUrl?.let { url ->
        val label = tr("Read the license", "라이선스 읽기")
        TextButton(
            onClick = { runCatching { uri.openUri(url) } },
            modifier = Modifier.semantics { contentDescription = "$label: ${model.license.orEmpty()}" },
        ) { Text(label, color = c.primary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium) }
    }
}

/** The status line; [step] is the 10 % step to say while running (null: the current value). */
internal fun statusText(model: CatalogModel, status: ModelStatus, step: Int?): String = when (status) {
    ModelStatus.Unavailable -> tr("Not available yet: the file details are not filled in", "아직 받을 수 없어요: 파일 정보가 없어요")
    is ModelStatus.NotDownloaded ->
        if (status.partPercent > 0) tr("Paused at ${status.partPercent}%", "${status.partPercent}%에서 멈춤") else tr("Not downloaded", "내려받지 않음")
    is ModelStatus.Waiting -> {
        val wait = if (status.wifiOnly) tr("Waiting for Wi-Fi", "Wi-Fi를 기다리는 중") else tr("Waiting for the network", "네트워크를 기다리는 중")
        if (status.percent > 0) wait + tr(", ${status.percent}% downloaded", ", ${status.percent}% 받음") else wait
    }
    is ModelStatus.Downloading -> tr("Downloading ${model.title}: ${step ?: status.percent}%", "${model.title} 내려받는 중: ${step ?: status.percent}%")
    is ModelStatus.Verifying -> tr("Checking the file: ${step ?: status.percent}%", "파일 확인 중: ${step ?: status.percent}%")
    ModelStatus.Ready -> when (model.purpose) {
        ModelPurpose.LLM -> tr("Ready: connected as the local model", "준비됨: 로컬 모델로 연결됨")
        ModelPurpose.SPEECH_TO_TEXT -> tr("Ready: used for voice input", "준비됨: 음성 입력에 써요")
        ModelPurpose.TEXT_TO_SPEECH -> tr("Ready: used for reading aloud", "준비됨: 소리 내어 읽기에 써요")
    }
    is ModelStatus.Failed -> failureText(status.code)
}

/** GOLOS K39: the status line of a download whose file has not grown for a minute. */
internal val STALLED: String
    get() = tr("The download stopped — check Wi-Fi", "다운로드가 멈췄어요 — Wi-Fi를 확인하세요")

/** What "Continue" does, honestly: from where it stopped if the server allows, else from the start. */
internal fun resumeNote(percent: Int): String = tr(
    "Continue picks up from $percent%. If the server does not support resuming, the download starts over. The file is checked (SHA-256) either way.",
    "계속을 누르면 $percent%부터 이어서 받아요. 서버가 이어받기를 지원하지 않으면 처음부터 다시 받아요. 어느 쪽이든 파일을 확인해요 (SHA-256).",
)

private fun failureText(code: String): String = when (code) {
    ModelDownloader.NO_SPACE -> tr("Not downloaded: not enough free space", "내려받지 못했어요: 여유 공간이 부족해요")
    ModelDownloader.CHECKSUM -> tr("The file was damaged and has been deleted. Try again.", "파일이 손상되어 지웠어요. 다시 시도해 주세요.")
    ModelDownloader.WRONG_SIZE -> tr("The file on the server is not the expected one; nothing was connected.", "서버의 파일이 예상과 달라요. 연결하지 않았어요.")
    ModelDownloader.BAD_SOURCE -> tr("The download went to an unexpected address and was stopped.", "예상하지 못한 주소로 이동해서 다운로드를 멈췄어요.")
    ModelDownloader.HTTP -> tr("The server refused the download. Try again later.", "서버가 다운로드를 거부했어요. 나중에 다시 시도해 주세요.")
    ModelDownloader.NETWORK -> tr("No connection. Try again later.", "연결이 없어요. 나중에 다시 시도해 주세요.")
    ModelDownloader.NOT_DOWNLOADABLE -> tr("This model cannot be downloaded yet.", "이 모델은 아직 내려받을 수 없어요.")
    ModelDownloader.BAD_ARCHIVE -> tr("The archive was damaged or unsafe and has been deleted; nothing was installed.", "압축 파일이 손상됐거나 안전하지 않아서 지웠어요. 설치하지 않았어요.")
    else -> tr("The download failed.", "다운로드에 실패했어요.")
}

private fun warningText(w: FitWarning, model: CatalogModel, profile: DeviceProfile): String = when (w) {
    FitWarning.LOW_MEMORY -> tr(
        "This phone has ${profile.ramGb} GB of memory; the model is meant for ${model.minRamGb} GB or more. It may work slowly or not start.",
        "이 휴대폰의 메모리는 ${profile.ramGb}GB이고 모델은 ${model.minRamGb}GB 이상용이에요. 느리거나 실행되지 않을 수 있어요.",
    )
    FitWarning.NOT_ENOUGH_SPACE -> tr(
        "Not enough free space: the model needs ${gb((model.sizeBytes ?: 0) + DeviceProfile.SPARE_BYTES)}, ${gb(profile.freeBytes)} is free.",
        "여유 공간이 부족해요: 모델에 ${gb((model.sizeBytes ?: 0) + DeviceProfile.SPARE_BYTES)} 필요하고 ${gb(profile.freeBytes)} 남아 있어요.",
    )
    FitWarning.UNSUPPORTED_ABI -> tr(
        "The model engine may not support this phone's processor (${profile.abis.firstOrNull().orEmpty()}).",
        "모델 엔진이 이 휴대폰의 프로세서(${profile.abis.firstOrNull().orEmpty()})를 지원하지 않을 수 있어요.",
    )
    FitWarning.OLD_ANDROID -> tr("This Android version is too old for the model.", "이 Android 버전은 모델에 너무 오래됐어요.")
}

private fun details(model: CatalogModel): String {
    val parts = mutableListOf<String>()
    model.sizeBytes?.let { parts += gb(it) }
    parts += model.languages.joinToString(", ") { languageName(it) }
    model.license?.let { parts += it }
    return parts.joinToString(" · ")
}

private fun note(model: CatalogModel): String? = when (model.id) {
    ModelCatalog.GEMMA4_E2B.id -> tr("Faster. For phones with 8 GB of memory or more.", "더 빨라요. 메모리 8GB 이상인 휴대폰용이에요.")
    ModelCatalog.GEMMA4_E4B.id -> tr("Smarter but slower. For phones with 12 GB of memory or more.", "더 똑똑하지만 느려요. 메모리 12GB 이상인 휴대폰용이에요.")
    ModelCatalog.STT_VOSK_RU.id -> tr("The main choice: small and fast. Writes lowercase text without punctuation.", "기본 선택: 작고 빨라요. 구두점 없이 소문자로 적어요.")
    ModelCatalog.STT_TONE_RU.id -> tr("More accurate, but larger and slower than Vosk.", "Vosk보다 정확하지만 더 크고 느려요.")
    ModelCatalog.STT_GIGAAM_RU.id -> tr(
        "Accurate: about half the mistakes of Vosk. Vosk shows the words as you speak, then GigaAM hears the whole phrase again. Needs Vosk or T-one. For phones with 8 GB of memory or more.",
        "정확해요: Vosk보다 실수가 절반쯤이에요. 말하는 동안 Vosk가 글자를 보여 주고, 그다음 GigaAM이 문장 전체를 다시 들어요. Vosk나 T-one이 필요해요. 메모리 8GB 이상인 휴대폰용이에요.",
    )
    ModelCatalog.TTS_SUPERTONIC.id -> tr("Speaks 31 languages, including Russian, Ukrainian, Bulgarian, Spanish and English.", "러시아어, 우크라이나어, 불가리아어, 스페인어, 영어 등 31개 언어로 말해요.")
    else -> if (!model.downloadable) tr("Will be added in a later version.", "다음 버전에서 추가돼요.") else null
}

private fun languageName(code: String): String = when (code) {
    ModelCatalog.ANY_LANGUAGE -> tr("Many languages, including Russian", "러시아어를 포함한 여러 언어")
    "ru" -> tr("Russian", "러시아어")
    "en" -> tr("English", "영어")
    "ko" -> tr("Korean", "한국어")
    else -> code
}

/** "Hugging Face, litert-community/gemma-4-E2B-it-litert-lm" or "GitHub, k2-fsa/sherpa-onnx" from the model's address. */
private fun sourceOf(model: CatalogModel): String {
    val url = model.url.orEmpty()
    return if ("://github.com/" in url) {
        "GitHub, " + url.substringAfter("://github.com/").substringBefore("/releases/")
    } else {
        "Hugging Face, " + url.substringAfter(".co/", "").substringBefore("/resolve/").ifEmpty { url }
    }
}

/** "2.59 GB"; under a gigabyte in MB ("24 MB"), so a voice model does not read "0.02 GB". */
private fun gb(bytes: Long): String = com.phoneuse.model.manager.ModelSizes.format(bytes)
