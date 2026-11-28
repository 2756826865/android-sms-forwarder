package org.fossify.messages.autofill

/**
 * 多语种验证码智能提取引擎
 * 支持简体中文、港澳台繁体中文、英文、日文、韩文及常见国际多语种（西/葡/法/德/意/俄/越/泰/印尼等）短信特征识别，
 * 具备卡尾号/年份/特服号/时间单位/订单序号/URL端口防误判、首尾签名剥离与 WhatsApp/Google 分段码归一化能力。
 */
object VerificationCodeExtractor {

    // 简繁中文、日文、韩文、泰文（无空格分词脚本）强特征词
    private val CJK_PRIMARY_KEYWORDS = listOf(
        // 简体中文
        "验证码", "动态密码", "验证密码", "动态码", "校验码", "确认码", "授权码", "随机码",
        "安全码", "动态口令", "激活码", "提取码", "凭证码", "一次性密码", "通行码",
        // 繁体中文（港澳台）
        "驗證碼", "認證碼", "校驗碼", "確認碼", "授權碼", "隨機碼", "動態碼", "動態密碼",
        "驗證密碼", "一次性密碼", "一次性驗證碼", "安全碼", "動態口令", "啟動碼", "激活碼",
        "提取碼", "憑證碼", "通行碼", "認證密碼", "交易驗證碼", "登入驗證碼",
        // 日文
        "認証コード", "確認コード", "認証番号", "確認番号", "セキュリティコード",
        "ワンタイムパスワード", "パスコード", "二段階認証",
        // 韩文
        "인증번호", "인증코드", "확인코드", "승인번호", "보안코드", "일회용 비밀번호", "일회용비밀번호",
        // 泰文
        "รหัสยืนยัน", "รหัสผ่านครั้งเดียว"
    )

    private val CJK_SECONDARY_KEYWORDS = listOf(
        "口令", "密码", "密碼", "暗証番号"
    )

    private val CJK_ALL_KEYWORDS = CJK_PRIMARY_KEYWORDS + CJK_SECONDARY_KEYWORDS

    private const val GUARDED_CODE_PIN_PATTERN =
        """(?<!promo[-\s])(?<!promotion[-\s])(?<!promotional[-\s])(?<!discount[-\s])(?<!coupon[-\s])(?<!voucher[-\s])(?<!zip[-\s])(?<!postal[-\s])(?<!post[-\s])(?<!area[-\s])(?<!country[-\s])(?<!dial[-\s])(?<!error[-\s])(?<!err[-\s])(?<!status[-\s])(?<!fault[-\s])(?<!return[-\s])(?<!invite[-\s])(?<!invitation[-\s])(?<!referral[-\s])(?<!order[-\s])(?<!product[-\s])(?<!item[-\s])(?<!pickup[-\s])(?<!dress[-\s])(?<!source[-\s])(?<!swift[-\s])(?<!sort[-\s])(?:code|pin)"""

    // 字母分词语言特征词（英 / 西 / 葡 / 法 / 德 / 意 / 俄 / 越 / 印尼 / 马来等，严格要求非字母边界防单词内误伤）
    private val WORD_KEYWORD_PATTERN =
        """(?:verification\s+code|security\s+code|confirmation\s+code|authentication\s+code|auth\s+code|login\s+code|access\s+code|one-time\s+(?:password|code|pin)|verification\s+pin|temporary\s+(?:code|pin)|passcode|otp|$GUARDED_CODE_PIN_PATTERN|c[oó]digo|codice|clave|best[aä]tigungscode|sicherheitscode|verifizierungscode|pr[uü]fcode|einmalpasswort|tan|код\s+подтверждения|проверочный\s+код|одноразовый\s+код|код|mã\s+xác\s+(?:nhận|minh|thực)|kode\s+(?:verifikasi|keamanan|konfirmasi)|kod\s+pengesahan)"""

    private val WORD_KEYWORD_REGEX = Regex(
        """(?<![\p{L}\p{N}])$WORD_KEYWORD_PATTERN(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE
    )

    // 非验证码英文短语剥离（防止 Promo code SAVE20 / Zip code: 94043 / Error code: 50012 被识别为验证码）
    private val NON_OTP_ENGLISH_PHRASE_REGEX = Regex(
        """(?<![\p{L}\p{N}])(?:promo|promotion|promotional|discount|coupon|voucher|zip|postal|post|area|country|dial|error|err|status|fault|return|invite|invitation|referral|order|product|item|pickup|dress|source|swift|sort)[-\s]+(?:code|pin)(?:\s*(?:is|:|：)?\s*[A-Za-z0-9-]{2,12})?""",
        RegexOption.IGNORE_CASE
    )

    // URL 与裸域名端口剥离（防止 http://example.com:8080 或 https://...:8443 误提取端口号）
    private val URL_REGEX = Regex(
        """https?://[^\s\u3000<>"{}|\\^`\[\]]+|(?<![a-zA-Z0-9@])[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+:\d{2,5}(?:/[^\s\u3000]*)?""",
        RegexOption.IGNORE_CASE
    )

    // 时间戳剥离（防止 12:30:00 等时间数字干扰）
    private val TIMESTAMP_REGEX = Regex("""(?<!\d)\d{1,2}:\d{2}(?::\d{2})?(?!\d)""")

    // 常见时间/货币单位词拒绝正则与正文预剥离（防止 5mins / 10mins / 24hrs / 100usd 被当作字母数字混合码）
    private val TIME_OR_UNIT_SUFFIX_REGEX = Regex(
        """^\d+(?:min|mins|minute|minutes|sec|secs|hr|hrs|hour|hours|day|days|rmb|usd|hkd|eur|gbp|jpy|yuan)$""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_DURATION_UNIT_REGEX = Regex(
        """(?<![0-9a-zA-Z])\d+\s*(?:min|mins|minute|minutes|sec|secs|hr|hrs|hour|hours|day|days|rmb|usd|hkd|eur|gbp|jpy|yuan)(?![0-9a-zA-Z])""",
        RegexOption.IGNORE_CASE
    )

    // 常见客服电话与年份过滤集合，防止误提取
    private val EXCLUDE_NUMBERS = setOf(
        "10086", "10010", "10000", "10099", "12306", "12345", "95588", "95533",
        "95566", "95599", "95555", "95528", "95511", "95188", "95017",
        "2023", "2024", "2025", "2026", "2027", "2028", "2029", "2030"
    )

    // 首尾签名正则（限制括号内部不含嵌套括号，防止尾部正则跨段吞噬正文中部的【123456】）
    private val SIGNATURE_START_REGEX = Regex("""^(?:\[|【|〔|「|『|\()([^\[【〔「『\(\]】〕」』\)]+)(?:\]|】|〕|」|』|\))""")
    private val SIGNATURE_END_REGEX = Regex("""(?:\[|【|〔|「|『|\()([^\[【〔「『\(\]】〕」』\)]+)(?:\]|】|〕|」|』|\))$""")
    private val TAIL_NUMBER_REGEX = Regex("""(?:尾号|尾號|末四位|末四碼|后四位|後四位|後四碼|ending\s+in)(?:为|為|是)?\s*\d{3,6}""", RegexOption.IGNORE_CASE)
    private val SERIAL_NUMBER_REGEX = Regex(
        """(?:序号|序號|编号|編號|订单号|訂單號|流水号|流水號|单号|單號|工号|工號|批次号|批次號)(?:为|為|是|:|：)?\s*[A-Za-z0-9-]{3,12}""",
        RegexOption.IGNORE_CASE
    )
    private val BRACKET_CODE_LIKE_REGEX = Regex("""^(?:[A-Za-z]-)?\d{4,8}$""")
    private val GOOGLE_STYLE_CODE_REGEX = Regex("""^[A-Za-z]-(\d{4,8})$""")
    private val FOUR_TO_EIGHT_DIGITS_REGEX = Regex("""(?<![0-9a-zA-Z])[0-9]{4,8}(?![0-9a-zA-Z])""")

    private val CJK_PRIMARY_REGEX_ALT = CJK_PRIMARY_KEYWORDS.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
    private val CJK_SECONDARY_REGEX_ALT = CJK_SECONDARY_KEYWORDS.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    private const val DIGIT_CANDIDATE_GROUP = """([0-9]{3}-[0-9]{3}|[a-zA-Z]-[0-9]{4,8}|[0-9]{4,8})"""

    // 第一优先级：纯数字验证码、123-456 分段码、G-123456 谷歌格式（严禁跨句号/逗号边界桥接）
    private val DIGIT_CODE_REGEXES = listOf(
        // 1. 强验证码关键词后的纯数字/分段验证码（禁止跨越句读边界 [，。！？；,.!?;]）
        Regex(
            """(?:$CJK_PRIMARY_REGEX_ALT|(?<![\p{L}\p{N}])$WORD_KEYWORD_PATTERN(?![\p{L}\p{N}]))[^0-9，。！？；,.!?;\\r\\n]{0,28}?(?<![0-9a-zA-Z])(?<![0-9]-)$DIGIT_CANDIDATE_GROUP(?![0-9a-zA-Z])(?!-[0-9])""",
            RegexOption.IGNORE_CASE
        ),

        // 2. 验证码在前、关键词在后的格式：如 123456(登录验证码) / 123456 が確認コードです / 123456 is your verification code
        Regex(
            """(?<![0-9a-zA-Z])(?<![0-9]-)$DIGIT_CANDIDATE_GROUP(?![0-9a-zA-Z])(?!-[0-9])\s*(?:为您的|為您的|是您的|即为|即為|为本次|為本次|作为|作為|为登录|為登入|が(?:あなたの)?|は(?:あなたの)?|is\s+your\s+[\p{L}\s-]{0,24}?|es\s+tu\s+[\p{L}\s]{0,20}?|é\s+seu\s+[\p{L}\s]{0,20}?|est\s+votre\s+[\p{L}\s]{0,20}?|ist\s+ihr\s+[\p{L}\s]{0,20}?)?\s*(?:$CJK_PRIMARY_REGEX_ALT|$CJK_SECONDARY_REGEX_ALT|(?<![\p{L}\p{N}])$WORD_KEYWORD_PATTERN(?![\p{L}\p{N}]))""",
            RegexOption.IGNORE_CASE
        ),

        // 3. 正文中间括号/引号专门包裹的验证码：如 您的驗證碼是【123456】 / 인증번호 [888888] / 「123456」
        Regex("""[【\[\(（「『]$DIGIT_CANDIDATE_GROUP[】\]\)）」』]"""),

        // 4. 次级关键词（口令/密码/密碼/暗証番号）后的纯数字验证码（禁止跨句读边界）
        Regex("""(?:$CJK_SECONDARY_REGEX_ALT)[^0-9，。！？；,.!?;\\r\\n]{0,14}?(?<![0-9a-zA-Z])(?<![0-9]-)([0-9]{4,8})(?![0-9a-zA-Z])(?!-[0-9])"""),

        // 5. 引导动词/全角冒号/安全半角冒号紧跟纯数字（杜绝 URL 端口 :8080 与时间戳 12:30:00 误判）
        Regex(
            """(?:为|為|是|は|는|은|：|(?<![\p{L}\p{N}])(?:is|use|enter|input)(?![\p{L}\p{N}])|:(?!//)(?=\s)|(?<![0-9a-zA-Z./:]):(?!//))\s*(?<![0-9a-zA-Z])(?<![0-9]-)$DIGIT_CANDIDATE_GROUP(?![0-9a-zA-Z])(?!-[0-9])""",
            RegexOption.IGNORE_CASE
        )
    )

    // 第二优先级：仅当全文不存在任何有效纯数字验证码时，才匹配紧跟在强关键词后的字母数字混合验证码
    private val ALPHANUMERIC_CODE_REGEX = Regex(
        """(?:$CJK_PRIMARY_REGEX_ALT|(?<![\p{L}\p{N}])$WORD_KEYWORD_PATTERN(?![\p{L}\p{N}]))[^0-9a-zA-Z，。！？；,.!?;\\r\\n]{0,16}?(?<![0-9a-zA-Z])([0-9a-zA-Z]{4,8})(?![0-9a-zA-Z])""",
        RegexOption.IGNORE_CASE
    )

    fun isVerificationSms(body: String): Boolean {
        if (body.isBlank()) return false
        val scrubbed = body
            .replace(URL_REGEX, " ")
            .replace(NON_OTP_ENGLISH_PHRASE_REGEX, " ")
        return CJK_ALL_KEYWORDS.any { scrubbed.contains(it) } || WORD_KEYWORD_REGEX.containsMatchIn(scrubbed)
    }

    fun extractCode(body: String): String? {
        if (!isVerificationSms(body)) return null

        // 1. 预先剥离 URL、非验证码短语、时间戳、时间/货币单位词、尾号与序号
        var cleanBody = body
            .replace(URL_REGEX, " ")
            .replace(NON_OTP_ENGLISH_PHRASE_REGEX, " ")
            .replace(TIMESTAMP_REGEX, " ")
            .replace(TAIL_NUMBER_REGEX, " ")
            .replace(SERIAL_NUMBER_REGEX, " ")
            .replace(INLINE_DURATION_UNIT_REGEX, " ")
            .trim()

        // 剥离首尾发件方签名（若首尾括号内本身就是唯一验证码如【123456】是您的验证码，则保留）
        val startSig = SIGNATURE_START_REGEX.find(cleanBody)
        if (startSig != null) {
            val inner = startSig.groupValues[1].trim()
            val remainder = cleanBody.substring(startSig.range.last + 1).trim()
            val keepAsOtp = BRACKET_CODE_LIKE_REGEX.matches(inner) &&
                !EXCLUDE_NUMBERS.contains(inner) &&
                !FOUR_TO_EIGHT_DIGITS_REGEX.containsMatchIn(remainder)
            if (!keepAsOtp) {
                cleanBody = remainder
            }
        }
        val endSig = SIGNATURE_END_REGEX.find(cleanBody)
        if (endSig != null) {
            val inner = endSig.groupValues[1].trim()
            val beforeEnd = cleanBody.substring(0, endSig.range.first).trim()
            val keepAsOtp = BRACKET_CODE_LIKE_REGEX.matches(inner) &&
                !EXCLUDE_NUMBERS.contains(inner) &&
                !FOUR_TO_EIGHT_DIGITS_REGEX.containsMatchIn(beforeEnd)
            if (!keepAsOtp) {
                cleanBody = beforeEnd
            }
        }

        // 2. 优先匹配纯数字验证码（含 123-456 分段码与 G-123456 谷歌码），优先选择距离关键词最近的匹配
        for (idx in DIGIT_CODE_REGEXES.indices) {
            val regex = DIGIT_CODE_REGEXES[idx]
            val matches = regex.findAll(cleanBody).toList()
            val orderedCandidates = if (idx == 0 && matches.size > 1) {
                matches.sortedBy { it.value.length }
            } else {
                matches
            }
            for (match in orderedCandidates) {
                val normalized = normalizeDigitCandidate(match.groupValues.getOrNull(1)?.trim())
                if (isValidPureDigitCode(normalized)) {
                    return normalized
                }
            }
        }

        // 3. 纯数字兜底策略：提取正文中唯一孤立的 4~8 位纯数字（排除年份与特服号）
        val fallbackMatches = Regex("""(?<![0-9a-zA-Z])(?<![0-9]-)([0-9]{4,8})(?![0-9a-zA-Z])(?!-[0-9])""")
            .findAll(cleanBody)
            .map { it.groupValues[1] }
            .filter { isValidPureDigitCode(it) }
            .toList()
        if (fallbackMatches.size == 1) {
            return fallbackMatches.first()
        }

        // 4. 字母数字混合验证码兜底：仅在不存在纯数字验证码时启用，且强制排除时间单位词并要求至少 2 位数字
        for (match in ALPHANUMERIC_CODE_REGEX.findAll(cleanBody)) {
            val candidate = match.groupValues.getOrNull(1)?.trim()
            if (isValidAlphanumericCode(candidate)) {
                return candidate
            }
        }

        return null
    }

    private fun normalizeDigitCandidate(rawCandidate: String?): String? {
        if (rawCandidate.isNullOrBlank()) return null
        if (rawCandidate.length == 7 && rawCandidate[3] == '-' && rawCandidate.all { (it in '0'..'9') || it == '-' }) {
            return rawCandidate.replace("-", "")
        }
        GOOGLE_STYLE_CODE_REGEX.matchEntire(rawCandidate)?.let { m ->
            return m.groupValues[1]
        }
        return rawCandidate
    }

    private fun isValidPureDigitCode(code: String?): Boolean {
        if (code.isNullOrBlank()) return false
        if (code.length !in 4..8) return false
        if (!code.all { it in '0'..'9' }) return false
        if (EXCLUDE_NUMBERS.contains(code)) return false
        return true
    }

    private fun isValidAlphanumericCode(code: String?): Boolean {
        if (code.isNullOrBlank()) return false
        if (GOOGLE_STYLE_CODE_REGEX.matches(code)) {
            return isValidPureDigitCode(code.substring(2))
        }
        if (code.length !in 4..8) return false
        if (!code.all { (it in '0'..'9') || (it in 'a'..'z') || (it in 'A'..'Z') }) return false
        if (EXCLUDE_NUMBERS.contains(code)) return false
        if (TIME_OR_UNIT_SUFFIX_REGEX.matches(code)) return false
        val digitCount = code.count { it in '0'..'9' }
        val letterCount = code.count { (it in 'a'..'z') || (it in 'A'..'Z') }
        return digitCount >= 2 && letterCount >= 1
    }
}
