package com.phoneuse.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.app.BrainFix
import com.phoneuse.app.BrainProblem
import com.phoneuse.ui.theme.ButtonKind
import com.phoneuse.ui.theme.PuButton
import com.phoneuse.ui.theme.pu
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * GOLOS K39: the buttons that fix a brain that is not ready (the home screen's banner, the chat's button under a "not
 * done" reply) ask MainActivity here, which opens the model manager or Settings.
 */
object BrainFixRequests {
    private val flow = MutableSharedFlow<BrainFix>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val requests: SharedFlow<BrainFix> get() = flow

    fun request(fix: BrainFix) {
        flow.tryEmit(fix)
    }
}

/**
 * GOLOS K39: above the mic while the brain is not ready, with its button. GOLOS K92: without a neural network it says that
 * the simple commands work ([quickWorks]) and what the network would add; a complex task still gets the reason. The text
 * is a polite live region, so TalkBack reads a change (a download's percent moves in [BrainProblem.text]).
 */
@Composable
fun BrainBanner(problem: BrainProblem, onFix: (BrainFix) -> Unit, modifier: Modifier = Modifier, quickWorks: Boolean = true) {
    val c = pu
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.accentSoft)
            .border(1.dp, c.accentBorder, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            problem.banner(quickWorks),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = c.accentText,
        )
        PuButton(problem.button, { onFix(problem.fix) }, Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY)
    }
}
