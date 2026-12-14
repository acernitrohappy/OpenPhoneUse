package com.phoneuse.ui.settings

import com.phoneuse.i18n.tr
import com.phoneuse.pc.PcAddress
import com.phoneuse.pc.PcCheck
import com.phoneuse.pc.PcPairLink
import com.phoneuse.pc.PcPairResult

/** The screen's result lines (plain functions, so the unit tests read them). */
internal object PcBrainText {
    val BAD_ADDRESS: String
        get() = tr("Type the address the computer shows, like 192.168.1.20:11500", "컴퓨터에 나온 주소를 입력하세요. 예: 192.168.1.20:11500")

    val PUBLIC_ADDRESS: String
        get() = tr(
            "This is not a home network address. Lucirion Voice talks to the computer only on your Wi-Fi (192.168.…, 10.…, 172.16–31.…).",
            "집 네트워크 주소가 아니에요. Lucirion Voice는 Wi-Fi 안에서만 컴퓨터와 연결해요(192.168.…, 10.…, 172.16–31.…).",
        )

    val CLOUD_OFF_HINT: String
        get() = tr(
            "For privacy the computer counts as a server: tasks use it only with \"Allow the cloud model\" on (Settings → Privacy). Personal data is still asked for card by card.",
            "개인정보 보호를 위해 컴퓨터는 서버로 취급돼요. 설정 → 개인정보에서 '클라우드 모델 허용'을 켜야 작업에 써요. 개인 데이터는 여전히 카드로 하나씩 물어봐요.",
        )

    /** GOLOS K80: the owner's one question after pairing (and before the switch "Trust my computer" goes on). */
    val TRUST_QUESTION: String
        get() = tr(
            "Trust this computer: send it what is on the screen without asking every time?",
            "이 컴퓨터를 신뢰할까요? 매번 묻지 않고 화면 내용을 보낼까요?",
        )

    val TRUST_DETAILS: String
        get() = tr(
            "Only the screens of ordinary apps, messengers included: the computer is yours and on your Wi-Fi. Never: banking and payment apps, password managers, text messages, the notification shade, screens with password or code fields. Calls, messages, payments and deletions are still confirmed every time. A new certificate or pairing code on the computer ends the trust.",
            "메신저를 포함한 일반 앱 화면만 보내요. 컴퓨터는 내 것이고 내 Wi-Fi에 있어요. 은행·결제 앱, 비밀번호 관리자, 문자, 알림창, 비밀번호·코드 입력 화면은 절대 보내지 않아요. 전화, 메시지, 결제, 삭제는 여전히 매번 확인해요. 컴퓨터의 인증서나 페어링 코드가 바뀌면 신뢰가 끝나요.",
        )

    val TRUST_YES: String
        get() = tr("Yes, trust", "네, 신뢰해요")

    val TRUST_NO: String
        get() = tr("No, ask every time", "아니요, 매번 물어보세요")

    val TRUST_SWITCH: String
        get() = tr("Trust my computer", "내 컴퓨터 신뢰")

    fun trustSubtitle(on: Boolean): String = if (on) {
        tr("Screens go without asking; never banks, passwords, codes, text messages", "화면을 묻지 않고 보내요. 은행, 비밀번호, 코드, 문자는 절대 안 보내요")
    } else {
        tr("Each app's screen is asked for on a card", "앱마다 화면을 카드로 물어봐요")
    }

    fun trustAnswered(yes: Boolean): String = if (yes) {
        tr("The computer is trusted: screens go to it without a card. Turn it off any time: Trust my computer.", "컴퓨터를 신뢰해요. 화면을 카드 없이 보내요. 언제든 '내 컴퓨터 신뢰'에서 끌 수 있어요.")
    } else {
        tr("Each app's screen will be asked for on a card.", "앱마다 화면을 카드로 물어볼게요.")
    }

    /** Settings › "Screen content sent to the model": the computer's own line. */
    val SCREEN_NOTE_PC: String
        get() = tr(
            "My computer: with \"Trust my computer\" on, the screens of ordinary apps go to it without a card; banking and payment apps, password managers, text messages, the notification shade and screens with password or code fields never go. Without the trust each app is asked for on a card.",
            "내 컴퓨터: '내 컴퓨터 신뢰'를 켜면 일반 앱 화면을 카드 없이 보내요. 은행·결제 앱, 비밀번호 관리자, 문자, 알림창, 비밀번호·코드 입력 화면은 절대 보내지 않아요. 신뢰하지 않으면 앱마다 카드로 물어봐요.",
        )

    fun pair(r: PcPairResult): String = when (r) {
        is PcPairResult.Paired -> tr("Connected: ", "연결됨: ") + PcAddress.shown(r.pairing.base) + " · " + r.pairing.model +
            (if (r.health?.ollamaUp == false) "\n" + tr("Ollama is not running on the computer", "컴퓨터에서 Ollama가 실행 중이 아니에요") else "")
        PcPairResult.BadCode -> tr("The code has 20 letters and digits, like ABCD-EFGH-JKMN-PQRS-TUVW", "코드는 글자와 숫자 20자예요. 예: ABCD-EFGH-JKMN-PQRS-TUVW")
        PcPairResult.WrongCode -> tr("Wrong code: check it against the computer's window", "코드가 맞지 않아요. 컴퓨터 창의 코드와 비교해 주세요")
        PcPairResult.NotGolos -> tr("Something answered at this address, but not Lucirion Voice PC", "이 주소에서 응답이 왔지만 Lucirion Voice PC가 아니에요")
        is PcPairResult.Unreachable -> NO_ANSWER
        PcPairResult.WrongCertificate -> tr(
            "Not connected: the computer at this address is not the one in the QR code (another certificate). Open a new QR code on your computer: golos-pc.bat qr",
            "연결하지 않았어요. 이 주소의 컴퓨터가 QR 코드의 컴퓨터가 아니에요(다른 인증서). 컴퓨터에서 새 QR 코드를 여세요: golos-pc.bat qr",
        )
    }

    /** K79: why a scanned, tapped or pasted link was not taken. */
    fun link(p: PcPairLink.Parsed): String = when (p) {
        is PcPairLink.Parsed.Ok -> connectingTo(p.link)
        PcPairLink.Parsed.NotALink -> tr("This is not a Lucirion Voice PC pairing link (it starts with golos-pc://pair)", "Lucirion Voice PC 페어링 링크가 아니에요(golos-pc://pair로 시작해요)")
        PcPairLink.Parsed.Unsupported -> tr("This link is from a newer Lucirion Voice PC: update Lucirion Voice on the phone", "더 새로운 Lucirion Voice PC의 링크예요. 휴대폰의 Lucirion Voice를 업데이트하세요")
        PcPairLink.Parsed.NoAddress -> tr("The link has no computer address: connect the computer to Wi-Fi and open a new QR code", "링크에 컴퓨터 주소가 없어요. 컴퓨터를 Wi-Fi에 연결하고 새 QR 코드를 여세요")
        PcPairLink.Parsed.PublicAddress -> PUBLIC_ADDRESS
        PcPairLink.Parsed.BadAddress -> tr("The link has a broken computer address", "링크의 컴퓨터 주소가 잘못됐어요")
        PcPairLink.Parsed.BadCode -> tr("The link has no valid pairing code", "링크에 올바른 페어링 코드가 없어요")
        PcPairLink.Parsed.BadFingerprint -> tr("The link has no valid certificate fingerprint", "링크에 올바른 인증서 지문이 없어요")
    }

    fun connectingTo(link: PcPairLink.Link): String = tr("Connecting to ", "연결하는 중: ") + link.shownAddress + "…"

    val QR_SECRET: String
        get() = tr(
            "Never show the QR code or the link to anyone: they carry the pairing code.",
            "QR 코드와 링크를 누구에게도 보여주지 마세요. 페어링 코드가 들어 있어요.",
        )

    val NO_CAMERA: String
        get() = tr(
            "No camera permission. Paste the pairing link instead, or type the address and the code.",
            "카메라 권한이 없어요. 대신 페어링 링크를 붙여넣거나 주소와 코드를 입력하세요.",
        )

    fun check(r: PcCheck): String = when {
        r.wrongCode -> tr("The computer has a new code: connect again", "컴퓨터의 코드가 바뀌었어요. 다시 연결해 주세요")
        !r.reachable -> NO_ANSWER
        r.error != null && !r.answered -> tr("The model did not answer: ", "모델이 답하지 않았어요: ") + r.error.take(200)
        else -> listOfNotNull(
            tr("Model answered", "모델이 답했어요") + (r.millis?.let { " (" + "%.1f".format(it / 1000.0) + " " + tr("s", "초") + ")" } ?: ""),
            when {
                r.toolCalled -> tr("Tools: supported", "도구: 지원")
                r.toolsDeclared == false -> tr("Tools: not supported by this model — choose another (qwen3:8b)", "도구: 이 모델은 지원하지 않아요. 다른 모델(qwen3:8b)을 고르세요")
                else -> tr("Tools: the model did not call the test tool", "도구: 모델이 시험 도구를 부르지 않았어요")
            },
            r.health?.ollama?.let { "Ollama $it" },
        ).joinToString("\n")
    }

    private val NO_ANSWER: String
        get() = tr(
            "The computer does not answer. Is the Lucirion Voice PC window open, and are the phone and the computer on the same Wi-Fi?",
            "컴퓨터가 응답하지 않아요. Lucirion Voice PC 창이 열려 있고, 휴대폰과 컴퓨터가 같은 Wi-Fi에 있나요?",
        )
}
