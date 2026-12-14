package com.phoneuse.ui.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.AppGraph
import com.phoneuse.app.PcBrain
import com.phoneuse.app.ThemeMode
import com.phoneuse.i18n.tr
import com.phoneuse.pc.PcAddress
import com.phoneuse.pc.PcLink
import com.phoneuse.pc.PcPairLinkGate
import com.phoneuse.pc.PcPairResult
import com.phoneuse.pc.PcPairing
import com.phoneuse.pc.PcTrust
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PhoneUseTheme
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.isDark
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.launch

/**
 * GOLOS K79: a golos-pc://pair link tapped outside the app (the owner sent ГОЛОС ПК's link to himself in a messenger).
 * Any app or web page can open such a link, so this only asks: "Connect to the computer 192.168.0.108?" — nothing is
 * paired, stored or sent until the owner taps Connect ([PcPairLinkGate]). The link is not logged and not kept.
 */
class PcPairLinkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gate = PcPairLinkGate(intent?.dataString)
        // The link carries the code: it is not left in this activity's intent for a later recreation to replay.
        intent?.data = null
        setContent {
            val theme by AppGraph.themeMode.collectAsState()
            PhoneUseTheme(isDark(theme ?: ThemeMode.SYSTEM)) {
                PairLinkSheet(gate, onDone = ::finish)
            }
        }
    }
}

@Composable
private fun PairLinkSheet(gate: PcPairLinkGate, onDone: () -> Unit) {
    val c = pu
    val scope = rememberCoroutineScope()
    val link = remember { gate.pending }
    var current by remember { mutableStateOf<PcPairing?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    // K80: the pairing just made, while "Trust this computer?" waits for the owner's answer.
    var trustAsk by remember { mutableStateOf<PcPairing?>(null) }
    LaunchedEffect(Unit) { current = PcBrain.load(AppGraph.settings) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(20.dp).widthIn(max = 480.dp).fillMaxWidth()
                .background(c.surface, RoundedCornerShape(18.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(PcBrain.LABEL, fontSize = 13.sp, color = c.textSub)
            when {
                link == null -> {
                    Text(PcBrainText.link(gate.parsed), fontSize = 15.sp, color = c.text)
                    PuButton(tr("Close", "닫기"), onDone, Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE)
                }
                result != null -> {
                    Text(result.orEmpty(), fontSize = 15.sp, lineHeight = 21.sp, color = c.text)
                    val asking = trustAsk
                    if (asking != null) {
                        PcTrustQuestion { yes ->
                            trustAsk = null
                            scope.launch {
                                if (yes) PcBrain.save(AppGraph.settings, PcTrust.set(asking, true))
                                result = result.orEmpty() + "\n" + PcBrainText.trustAnswered(yes)
                            }
                        }
                    } else {
                        PuButton(tr("Done", "완료"), onDone, Modifier.fillMaxWidth())
                    }
                }
                else -> {
                    Text(
                        tr("Connect to the computer ", "이 컴퓨터에 연결할까요: ") + link.shownAddress + "?",
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.text,
                    )
                    Text(
                        tr(
                            "This link pairs Lucirion Voice with Lucirion Voice PC. Connect only if you opened the QR code or the link on your own computer just now.",
                            "이 링크는 Lucirion Voice를 Lucirion Voice PC와 연결해요. 방금 내 컴퓨터에서 QR 코드나 링크를 연 경우에만 연결하세요.",
                        ),
                        fontSize = 13.sp, lineHeight = 19.sp, color = c.textSub,
                    )
                    current?.let { p ->
                        if (p.base !in link.addresses.map { it.base }) {
                            Text(
                                tr("It replaces the computer connected now: ", "지금 연결된 컴퓨터를 바꿔요: ") + PcAddress.shown(p.base),
                                fontSize = 13.sp, lineHeight = 19.sp, color = c.accentText,
                            )
                        }
                    }
                    Text(PcBrainText.QR_SECRET, fontSize = 12.sp, lineHeight = 17.sp, color = c.textSub)
                    PuButton(
                        tr("Connect", "연결"),
                        {
                            val confirmed = gate.confirm() ?: return@PuButton
                            busy = true
                            scope.launch {
                                val r = pairFromLink(confirmed, PcLink(AppGraph.http), AppGraph.settings)
                                if (r is PcPairResult.Paired) trustAsk = r.pairing
                                result = PcBrainText.pair(r) + if (r is PcPairResult.Paired) {
                                    "\n" + tr("Next: Settings → My computer → Check connection.", "다음: 설정 → 내 컴퓨터 → 연결 확인.")
                                } else {
                                    ""
                                }
                                busy = false
                            }
                        },
                        Modifier.fillMaxWidth(), enabled = !busy, loading = busy,
                    )
                    PuButton(
                        tr("Cancel", "취소"),
                        {
                            gate.decline()
                            onDone()
                        },
                        Modifier.fillMaxWidth(), kind = ButtonKind.OUTLINE, enabled = !busy,
                    )
                }
            }
        }
    }
}
