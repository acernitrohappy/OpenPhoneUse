package com.phoneuse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.phoneuse.agent.skills.SkillBook
import com.phoneuse.agent.skills.SkillBooks
import com.phoneuse.i18n.tr
import com.phoneuse.ui.theme.IconBtn
import com.phoneuse.ui.theme.PuIcons
import com.phoneuse.ui.theme.pu

/**
 * GOLOS K59 (K64 groundwork): Settings › Skills. The built-in skills, and the ones the user kept with «запомни как
 * навык …», each with its delete button. Nothing is added here: a skill is kept only on the user's own words.
 */
@Composable
internal fun SkillsPage(onBack: () -> Unit, modifier: Modifier) {
    val c = pu
    val book = SkillBooks.of(LocalContext.current)
    var saved by remember { mutableStateOf(book.saved()) }
    Column(modifier.fillMaxSize().background(c.bg)) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(PuIcons.Back, tr("Back", "뒤로"), onBack)
            Text(tr("Skills", "스킬"), Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.width(44.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        ) {
            Text(
                tr(
                    "A skill is a known path the phone goes through without the model. To keep one, say «watch and learn» and show it by hand, or let Lucirion Voice do the task; then say «remember as <phrase>». Say the phrase to repeat it. Sending, calls and payments still ask on a card.",
                    "스킬은 모델 없이 휴대폰이 따라가는 알려진 경로예요. 저장하려면 «보고 배워»라고 말하고 직접 보여 주거나 작업을 시킨 뒤 «<문구>로 기억해»라고 말해 주세요. 다시 하려면 그 문구를 말해 주세요. 보내기, 전화, 결제는 여전히 카드로 물어봐요.",
                ),
                Modifier.padding(horizontal = 6.dp, vertical = 4.dp), fontSize = 12.5.sp, lineHeight = 18.sp, color = c.textSub,
            )
            Text(tr("Built in", "기본"), Modifier.padding(start = 6.dp, top = 18.dp, bottom = 6.dp), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = c.textSub)
            for (skill in book.builtins()) {
                Text(SkillBook.Builtin.shown(skill.id), Modifier.padding(horizontal = 6.dp, vertical = 6.dp), fontSize = 15.sp, color = c.text)
            }
            Text(tr("Yours", "내 스킬"), Modifier.padding(start = 6.dp, top = 18.dp, bottom = 6.dp), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = c.textSub)
            if (saved.isEmpty()) {
                Text(tr("None yet.", "아직 없어요."), Modifier.padding(horizontal = 6.dp, vertical = 6.dp), fontSize = 14.sp, color = c.textSub)
            }
            for (skill in saved) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(skill.title, fontSize = 15.sp, color = c.text)
                        Text(tr("Steps: ${skill.steps.size}", "단계: ${skill.steps.size}"), fontSize = 12.5.sp, color = c.textSub)
                    }
                    TextButton(onClick = {
                        book.delete(skill.title)
                        saved = book.saved()
                    }) { Text(tr("Delete", "삭제")) }
                }
            }
        }
    }
}
