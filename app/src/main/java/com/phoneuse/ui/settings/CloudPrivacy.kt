package com.phoneuse.ui.settings

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.i18n.tr
import com.phoneuse.ui.theme.pu

/** The words of Settings › Privacy › "Allow the cloud model" (GOLOS K08) and of the warning before it turns on. */
object CloudPrivacyText {
    val TITLE: String get() = tr("Allow the cloud model", "클라우드 모델 허용")

    val SUBTITLE: String
        get() = tr(
            "Off: tasks run only on the local model. On: a task sends your request and the screen to the provider's servers, and notifications, messages, contacts, calendar, files or memory only after you confirm. Background features stay on the phone either way",
            "끄면 작업은 로컬 모델에서만 실행돼요. 켜면 작업이 요청과 화면을 제공사 서버로 보내고, 알림·메시지·연락처·캘린더·파일·기억은 확인을 받은 뒤에만 보내요. 백그라운드 기능은 어느 쪽이든 휴대폰에서만 돌아가요",
        )

    val WARNING_TITLE: String get() = tr("Allow the cloud model?", "클라우드 모델을 허용할까요?")

    val WARNING: String
        get() = tr(
            "Your requests and what is on the screen while a task runs will go to the servers of the model provider (OpenAI, Anthropic, Google, xAI or the server you set), and so will notifications, messages, contacts, calendar, files and memory each time you confirm it on a card. The provider's own rules apply to what it gets. Background features (notification analysis, the widget brief, side-button suggestions, the weather line, routines started by notifications) still run only on the local model.",
            "작업하는 동안의 요청과 화면 내용이 모델 제공사(OpenAI, Anthropic, Google, xAI 또는 설정한 서버)의 서버로 가요. 알림·메시지·연락처·캘린더·파일·기억도 카드에서 확인할 때마다 보내져요. 보낸 내용에는 제공사의 정책이 적용돼요. 백그라운드 기능(알림 분석, 위젯 브리핑, 측면 버튼 제안, 날씨, 알림으로 시작되는 루틴)은 계속 로컬 모델에서만 실행돼요.",
        )

    val ALLOW: String get() = tr("Allow the cloud", "클라우드 허용")

    /** Settings "Analyze notification content" while a cloud provider is chosen. */
    val UNDERSTAND_LOCAL_ONLY: String
        get() = tr(
            "Sorts payments, parcels and messages that need a reply, only with the local model on this phone. With a cloud provider no notification text is sent.",
            "결제, 택배, 답장할 메시지를 정리해요. 이 휴대폰의 로컬 모델에서만 실행되고, 클라우드 제공사로는 알림 내용을 보내지 않아요.",
        )
}

/** The warning shown before "Allow the cloud model" turns on; turning it off needs none. */
@Composable
fun CloudConsentDialog(onAllow: () -> Unit, onDismiss: () -> Unit) {
    val c = pu
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(CloudPrivacyText.WARNING_TITLE, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.text) },
        text = { Text(CloudPrivacyText.WARNING, fontSize = 14.5.sp, lineHeight = 21.sp, color = c.text2) },
        confirmButton = {
            TextButton(onClick = onAllow) { Text(CloudPrivacyText.ALLOW, color = c.danger, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("Cancel", "취소"), color = c.text, fontSize = 15.sp) }
        },
    )
}
