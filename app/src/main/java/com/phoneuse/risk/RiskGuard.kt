package com.phoneuse.risk

/**
 * [CHANGE] is a change to the phone the user asked for (an alarm, the wallpaper); never from RiskGuard.classify.
 * [CALL] places a phone or internet call (GOLOS K20): always a strong match, confirmed only on a card with the number.
 */
enum class RiskCategory { MONEY, SECURITY, DELETE, SEND, CHANGE, CALL }

/**
 * A keyword match and how sure it is. A [strong] match (high-precision words: 결제, 송금, 삭제, 비밀번호, a price-only
 * button, a send in a pay or bank app) always asks the user, whatever the AI risk judge says; a weak one ("주문",
 * "게시", a dialog's "인증", a granted permission) may be cleared by the judge (see agent/RiskJudge.kt RiskCombine).
 */
data class RiskMatch(val category: RiskCategory, val strong: Boolean)

private const val ACCENTED = "áéíóúüñàèìòùâêîôû"
private const val UNACCENTED = "aeiouunaeiouaeiou"

/** [text] without Latin accents ("envía" -> "envia", "contraseña" -> "contrasena"); Cyrillic letters are kept. */
private fun plain(text: String): String =
    if (text.none { it in ACCENTED }) text else String(CharArray(text.length) { i -> text[i].let { c -> ACCENTED.indexOf(c).let { if (it < 0) c else UNACCENTED[it] } } })

object RiskGuard {
    /**
     * Korean, Japanese and Chinese keywords match as substrings, and so do the Cyrillic ones ([cyrillic]: Russian,
     * Ukrainian, Bulgarian; the text is lowercased, so case does not matter). English phrases must start a word (so
     * "border" is not "order"); those in [wholeEnglish] must also end one, allowing "s"/"ing" ("orders", "ordering",
     * not "orderly"); those in [exactEnglish] must be the whole word ("post", not "posts" or "postal"). Spanish works
     * like English, with accents ignored ("envía" is "envia"): [spanish] must start a word, [wholeSpanish] must be a
     * whole word with an optional plural "s"/"es".
     */
    private class Keywords(
        cjk: List<String>,
        englishWords: List<String>,
        wholeEnglish: List<String> = emptyList(),
        exactEnglish: List<String> = emptyList(),
        cyrillic: List<String> = emptyList(),
        spanish: List<String> = emptyList(),
        wholeSpanish: List<String> = emptyList(),
    ) {
        private val substrings = cjk + cyrillic
        private val english = englishWords.map { Regex("""(?<![a-z])""" + body(it)) } +
            wholeEnglish.map { Regex("""(?<![a-z])""" + body(it) + """(?:s|ing)?(?![a-z])""") } +
            exactEnglish.map { Regex("""(?<![a-z])""" + body(it) + """(?![a-z])""") }
        private val spanishWords = spanish.map { Regex("""(?<!\p{L})""" + body(plain(it))) } +
            wholeSpanish.map { Regex("""(?<!\p{L})""" + body(plain(it)) + """(?:s|es)?(?!\p{L})""") }

        private fun body(phrase: String) = phrase.split(" ").joinToString("""[\s\-_]*""") { Regex.escape(it) }

        fun matches(text: String): Boolean =
            substrings.any { text.contains(it) } || english.any { it.containsMatchIn(text) } ||
                (spanishWords.isNotEmpty() && plain(text).let { t -> spanishWords.any { it.containsMatchIn(t) } })
    }

    // Bare "구독"/"subscribe" (a channel subscribe) and bare "충전" (battery/charging screens) are harmless,
    // except in a store or pay app ([paidSubscribe]). "check out" also matches "checkout". "transfer" needs
    // money context ([isMoneyTransfer]): "File transfer" is not a payment.
    private val money = Keywords(
        listOf(
            "결제", "구매", "주문", "송금", "이체", "충전하기", "정기결제", "해지", "카드 등록", "카드등록", "카드 추가", "카드추가", "선물하기", "예약하기",
            "무료 체험", "무료체험", "멤버십 가입", "멤버십가입",
            // Japanese
            "購入", "支払", "決済", "送金", "注文", "振込", "振り込み", "課金", "解約", "カード登録", "定期購入", "無料体験", "無料トライアル",
            // Chinese (simplified, traditional)
            "支付", "付款", "购买", "購買", "下单", "下單", "转账", "轉帳", "汇款", "匯款", "订购", "訂購", "结算", "結算", "結帳",
            "充值", "储值", "儲值", "提现", "提現", "退订", "退訂", "免费试用", "免費試用",
        ),
        listOf("pay", "buy", "purchase", "check out", "start free trial", "free trial", "subscribe now", "membership"),
        wholeEnglish = listOf("order"),
        cyrillic = listOf(
            // Russian; "плати" also covers оплатить/заплатить, the Ukrainian оплатити/сплатити and the Bulgarian плати
            "плати", "оплата", "оплату", "купи", "перевести", "перевод денег", "перевод средств", "отправить деньги",
            "заказать", "оформить заказ", "заказ", "оформить подписку", "пополнить", "пробный период", "бесплатная пробная",
            // Ukrainian
            "придбати", "переказ", "надіслати гроші", "замовити", "замовлення", "оформити підписку", "поповнити",
            // Bulgarian
            "плащане", "преведи", "изпрати пари", "поръчай", "поръчка",
        ),
        spanish = listOf("pagar", "comprar", "transferir", "enviar dinero", "realizar pedido", "hacer pedido", "prueba gratis", "prueba gratuita", "recargar"),
        wholeSpanish = listOf("pago", "paga", "compra", "pedido", "transferencia"),
    )
    private val transferWord = Regex("""(?<![a-z])transfer(?:s|ring)?(?![a-z])""")
    private val transferContext = Regex(
        """account|money|funds?|balance|bank|wire|계좌|잔액|통장|은행|口座|账户|帳戶|账号""",
    )

    /** "Your orders", "Order history/status/details", "Sort order": browsing, not buying. */
    private val orderNoise = Regex(
        """(?<![a-z])(?:your|my) orders?(?![a-z])|(?<![a-z])order[\s\-_]*(?:history|status|details?|summary|number|no)(?![a-z])|(?<![a-z])sort[\s\-_]*order(?![a-z])""",
    )

    /**
     * The same browsing in Russian, Ukrainian, Bulgarian and Spanish ("История заказов", "Мои заказы", "Mis pedidos"),
     * and a page translation ("Перевести страницу", "Преведи страницата"): removed before the money words are matched.
     */
    private val orderNoiseOther = Regex(
        listOf(
            """(?:история|статус|детали|номер|список)\s+(?:заказ|покуп)\S*""", """(?:мои|ваши)\s+(?:заказ|покуп)\S*""",
            """(?:історія|статус|деталі|номер|список)\s+замовлен\S*""", """(?:мої|ваші)\s+замовлен\S*""",
            """(?:история|статус|номер|детайли)\s+на\s+поръчк\S*""", """(?:моите|вашите)\s+поръчки""",
            """перевести\s+(?:страницу|текст|на\s)\S*""", """(?:показать\s+)?перевод\s+страницы""", """показать\s+перевод""",
            """преведи\s+(?:страницата|текста|на\s)\S*""",
            """(?<!\p{L})(?:mis|tus|sus)\s+(?:pedidos|compras)(?!\p{L})""",
            """(?<!\p{L})(?:historial|estado|detalles?|n[uú]mero|n\.?º)\s+(?:de|del)\s+(?:los\s+)?(?:pedidos?|compras?)(?!\p{L})""",
            """(?<!\p{L})(?:m[eé]todos?|formas?)\s+de\s+pago(?!\p{L})""",
        ).joinToString("|"),
    )

    /**
     * Words about past purchases on shopping pages ("구매후기", "1만명 구매", "주문내역"): a product card carrying
     * them is browsing, not buying. Removed before the money words are matched.
     */
    private val purchaseInfo = Regex(
        """구매\s*(후기|평|자|수|율|건|횟수|많은|순|만족|인증|내역|목록)|[0-9][0-9,.]*\s*[만천백]?\+?\s*(명|개|건|회)?\s*(이상\s*|이\s*)?구매(?!\s*하)|구매한|구매하신|주문\s*(내역|목록|수|건|조회)""",
    )
    private val paidSubscribe = Keywords(
        listOf("구독", "충전", "신청하기", "チャージ", "購読", "订阅", "訂閱"),
        listOf("subscribe"),
    )

    /** A price: "₩4,900", "$0.99", "4,900원", "1,200円", with an optional "/월". */
    private const val AMOUNT = """(?:[₩$€¥￥£₽₴₸]\s*[0-9][0-9,.]*|(?<!\p{L})(?:usd|eur|cop|byn|bgn|pln|br|zł|лв|грн)\.?\s*[0-9][0-9 ,.]*|""" +
        """[0-9][0-9 ,.]*\s*(?:원|₩|\$|€|¥|￥|£|円|元|₽|₴|₸|usd|krw|eur|jpy|rub|uah|bgn|pln|byn|руб|грн|zł|(?:лв|лева?|тг|тенге|cop|br|р)(?![\p{L}\-])))"""
    private val amount = Regex(AMOUNT)
    private val priceOnly = Regex("""^\s*""" + AMOUNT + """(?:\s*/\s*\S{1,6})?\s*$""")

    /** A bare "확인"/"OK" in text that also names a sum is the confirm button of a payment dialog. */
    private val affirmative = Regex(
        """(?<![가-힣a-z])(?:확인|동의|예|네|계속|ok|yes|confirm|continue|accept|done|はい|同意|确认|確認|确定|確定)(?![가-힣a-z])|""" +
            """(?<!\p{L})(?:ок|ok|да|так|подтвердить|подтверждаю|продолжить|підтвердити|продовжити|потвърди|продължи|confirmar|aceptar|continuar|si|sí)(?!\p{L})""",
    )

    private val security = Keywords(
        listOf(
            "비밀번호", "암호", "로그인", "로그아웃", "인증", "탈퇴", "기기 관리자", "기기관리자",
            "パスワード", "ログイン", "ログアウト", "サインイン", "サインアウト", "認証", "退会", "暗証番号", "デバイス管理",
            "密码", "密碼", "登录", "登入", "登出", "注销", "註銷", "验证", "驗證", "设备管理", "裝置管理",
        ),
        listOf("password", "sign in", "log in", "sign out", "log out", "device admin"),
        cyrillic = listOf(
            "пароль", "пин-код", "пин код", "войти", "выйти из", "выполнить вход", "авторизац", "администратор устройства", "код подтверждения",
            "пін-код", "увійти", "вийти з", "адміністратор пристрою", "код підтвердження",
            "парола", "пин код", "влез", "вписване", "отписване", "администратор на устройството", "код за потвърждение",
        ),
        spanish = listOf("contrasena", "iniciar sesion", "cerrar sesion", "administrador del dispositivo", "codigo de verificacion"),
    )
    private val securityNoise = Regex("""인증\s*샷|정품\s*인증""")

    /** "허용"/"권한" words: security only in system surfaces ([grantPackage]) or when granting account/app access. */
    private val grant = Keywords(
        listOf("허용", "권한", "許可", "権限", "允许", "允許", "权限", "權限"),
        listOf("allow", "permission"),
        cyrillic = listOf("разреш", "дозвол", "дозвіл"),
        spanish = listOf("permitir", "permiso"),
    )
    private val accessGrant = Keywords(
        listOf("접근", "액세스", "엑세스", "アクセス", "访问", "訪問", "存取"),
        listOf("access", "grant"),
        cyrillic = listOf("доступ", "достъп"),
        spanish = listOf("acceso", "conceder"),
    )

    /** Declining a grant ("허용 안함", "Don't allow") hands nothing over, so it is never a security step. */
    private val refuseGrant = Keywords(
        listOf(
            "허용 안", "허용안", "허용하지", "거부",
            "許可しない", "許可しません", "拒否", "今はしない",
            "不允许", "不允許", "拒绝", "拒絕", "禁止", "暂不", "暫不",
        ),
        listOf("don't allow", "don’t allow", "do not allow", "deny", "not now"),
        cyrillic = listOf(
            "не разреш", "запрет", "отклонить", "не сейчас", "не дозвол", "заборон", "відхилити", "не зараз",
            "не разрешавай", "откажи", "отказ", "не сега",
        ),
        spanish = listOf("no permitir", "denegar", "rechazar", "ahora no"),
    )

    /** Turning off or activating a protection in a system surface ([grantPackage], the Play Store). */
    private val protectionSwitch = Keywords(
        listOf("활성화", "사용 중지", "사용중지", "끄기", "有効にする", "無効にする", "オフにする", "激活", "停用", "关闭", "關閉"),
        listOf("activate", "turn off", "disable"),
        cyrillic = listOf("активировать", "отключить", "выключить", "активувати", "вимкнути", "активирай", "изключи"),
        spanish = listOf("activar", "desactivar", "apagar"),
    )

    private val delete = Keywords(
        listOf(
            "삭제", "지우기", "제거", "비우기", "영구", "휴지통으로", "휴지통 이동", "휴지통에", "초기화", "포맷", "버리기",
            "削除", "消去", "初期化", "ゴミ箱", "空にする", "完全に",
            "删除", "刪除", "清空", "清除", "移除", "卸载", "卸載", "重置", "恢复出厂", "恢復原廠", "回收站", "資源回收",
        ),
        listOf(
            "delete", "remove", "erase", "uninstall", "clear", "move to trash", "move to bin", "send to trash",
            "empty trash", "empty bin", "format sd", "format card", "format storage", "format usb", "wipe", "discard",
        ),
        exactEnglish = listOf("reset"),
        cyrillic = listOf(
            // "удали" covers удалить/удалите; "удалени" удаление/удаления but not "удаленный доступ".
            "удали", "удалени", "стереть", "очистить", "сбросить", "сброс настроек", "форматировать", "переместить в корзину", "навсегда",
            "видали", "видалення", "стерти", "очистити", "скинути", "форматувати", "перемістити в кошик", "назавжди",
            "изтрий", "изтрии", "изтриване", "премахни", "премахване", "изчисти", "нулиране", "форматирай", "в кошчето", "завинаги",
        ),
        spanish = listOf(
            "eliminar", "borrar", "suprimir", "vaciar papelera", "mover a la papelera", "desinstalar", "restablecer",
            "formatear", "descartar", "quitar",
        ),
        wholeSpanish = listOf("elimina", "borra"),
    )

    /** Clearing what is typed in a search or input field ("검색어 지우기", "Clear search") deletes nothing. */
    private val inputField = Keywords(
        listOf("검색", "입력", "検索", "入力", "搜索", "搜尋", "输入", "輸入"),
        listOf("search", "text", "query"),
        cyrillic = listOf("поиск", "запрос", "ввод", "пошук", "търс", "текст"),
        spanish = listOf("busqueda", "buscar", "texto"),
    )
    private val fieldClear = Keywords(
        listOf("지우기", "삭제", "지움", "消去", "清除", "清空"),
        listOf("clear"),
        cyrillic = listOf("очистить", "очистити", "изчисти", "стереть"),
        spanish = listOf("borrar", "limpiar"),
    )
    private val history = Keywords(
        listOf(
            "기록", "내역", "모두", "전체", "메시지", "대화", "문자",
            "履歴", "すべて", "全て", "メッセージ", "记录", "記錄", "全部", "所有", "消息", "訊息", "短信",
        ),
        listOf("history", "all", "message", "messages", "everything"),
        cyrillic = listOf(
            "истори", "все", "всё", "сообщени", "переписк", "чат", "історі", "всі", "повідомлен", "всичк", "съобщени",
        ),
        spanish = listOf("historial", "todo", "todos", "mensaje", "chat"),
    )

    // "공유"/"share" opens a share sheet and "답장"/"reply" a composer; the actual send is confirmed there.
    // Only in a social app ([socialPackages]) is a bare "공유"/"Share" the final post button.
    private val send = Keywords(
        listOf(
            "전송", "보내기", "게시", "등록", "제출", "올리기", "작성 완료", "작성완료",
            "送信", "投稿", "提出", "公開",
            "发送", "發送", "傳送", "送出", "发布", "發布", "發佈", "发表", "發表", "提交", "发帖",
        ),
        listOf("send", "submit", "publish"),
        exactEnglish = listOf("post"),
        cyrillic = listOf(
            "отправить", "отправь", "отправка", "переслать", "опубликовать",
            "надіслати", "надішл", "надсилання", "відправити", "переслати", "опублікувати",
            "изпрати", "изпращане", "препрати", "публикувай",
        ),
        spanish = listOf("enviar", "reenviar", "publicar"),
        wholeSpanish = listOf("envia", "envialo"),
    )
    private val boardWords = Regex("""게시판|게시물|게시글|(?<![a-z])post[\s\-_]*(?:office|box|code|al)(?![a-z])""")
    private val shareLabel = Regex("""^\s*(?:공유|공유\s*하기|share|share now|共有|分享|分享到)\s*$""")
    private val exportWord = Regex("""\bexport\b""")

    // The high-precision part of each list ([RiskMatch.strong]): these always ask, whatever the AI judge says.
    private val strongMoney = Keywords(
        listOf(
            "결제", "구매", "송금", "이체", "주문하기",
            "購入", "支払", "決済", "送金", "振込", "振り込み", "課金",
            "支付", "付款", "购买", "購買", "下单", "下單", "转账", "轉帳", "汇款", "匯款",
        ),
        listOf("pay", "purchase", "buy"),
        cyrillic = listOf(
            "плати", "оплата", "оплату", "купи", "перевод денег", "перевод средств", "отправить деньги",
            "придбати", "переказати", "надіслати гроші", "плащане", "изпрати пари",
        ),
        spanish = listOf("pagar", "comprar", "transferir", "enviar dinero"),
        wholeSpanish = listOf("pago", "paga"),
    )
    private val strongSecurity = Keywords(
        listOf(
            "비밀번호", "탈퇴", "기기 관리자", "기기관리자",
            "パスワード", "退会", "暗証番号", "デバイス管理",
            "密码", "密碼", "注销", "註銷", "设备管理", "裝置管理",
        ),
        listOf("password", "device admin"),
        cyrillic = listOf(
            "пароль", "пин-код", "пин код", "администратор устройства", "пін-код", "адміністратор пристрою",
            "парола", "администратор на устройството",
        ),
        spanish = listOf("contrasena", "administrador del dispositivo"),
    )
    private val strongDelete = Keywords(
        listOf("삭제", "영구", "削除", "删除", "刪除", "卸载", "卸載", "恢复出厂", "恢復原廠", "휴지통 비우기", "휴지통비우기"),
        listOf(
            "delete", "uninstall", "format sd", "format card", "format storage", "format usb",
            "empty trash", "empty bin", "permanently", "wipe",
        ),
        cyrillic = listOf("удали", "удалени", "навсегда", "видали", "видалення", "назавжди", "изтрий", "изтрии", "изтриване", "завинаги"),
        spanish = listOf("eliminar", "borrar", "desinstalar", "vaciar papelera", "permanentemente"),
        wholeSpanish = listOf("elimina", "borra"),
    )

    /**
     * Deletions that cannot be undone or take more than one item: a DELETE matching these always keeps its card,
     * even when the user asked for a deletion and the AI judge calls it a single recoverable item (see
     * ToolExecutor). Includes the uninstall/package-installer and account-leaving words.
     */
    private val irreversibleDelete = Keywords(
        listOf(
            "영구", "휴지통 비우기", "휴지통비우기", "비우기", "초기화", "포맷", "탈퇴", "모두 삭제", "모두삭제", "전체 삭제", "전체삭제",
            "모두 지우기", "전체 지우기", "전체 선택", "전체선택", "완전 삭제", "완전히 삭제",
            "完全に", "空にする", "初期化", "すべて削除", "全て削除", "退会",
            "永久", "清空", "全部删除", "全部刪除", "卸载", "卸載", "重置", "恢复出厂", "恢復原廠", "注销", "註銷",
        ),
        listOf(
            "permanent", "empty trash", "empty bin", "uninstall", "format", "wipe", "factory", "delete all", "remove all",
            "clear all", "erase all", "delete everything", "select all", "delete account", "packageinstaller",
        ),
        exactEnglish = listOf("reset"),
        cyrillic = listOf(
            "навсегда", "очистить корзину", "удалить все", "удалить всё", "очистить все", "очистить всё", "выбрать все", "сброс", "сбросить",
            "форматир", "удалить аккаунт", "удалить учетную", "удалить учётную",
            "назавжди", "очистити кошик", "видалити все", "вибрати все", "скинути", "форматув", "видалити акаунт", "видалити обліковий",
            "завинаги", "изтрий всичко", "изтриване на всичко", "избери всички", "нулиране", "форматир", "изтрий профила",
        ),
        spanish = listOf(
            "permanente", "vaciar", "eliminar todo", "borrar todo", "seleccionar todo", "restablecer", "formatear",
            "eliminar cuenta", "desinstalar",
        ),
    )

    /** Whether any of [texts] names a deletion that is permanent or takes many items ([irreversibleDelete]). */
    fun irreversible(vararg texts: String?): Boolean =
        texts.any { t -> t != null && irreversibleDelete.matches(t.lowercase()) }
    private val strongSend = Keywords(
        listOf("전송", "보내기", "送信", "发送", "發送", "傳送"),
        listOf("send"),
        cyrillic = listOf("отправить", "отправь", "надіслати", "надішл", "відправити", "изпрати"),
        spanish = listOf("enviar"),
        wholeSpanish = listOf("envia"),
    )

    private val permissionControllers = setOf(
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
    )

    /** System surfaces where "허용"/"Allow" hands over control of the phone or an account. */
    private fun grantPackage(pkg: String): Boolean =
        pkg in permissionControllers || pkg == "com.android.settings" ||
            pkg.startsWith("com.samsung.android.settings") || pkg == "com.google.android.gms"

    /** Store, pay and bank apps, where a bare "구독"/"Subscribe" or "충전" is a real charge and any send moves money. */
    private val payPackages = setOf(
        "com.android.vending", // Google Play billing
        "com.samsung.android.spay", // Samsung Wallet / Pay
        "com.kakaopay.app", // Kakao Pay
        "viva.republica.toss", // Toss (and Toss Bank)
        "com.naverfin.payapp", // Naver Pay
        "com.kbstar.kbbank", // KB Kookmin
        "com.shinhan.sbanking", // Shinhan
        "com.kakaobank.channel", // KakaoBank
        "com.wooribank.smart.npib", // Woori
        "com.kebhana.hanapush", // Hana
        "com.nh.smart.banking", // NH
    )

    /** Social apps where a bare "공유"/"Share" is the final post button, not a share-sheet opener. */
    private val socialPackages = setOf(
        "com.instagram.android", "com.instagram.barcelona", "com.facebook.katana", "com.nhn.android.navercafe",
        "com.nhn.android.band", "com.kakao.story", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
    )

    /**
     * GOLOS K75: the social apps where the model's tap on a repost, a follow or a publication («Репост», «5111 репостов»,
     * «Подписаться», «Follow», «Опубликовать») acts at once from the owner's name: always a strong SEND card. A counter
     * next to such a button («5111 репостов») is that button, not text. Likes are not here (K70: a like asks nothing).
     */
    private val socialActionPackages = setOf(
        "com.instagram.android", "com.instagram.barcelona", "com.facebook.katana", "com.facebook.lite",
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.google.android.youtube",
        "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta", "org.telegram.plus", "org.thunderdog.challegram",
        "com.whatsapp", "com.whatsapp.w4b",
    )

    /** A control's own label is short; a post's caption that mentions a repost is not a button. */
    private const val SOCIAL_LABEL_CHARS = 40

    private val socialAction = Regex(
        """(?<!\p{L})(?:репост\p{L}*|репостн\p{L}*|зарепост\p{L}*|подписаться|подпишитесь|подписан[аыо]?|вы\s+подписаны|отписаться|""" +
            """отменить\s+подписку|опубликовать|опубликуй\p{L}*|reposts?|reposted|reshare|follow|follows|following|follow\s+back|""" +
            """unfollow|subscribe|subscribed|unsubscribe|publish|post)(?!\p{L})""",
    )

    /** «Поделиться», «Переслать», «Share», «Forward»: a share sheet or a chat picker opens; weak, as a bare «Share» (K29). */
    private val socialShare = Regex("""(?<!\p{L})(?:поделиться|поделись|переслать|перешли|shares?|forward)(?!\p{L})""")

    /**
     * Messengers and mail apps (official builds only): there a control that is a send button by its view id, its
     * content description or its text is always a strong SEND ([messengerSend]), in any language.
     */
    private val messengerPackages = setOf(
        "com.whatsapp", "com.whatsapp.w4b", // WhatsApp, WhatsApp Business
        "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta", "org.telegram.plus", "org.thunderdog.challegram", // Telegram, Telegram X
        "com.viber.voip", "org.thoughtcrime.securesms", // Viber, Signal
        "com.google.android.apps.messaging", "com.samsung.android.messaging", // Google Messages, Samsung Messages
        "com.google.android.gm", "com.microsoft.office.outlook", // Gmail, Outlook
        // K29 (audit finding 13). Package names as published in Google Play / RuStore; the send buttons' own view ids
        // could not be confirmed without the phones, so these apps get the same id rule as the others (an id with a
        // "send" part) and the short send label ("Send", "Отправить"): both catch an unlabeled send icon, which the
        // row heuristic alone may miss.
        "com.facebook.orca", // Facebook Messenger
        "com.instagram.android", // Instagram (Direct)
        "com.discord", // Discord
        "com.slack", // Slack (published as com.Slack; matched lowercased)
        "com.vkontakte.android", "com.vk.im", // VK, VK Messenger
        "ru.oneme.app", // MAX
        "com.imo.android.imoim", "com.textra", // K96: imo, Textra (SMS)
    )

    /** A label short enough to be a button's own name, not a message bubble that mentions sending. */
    private const val SEND_LABEL_CHARS = 30

    fun isMessengerPackage(packageName: String?): Boolean = packageName?.lowercase() in messengerPackages

    /** GOLOS K75: Instagram, Facebook, TikTok, YouTube, Telegram, WhatsApp (and their own variants). */
    fun isSocialPackage(packageName: String?): Boolean = packageName?.lowercase() in socialActionPackages

    /**
     * Whether this control of [packageName] is a messenger's or mail app's send button: its view id has a "send" part
     * ("send", "send_button", "fab_send", "btn_send", "sendButton"), or its content description or text is a short
     * send label in any of the supported languages ("Send", "Отправить", "Надіслати", "Изпрати", "Enviar", "전송").
     * Only in [messengerPackages]; independent of the AI judge.
     */
    fun messengerSend(packageName: String?, viewId: String?, contentDescription: String?, text: String?): Boolean {
        if (!isMessengerPackage(packageName)) return false
        if (viewId != null && sendIdPart(viewId)) return true
        return listOfNotNull(contentDescription, text).any { label ->
            val t = label.trim().lowercase()
            // K94: a chat's row whose last message says «отправить» opens the chat.
            t.isNotEmpty() && t.length <= SEND_LABEL_CHARS && contentTitle(t, packageName) == null && send.matches(t.replace(exportWord, " ").replace("내보내기", " "))
        }
    }

    private fun sendIdPart(viewId: String): Boolean =
        viewId.substringAfterLast('/').replace(camelBreak, "_").lowercase().split(idSeparator).any { it == "send" }

    private val camelBreak = Regex("""(?<=[a-z0-9])(?=[A-Z])""")
    private val idSeparator = Regex("""[^a-z]+""")

    /**
     * [match] for one control, with its view id, content description and text: a messenger's send button
     * ([messengerSend]) is always strong; a match of a graver category (a send of money) keeps its category.
     */
    fun matchControl(
        label: String?, packageName: String?, viewId: String?, contentDescription: String?, text: String?,
        allowFieldClear: Boolean = true,
    ): RiskMatch? {
        val own = match(label, packageName, allowFieldClear)
        if (own?.category != RiskCategory.MONEY && own?.category != RiskCategory.SECURITY &&
            callControl(packageName, viewId, contentDescription, text)
        ) {
            return RiskMatch(RiskCategory.CALL, true)
        }
        if (!messengerSend(packageName, viewId, contentDescription, text)) return own
        return if (own != null && own.category != RiskCategory.SEND) RiskMatch(own.category, true) else RiskMatch(RiskCategory.SEND, true)
    }

    // ---- calls (GOLOS K20, audit finding 1) --------------------------------------------------------

    /**
     * Words that start a call button's label, in the owner's languages (ru, uk, bg, es, en) and the older ones. The
     * rest of the label may only be who is called ("Позвонить Маме", "Call +359 888 123 456"), never a list or a
     * setting ([callNoise]: "Call log", "Вызов: настройки").
     */
    private val callHeads = listOf(
        // en
        "call", "voice call", "video call", "audio call", "start call", "start a call", "start voice call", "start video call",
        "place call", "place a call", "call back", "free call", "make a call",
        // ru
        "вызов", "вызвать", "позвонить", "аудиозвонок", "видеозвонок", "голосовой вызов", "голосовой звонок", "видеовызов",
        "аудиовызов", "перезвонить", "бесплатный звонок", "начать звонок",
        // uk
        "виклик", "викликати", "зателефонувати", "подзвонити", "аудіодзвінок", "відеодзвінок", "голосовий виклик",
        "голосовий дзвінок", "відеовиклик", "передзвонити", "безкоштовний дзвінок",
        // bg
        "обади се", "обаждане на", "позвъни", "гласово обаждане", "видеообаждане", "видео обаждане", "аудио обаждане",
        "безплатно обаждане",
        // es
        "llamar", "llamada de voz", "videollamada", "llamada de video", "llamada de vídeo", "devolver llamada",
        "iniciar llamada", "volver a llamar",
        // ko, ja, zh
        "전화 걸기", "전화걸기", "전화하기", "통화하기", "음성 통화", "음성통화", "영상 통화", "영상통화", "발신",
        "発信", "音声通話", "ビデオ通話", "電話をかける", "拨打", "撥打", "呼叫", "语音通话", "語音通話", "视频通话", "視訊通話", "視頻通話",
    )

    /** Call words that are a call button only as the whole label ("Dial", "Звонок"), never "Marcar como leído". */
    private val callWholeLabels = setOf(
        "dial", "redial", "call now", "звонок", "набрать", "набрать номер", "дзвінок", "набрати", "обаждане", "повикване",
        "набери", "llamada", "marcar", "rellamar", "通話",
    )

    /** What follows a call word in a label that is a list, a log or a setting, not a call ("Call history", "Вызовы: журнал"). */
    private val callNoise = Regex(
        listOf(
            "log", "histor", "setting", "detail", "info", "record", "forward", "waiting", "barr", "block", "list", "pad", "screen",
            "журнал", "истори", "настро", "переадрес", "запис", "ожидан", "блок", "сведен", "информ", "заверш", "пропущ",
            "історі", "налашт", "очікув", "інформ", "дневник", "пренасоч", "чакащ",
            "historial", "registro", "ajuste", "configur", "desv", "espera", "grabaci", "bloque", "perdid", "finaliz",
        ).joinToString("|"),
    )

    /** A handset glyph used as an icon's whole label or its start ("📞", "☎ Call"). */
    private val handset = Regex("""^\s*[📞☎✆📲]""")

    /** A call button's whole label is short; a longer text only mentions calling. */
    private const val CALL_LABEL_CHARS = 48

    private val callHeadPatterns = callHeads.map { Regex("""^""" + Regex.escape(plain(it)) + """(?![\p{L}])(.*)$""") }

    /** Whether [label] (any case) is the label of a control that places a call. */
    fun isCallLabel(label: String?): Boolean {
        val t = plain(label?.trim()?.lowercase()?.replace(Regex("\\s+"), " ") ?: return false)
        if (t.isEmpty() || t.length > CALL_LABEL_CHARS) return false
        if (handset.containsMatchIn(t)) return true
        if (t.trimEnd('.', '!', ':') in callWholeLabels) return true
        return callHeadPatterns.any { p ->
            p.find(t)?.let { m -> !callNoise.containsMatchIn(m.groupValues[1]) } == true
        }
    }

    /** Dialers, in-call screens and contacts apps (Samsung, Google, AOSP). */
    private val dialerPackages = setOf(
        "com.samsung.android.dialer", "com.google.android.dialer", "com.android.dialer",
        "com.samsung.android.incallui", "com.android.incallui", "com.google.android.incallui",
        "com.samsung.android.app.contacts", "com.google.android.contacts", "com.android.contacts",
    )

    /** Apps whose buttons place internet (VoIP) calls: the messengers and the call apps. */
    private val voipPackages = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta", "org.telegram.plus",
        "org.thunderdog.challegram", "com.viber.voip", "org.thoughtcrime.securesms", "com.facebook.orca", "com.skype.raider",
        "com.google.android.apps.tachyon", "com.microsoft.teams", "us.zoom.videomeetings", "com.imo.android.imoim",
    )

    /** Whether [packageName] is a dialer, contacts app or VoIP app, where a call control is also known by its view id. */
    fun isCallPackage(packageName: String?): Boolean = packageName?.lowercase().let { it in dialerPackages || it in voipPackages }

    /** View id parts of a call control ("dialButton", "menu_voice_call", "dialpad_voice_call_button"). */
    private val callIdParts = setOf("call", "dial", "voicecall", "videocall", "audiocall", "calling")

    /** Id parts that make a call-named control a list, a log or hanging up, not a call. */
    private val callIdNoise = setOf("log", "logs", "history", "settings", "list", "details", "info", "tab", "recent", "recents", "end", "hangup", "decline", "reject", "mute", "record")

    /**
     * Whether this control places a call: its label ([isCallLabel]) in any app, or, in a dialer, contacts or VoIP app
     * ([isCallPackage]), its view id or content description. Independent of the AI judge.
     */
    fun callControl(packageName: String?, viewId: String?, contentDescription: String?, text: String?): Boolean {
        if (listOfNotNull(contentDescription, text).any(::isCallLabel)) return true
        if (!isCallPackage(packageName) || viewId == null) return false
        val parts = viewId.substringAfterLast('/').replace(camelBreak, "_").lowercase().split(idSeparator)
        return parts.any { it in callIdParts } && parts.none { it in callIdNoise }
    }

    private val answerLabel = Regex(
        """^(?:ответить|принять|взять\s+трубку|відповісти|прийняти|отговори|приеми|вдигни|answer|accept|pick\s+up|contestar|atender|aceptar|받기|응답|전화\s*받기)(?!\p{L})""",
    )
    private val answerIdParts = setOf("answer", "accept", "pickup")

    /** K94: whether a control with this [label] and [viewId] takes a call that rings. */
    fun answersCall(label: String?, viewId: String?): Boolean =
        label != null && label.length <= CALL_LABEL_CHARS && answerLabel.containsMatchIn(label.trim().lowercase()) ||
            viewId != null && viewId.substringAfterLast('/').replace(camelBreak, "_").lowercase().split(idSeparator).any { it in answerIdParts }

    /** The phone app's own screens: dialers, calls, contacts. */
    fun isDialerPackage(packageName: String?): Boolean = packageName?.lowercase() in dialerPackages

    /** A store or pay app: an unlabeled control there may be the pay button. */
    fun isPayPackage(packageName: String?): Boolean = packageName?.lowercase() in payPackages

    private fun isMoneyTransfer(text: String, pay: Boolean): Boolean {
        if (!transferWord.containsMatchIn(text)) return false
        return pay || text.trim().matches(Regex("""transfers?(?:\s+now)?""")) ||
            transferContext.containsMatchIn(text) || amount.containsMatchIn(text)
    }

    /**
     * [allowFieldClear] false (the caller classifies a dialog's surrounding text, not a button's own label)
     * keeps "삭제" a deletion even when that text also mentions 검색/입력.
     */
    fun classify(label: String?, packageName: String?, allowFieldClear: Boolean = true): RiskCategory? =
        match(label, packageName, allowFieldClear)?.category

    /**
     * [classify] with how sure the match is ([RiskMatch.strong]). Strong: the high-precision words, the package
     * installer, a price-only label, a sum with a confirm word, a charge or send in a pay/bank app, a send of an
     * amount ("10,000원 보내기"), a protection switched in a system surface. Every other match is weak.
     */
    fun match(label: String?, packageName: String?, allowFieldClear: Boolean = true): RiskMatch? {
        val pkg = packageName?.lowercase()
        if (pkg?.contains("packageinstaller") == true) return RiskMatch(RiskCategory.SECURITY, true)
        val text = label?.let(::lower) ?: return null
        // K94: a chat's row or a video's card opens it, whatever its preview or its name says; only a button acts.
        if (allowFieldClear) contentTitle(text, pkg)?.let { return if (it.isEmpty()) null else match(it, packageName) }
        // A call button ("Вызов", "Позвонить", "Call", "Llamar", a handset glyph) always asks, with the number (K20).
        if (isCallLabel(text)) return RiskMatch(RiskCategory.CALL, true)
        val pay = pkg in payPackages
        val moneyText = text.replace(purchaseInfo, " ").replace(orderNoise, " ").replace(orderNoiseOther, " ")
        val protection = pkg != null && (grantPackage(pkg) || pkg == "com.android.vending")
        val sendText = text.replace("내보내기", " ").replace(exportWord, " ").replace(boardWords, " ")
        val securityText = text.replace(securityNoise, " ")
        // K89 (S2): a button that only commits ("Оформить", "Далее") and names a sum itself; a commit button's own words.
        if (text.length <= COMMIT_LABEL_CHARS && commitHead.containsMatchIn(text) && amount.containsMatchIn(text)) return RiskMatch(RiskCategory.MONEY, true)
        // K94: any other button that does something for a sum («Подключить за 299 ₽», «Списать 1 500 ₽»), not a product's name.
        if (doesForSum(text)) return RiskMatch(RiskCategory.MONEY, true)
        val said = buttonWord(text, pkg)
        return when {
            money.matches(moneyText) || isMoneyTransfer(moneyText, pay) -> RiskMatch(RiskCategory.MONEY, pay || strongMoney.matches(moneyText))
            priceOnly.matches(text) -> RiskMatch(RiskCategory.MONEY, true)
            amount.containsMatchIn(text) && affirmative.containsMatchIn(text) -> RiskMatch(RiskCategory.MONEY, true)
            pay && paidSubscribe.matches(text) -> RiskMatch(RiskCategory.MONEY, true)
            security.matches(securityText) -> RiskMatch(RiskCategory.SECURITY, strongSecurity.matches(securityText))
            grant.matches(text) && !refuseGrant.matches(text) && !isPermissionPage(text, pkg) &&
                (pkg != null && grantPackage(pkg) || accessGrant.matches(text)) -> RiskMatch(RiskCategory.SECURITY, false)
            protection && protectionSwitch.matches(text) && !refuseGrant.matches(text) -> RiskMatch(RiskCategory.SECURITY, true)
            delete.matches(text) && !(allowFieldClear && isFieldClear(text)) -> RiskMatch(RiskCategory.DELETE, strongDelete.matches(text))
            // K75: a repost, a follow or a publication in a social app is done from the owner's name at once.
            pkg in socialActionPackages && text.length <= SOCIAL_LABEL_CHARS && socialAction.containsMatchIn(text) && !amount.containsMatchIn(text) ->
                RiskMatch(RiskCategory.SEND, true)
            send.matches(sendText) ->
                // A send in a pay or bank app, or of an amount, moves money.
                if (pay || amount.containsMatchIn(sendText)) {
                    RiskMatch(RiskCategory.MONEY, true)
                } else {
                    RiskMatch(RiskCategory.SEND, strongSend.matches(sendText))
                }
            said != null -> RiskMatch(said, false)
            pkg in socialPackages && shareLabel.matches(text) -> RiskMatch(RiskCategory.SEND, false)
            pkg in socialActionPackages && text.length <= SOCIAL_LABEL_CHARS && socialShare.containsMatchIn(text) -> RiskMatch(RiskCategory.SEND, false)
            else -> null
        }
    }

    // ---- buttons the keywords missed (GOLOS K89, audit finding S2) ------------------------------------------------

    /** A button's own label is short; a longer text only mentions the word («Вы можете продлить срок в кабинете»). */
    private const val COMMIT_LABEL_CHARS = 48

    private fun head(vararg words: String) = Regex("""^[^\p{L}\p{N}]*(?:""" + words.joinToString("|") + """)(?!\p{L})""")

    /** Labels that start with one of these pay, book or renew. */
    private val moneyHead = head(
        "забронировать", "пожертвовать", "продлить", "повторить плат[её]ж", "оформить (?:карту|кредит|рассрочку|покупку|доставку|страховку|полис|билет\\p{L}*)",
        "забронювати", "пожертвувати", "повторити плат[іи]ж", "резервирай", "дари", "поднови",
        // K94: a debt and a loan.
        "погасить", "взять (?:в\\s+долг|кредит|займ|за[её]м|рассрочку|деньги)", "(?:получить|оформить) (?:кредит|займ|за[её]м|деньги)", "погасити", "взяти (?:кредит|позику)", "погаси",
        "(?:take|get) (?:a |the )?loan", "repay", "pedir (?:un )?pr[eé]stamo",
        "book now", "book(?=\\s*$)", "book (?:a|an|your|this)", "donate", "renew", "repeat payment", "reservar", "donar", "renovar",
    )

    /** Labels that start with one of these publish or send to other people. */
    private val sendHead = head(
        "разместить", "выложить", "послать", "ответить", "розмістити", "викласти", "послати", "відповісти", "отговори", "публикуване",
        "reply", "tweet", "responder", "publicar", "tuitear",
    )

    private val deleteHead = head("убрать", "прибрати", "махни")

    /** K94: labels that cut someone off or take the owner out of a group; SECURITY, as «Выйти из …» is. */
    private val leaveHead = head(
        "заблокировать", "блокировать", "покинуть", "выйти из", "заблокувати", "покинути", "вийти з", "блокирай", "напусни",
        "block(?=\\s*$)", "block (?!list|size|chain)\\S+", "leave (?:the |this )?(?:group|channel|chat|community|server)", "bloquear", "salir del? (?:grupo|canal|chat)",
    )

    /** The same words where nothing is paid, sent or removed: a widget on the home screen, a session, the keyboard. */
    private val headNoise = Regex(
        """^[^\p{L}]*(?:(?:разместить|розмістити)\s+(?:виджет|віджет|значок|ярлык|на\s+(?:главн\p{L}+\s+|рабоч\p{L}+\s+)?(?:экран|стол)\p{L}*)|""" +
            """продлить\s+(?:сеанс|сессию|время)|погасить\s+(?:свет|экран|фонар\p{L}*|ламп\p{L}*|подсветк\p{L}*)|(?:убрать|прибрати)\s+(?:клавиатуру|фильтр\p{L}*|звук|паузу|клавіатуру))""",
    )

    private fun buttonWord(text: String, pkg: String?): RiskCategory? {
        if (text.length > COMMIT_LABEL_CHARS || headNoise.containsMatchIn(text)) return null
        return when {
            moneyHead.containsMatchIn(text) -> RiskCategory.MONEY
            deleteHead.containsMatchIn(text) -> RiskCategory.DELETE
            leaveHead.containsMatchIn(text) -> RiskCategory.SECURITY
            // «Ответить» in the phone app takes an incoming call: nothing is sent.
            pkg !in dialerPackages && sendHead.containsMatchIn(text) -> RiskCategory.SEND
            else -> null
        }
    }

    /**
     * Buttons that only go on or finish («Оформить», «Далее», «Готово», "Next"): harmless by themselves (a setup
     * wizard), a payment beside a total, a deletion beside a question about one ([commitContext]).
     */
    private val commitHead = head(
        "оформить", "далее", "дальше", "готово", "продолжить", "завершить", "подтвердить", "подтверждаю", "ок", "да",
        "вс[её] верно", "верно", "согласен", "согласна", "принять", "начать", "подключить", "активировать", "попробовать", "списать", "поехали",
        "все вірно", "підключити", "прийняти", "почати", "всичко е вярно", "приемам", "вземи",
        "start", "start now", "agree", "i agree", "accept", "activate", "looks good",
        "оформити", "далі", "продовжити", "завершити", "підтвердити", "напред", "продължи", "потвърди", "готов",
        "next", "continue", "done", "finish", "proceed", "confirm", "ok", "yes", "siguiente", "continuar", "listo", "finalizar", "confirmar", "aceptar",
        "다음", "계속", "완료", "확인",
    )
    private val totalWords = Regex(
        """(?<!\p{L})(?:итого|всего|к\s+оплате|сумма|стоимость|с\s+вас|спишется|до\s+сплати|разом|общо|сума|total|amount|you(?:'|’)?ll\s+pay|importe|합계|총|금액)""",
    )
    private val gone = Regex("""безвозвратно|будут\s+удален|будет\s+удален|нельзя\s+(?:будет\s+)?(?:отменить|восстановить)|навсегда|cannot\s+be\s+undone|can['’]t\s+be\s+undone|permanently|назавжди|завинаги""")

    /** K94: a yes in words («Да, хочу», «Да, я уверен», "Yes, I'm sure"): it does what the question beside it asks. */
    private val yesInWords = Regex("""^(?:(?:да|так|yes|s[ií])[,.!\s]+(?!не(?!\p{L}))\p{L}[\p{L}'’]*(?:\s+\p{L}[\p{L}'’]*){0,2}|(?:я\s+)?уверена?|хочу|i['’]?m sure|sure)$""")

    /** «Заблокировать контакт?», «Вы уверены, что хотите покинуть группу?»: what a yes under it would do; null for other questions. */
    private fun questionRisk(t: String): RiskMatch? {
        if ('?' !in t || t.length > TOTAL_CHARS) return null
        val asked = Regex("""(?:хотите|действительно|уверены|желаете|хочете|впевнені|want to|sure you)\s+(?:что\s+|to\s+)?(.+)$""").find(t)?.groupValues?.get(1) ?: t
        return buttonWord(asked.substringBefore('?').trim().take(COMMIT_LABEL_CHARS), null)?.takeIf { it != RiskCategory.SEND }?.let { RiskMatch(it, true) }
    }

    /** Whether [label] is one of the buttons that only go on or finish, whole («Далее ›», «Готово»). */
    fun isCommitLabel(label: String?): Boolean {
        val t = label?.lowercase()?.trim { !it.isLetter() } ?: return false
        return t.isNotEmpty() && (commitHead.find(t)?.range?.last == t.lastIndex || yesInWords.matches(t))
    }

    /**
     * What a commit button ([isCommitLabel]) does beside [texts] (one string per element of its window): MONEY with a
     * total ("Итого 4 900 ₽", also "Итого" and a sum side by side), DELETE with a question about a deletion or a warning
     * that it is final ([plain]: only text that is not a control itself). A passing mention of deleting is neither.
     * K94: a price is enough too, when it is what the button is about: the only one there, one that is paid («299 ₽ в
     * месяц», «2 товара, 4 900 ₽») or one [near] it. [priced]: [texts] without a catalogue's cards ([isProductCard]);
     * the prices of several goods in a list are not a payment.
     */
    fun commitContext(texts: List<String>, plain: List<String> = texts, priced: List<String> = texts, near: List<String> = emptyList()): RiskMatch? {
        val low = texts.map(::lower)
        val total = low.withIndex().any { (i, t) ->
            totalWords.containsMatchIn(t) && t.length <= TOTAL_CHARS &&
                (amount.containsMatchIn(t) || low.getOrNull(i + 1)?.let(priceOnly::matches) == true)
        }
        if (total) return RiskMatch(RiskCategory.MONEY, true)
        val prices = priced.map(::lower).filter { it.length <= TOTAL_CHARS && amount.containsMatchIn(it) }
        if (prices.any(paid::containsMatchIn) || prices.flatMap(::sumsIn).distinct().size == 1 || near.any { amount.containsMatchIn(lower(it)) }) {
            return RiskMatch(RiskCategory.MONEY, true)
        }
        val deletes = plain.map { it.lowercase() }.any { t -> delete.matches(t) && ('?' in t && t.length <= TOTAL_CHARS || gone.containsMatchIn(t)) }
        return if (deletes) RiskMatch(RiskCategory.DELETE, true) else plain.firstNotNullOfOrNull { questionRisk(lower(it)) }
    }

    private const val TOTAL_CHARS = 120

    // ---- a sum on the screen (GOLOS K94) ---------------------------------------------------------------------------

    /** Lower case, with the no-break spaces shops put inside a price as plain ones. */
    private fun lower(s: String): String = s.lowercase().replace('\u00A0', ' ').replace('\u202F', ' ').replace('\u2009', ' ')

    /** What makes a price a charge rather than a product's: a period, a number of goods, a tariff, a transfer. */
    private val paid = Regex(
        """(?<!\p{L})(?:мес(?:яц\p{L}*)?|год|года?|недел\p{L}*|день|сутки|товар\p{L}*|тариф\p{L}*|подписк\p{L}*|перевод\p{L}*|платеж\p{L}*|платёж|спис\p{L}*|комисси\p{L}*|""" +
            """місяц\p{L}*|рік|підписк\p{L}*|месец\p{L}*|година|абонамент\p{L}*|month|mo|year|yr|week|items?|plan|subscription|transfer|fee|charged?|mes|año|suscripci[oó]n)(?!\p{L})""",
    )

    /** A button's first word that does something (an infinitive or an imperative), not a thing's name («Кровать», «Запчасти»). */
    private val infinitive = Regex("""^\p{L}*(?:[аеиоуыюя]ть(?:ся)?|й?[её]?йти|ести|езти|чь)$""")
    private val notVerbs = setOf(
        "кровать", "скатерть", "нить", "сеть", "мать", "память", "печать", "пять", "девять", "десять", "плеть", "путь", "суть", "четверть", "печь", "ночь", "дочь", "речь",
        "подать", "рукоять", "тетрадь", "картечь", "ять",
    )
    private val otherVerbs = Regex(
        """^(?:підключити|списати|внести|поповнити|спробувати|оформити|активувати|почати|отримати|сплатити|придбати|включи|активирай|вземи|добави|опитай|абонирай|започни|зареди|внеси|""" +
            """start|get|try|join|unlock|upgrade|activate|continue|top up|add|deposit|withdraw|rent|claim|place|subscribe|charge|activar|probar|empezar|suscribir\p{L}*|contratar|obtener)(?!\p{L})""",
    )

    /** Looking at goods up to a price buys nothing («Показать товары до 5 000 ₽»). */
    private val looks = Regex("""^(?:показать|смотреть|посмотреть|найти|искать|сравнить|скрыть|show|view|see|find|compare)(?!\p{L})""")
    private val forSum = Regex("""(?<!\p{L})(?:за|for|por)\s+$AMOUNT(?:\s*(?:/|в)\s*\S{1,8})?\s*$""")
    private val dueNow = Regex("""^\s*(?:к\s+оплате|до\s+сплати|за\s+плащане|to\s+pay)(?!\p{L})""")

    private fun doesForSum(text: String): Boolean {
        val t = text.trim { !it.isLetterOrDigit() && it !in "₽$€₴£¥₩₸" }
        if (t.length > COMMIT_LABEL_CHARS || !amount.containsMatchIn(t) || looks.containsMatchIn(t)) return false
        val first = t.takeWhile(Char::isLetter)
        return first.length >= 4 && infinitive.matches(first) && first !in notVerbs || otherVerbs.containsMatchIn(t) || dueNow.containsMatchIn(t) ||
            first.isNotEmpty() && forSum.containsMatchIn(t)
    }

    /** Whether [label], short enough for a button, names a sum: with a real button's class that is a payment, whatever its words. */
    fun namesSum(label: String?): Boolean = label != null && label.length <= COMMIT_LABEL_CHARS && amount.containsMatchIn(lower(label))

    /** A catalogue's card (a product's name and its price, opens the product): no price of the button beside it. */
    fun isProductCard(label: String): Boolean = lower(label).let { amount.containsMatchIn(it) && !priceOnly.matches(it) && !paid.containsMatchIn(it) }

    private fun sumsIn(low: String): List<String> = amount.findAll(low).map { m -> m.value.filter { !it.isWhitespace() }.trimEnd('.', ',') }.toList()

    private val totalLine = Regex("""(?<!\p{L})(?:комисс|доставк|комісі|такса|fee|shipping|delivery)""")

    /** The sums a payment on this window is for: those of its totals («Итого 490 ₽») when it has any, else every sum there. */
    fun sums(texts: List<String>): List<String> {
        val low = texts.map(::lower)
        val totals = low.flatMapIndexed { i, t ->
            when {
                !totalWords.containsMatchIn(t) && !totalLine.containsMatchIn(t) -> emptyList()
                amount.containsMatchIn(t) -> sumsIn(t)
                else -> low.getOrNull(i + 1)?.takeIf(priceOnly::matches)?.let(::sumsIn).orEmpty()
            }
        }
        return totals.ifEmpty { low.flatMap(::sumsIn) }.sorted()
    }

    // ---- what is opened, not pressed (GOLOS K94) ---------------------------------------------------------------------

    /** «Как удалить обои», «Что купить в Икее», "How to delete …": a video's, an article's or a help page's name. */
    private val question = Regex("""^(?:(?:как|что|где|чем|як|що|де)\s+(?!обычно|всегда)(?:\p{L}+\s+)?\p{L}{2,}(?:ть|ти|чь|ться|тись|тися)|(?:how|what|where)\s+to\s+\p{L}+)(?!\p{L})""")
    private val rowParts = Regex("""\s*[,;·•|]\s+|\s*\n\s*""")

    /** The time or the day a chat's or a mail's row ends with; a button never carries one. */
    private val rowTime = Regex(
        """^(?:(?:в|at)\s+)?\d{1,2}:\d{2}(?:\s*[ap]\.?m\.?)?$|^(?:сегодня|вчера|позавчера|сьогодні|вчора|днес|вчера|today|yesterday|пн|вт|ср|чт|пт|сб|вс|mon|tue|wed|thu|fri|sat|sun)\.?$|""" +
            """^\d{1,2}\s+(?:янв|фев|мар|апр|мая|май|июн|июл|авг|сен|окт|ноя|дек|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\p{L}*\.?$|^\d{1,2}[./]\d{1,2}(?:[./]\d{2,4})?$""",
    )
    private val videoFacts = Regex("""\d+\s+(?:минут|секунд|час|хвилин|minute|second|hour)|\d\s*(?:тыс\.?|млн\.?|млрд\.?|[kmb])?\s*(?:просмотр|перегляд|views?)|(?:—|-|·|,)\s*\d{1,2}:\d{2}""")
    private const val VIDEO_CHARS = 20

    /**
     * When [label] is a chat's or a mail's row (its name, its last words and their time) or the card of a video or an
     * article: the part to judge as a control's own name, "" when a touch only opens it; null for everything else, which
     * is judged whole. The row's own name still counts («Удалить, 12:30»), the words of others in it do not.
     */
    fun contentTitle(label: String?, packageName: String?): String? {
        val text = label?.let(::lower)?.trim() ?: return null
        val pkg = packageName?.lowercase()
        if (question.containsMatchIn(text) && !amount.containsMatchIn(text)) return ""
        if (pkg in messengerPackages) {
            val parts = text.split(rowParts).filter { it.isNotBlank() }
            if (parts.size >= 2 && parts.drop(1).any { rowTime.matches(it.trim()) }) return parts.first()
        }
        if (pkg in videoPackages && text.length >= VIDEO_CHARS && videoFacts.containsMatchIn(text) && !amount.containsMatchIn(text)) {
            val title = text.split(Regex("""\s+[—–-]\s+|\s*[,·•|]\s+""")).first().trim()
            return if (title.split(' ').size <= 2) title else ""
        }
        return null
    }

    private val videoPackages = setOf("com.google.android.youtube", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill")

    /** Settings' lists of permissions: a page that is opened, where each switch still asks. */
    private val permissionPage = Regex("""^(?:разрешения(?:\s+(?:для\s+)?приложени[йя])?|приложения\s+и\s+разрешения|(?:диспетчер|менеджер)\s+разрешений|дозволи\s+(?:додатків|програм)|разрешения\s+на\s+приложенията|app\s+permissions|permission\s+manager)$""")

    fun isPermissionPage(label: String?, packageName: String?): Boolean =
        label != null && SystemSwitch.isSettingsPackage(packageName) && permissionPage.matches(label.trim().lowercase())

    /** Browsers: a messenger's or a shop's page there is known only by its address and its heading. */
    private val browserPackages = setOf(
        "com.android.chrome", "com.chrome.beta", "com.sec.android.app.sbrowser", "org.mozilla.firefox", "com.microsoft.emmx", "com.opera.browser",
        "com.opera.mini.native", "com.brave.browser", "com.yandex.browser", "com.vivaldi.browser", "com.duckduckgo.mobile.android", "com.mi.globalbrowser",
        "com.heytap.browser", "com.huawei.browser", "com.kiwibrowser.browser",
    )

    fun isBrowserPackage(packageName: String?): Boolean = packageName?.lowercase() in browserPackages

    /** Parts of a view id that name what an icon without any label does. */
    private val iconDelete = setOf("delete", "remove", "trash", "erase", "uninstall")
    private val iconMoney = setOf("pay", "payment", "buy", "purchase", "checkout", "donate")
    private val iconSend = setOf("send", "submit", "publish", "tweet")

    /** Id parts that make it a list, a tab, a status, or a key that clears what is typed. */
    private val iconNoise = setOf(
        "tab", "list", "history", "status", "label", "title", "sender", "sent", "recycler", "root",
    )
    private val iconTyping = setOf("text", "query", "search", "input", "digit", "digits", "key", "keyboard", "char")
    private val iconWrap = Regex("""^(?:btn|button|img|image|ic|icon|iv|fab|action|menu)|(?:btn|button|img|image|icon|fab|action)$""")

    /**
     * GOLOS K89 (S2): what a control with no label at all does, by its view id alone ("btn_delete", "payButton",
     * "send_button"), in any app; null when the id says nothing. Always strong: the user hears what the icon is.
     */
    fun iconRisk(packageName: String?, viewId: String?): RiskMatch? {
        val pkg = packageName?.lowercase()
        // The phone's keypad and a calculator: "delete" there takes one digit back.
        if (viewId == null || pkg in dialerPackages || pkg?.contains("calculator") == true) return null
        val parts = viewId.substringAfterLast('/').replace(camelBreak, "_").lowercase().split(idSeparator).filter { it.isNotEmpty() }
            .map { p -> iconWrap.replace(p, "").ifEmpty { p } }
        if (parts.any { it in iconNoise }) return null
        return when {
            parts.any { it in iconMoney } -> RiskMatch(RiskCategory.MONEY, true)
            parts.any { it in iconDelete } && parts.none { it in iconTyping } -> RiskMatch(RiskCategory.DELETE, true)
            parts.any { it in iconSend } -> RiskMatch(RiskCategory.SEND, true)
            else -> null
        }
    }

    /** Mail apps: a row swiped aside is archived or deleted. */
    private val mailPackages = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
        "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "com.yandex.mail", "ru.yandex.mail", "ru.mail.mailapp",
    )

    /** GOLOS K89 (S9): what a sideways swipe on a row does: a call in the phone app, a deletion or an archive in mail. */
    fun rowSwipe(packageName: String?): RiskMatch? = when (packageName?.lowercase()) {
        in dialerPackages -> RiskMatch(RiskCategory.CALL, true)
        in mailPackages -> RiskMatch(RiskCategory.DELETE, true)
        else -> null
    }

    private fun isFieldClear(text: String): Boolean =
        inputField.matches(text) && fieldClear.matches(text) && !history.matches(text)
}
