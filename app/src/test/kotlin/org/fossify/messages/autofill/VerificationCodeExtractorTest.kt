package org.fossify.messages.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class VerificationCodeExtractorTest {

    @Test
    fun testSignatureNumberExclusion() {
        // 关键防御：签名是 10086、12306 等特服号时，绝不能误判为验证码
        assertEquals(
            "654321",
            VerificationCodeExtractor.extractCode("【10086】尊敬的客户，您本次办理业务的验证码为 654321，请于5分钟内完成验证。")
        )

        assertEquals(
            "8989",
            VerificationCodeExtractor.extractCode("【12306】您的购票登录动态口令是 8989，请勿向任何人泄露。")
        )

        assertEquals(
            "998877",
            VerificationCodeExtractor.extractCode("【95588】您申请网银转账，动态密码是[998877]，切勿告知他人。")
        )
    }

    @Test
    fun testCardTailAndYearExclusion() {
        // 排除卡尾号 8888 和年份 2026
        assertEquals(
            "345678",
            VerificationCodeExtractor.extractCode("【招商银行】您尾号8888的账户于2026年申请消费分期，授权码为 345678。")
        )
    }

    @Test
    fun testCommonSmsTemplates() {
        // 京东验证码
        assertEquals(
            "123456",
            VerificationCodeExtractor.extractCode("【京东】123456(登录验证码)，请于20分钟内填写，如非本人操作请忽略。")
        )

        // 微信/支付宝/通用
        assertEquals(
            "7890",
            VerificationCodeExtractor.extractCode("〔微信支付〕确认码：7890，如非本人操作请联系客服。")
        )

        // 英文短信
        assertEquals(
            "4321",
            VerificationCodeExtractor.extractCode("Your Google verification code is 4321. Don't share it.")
        )

        // Google G-xxxxxx 格式
        assertEquals(
            "582910",
            VerificationCodeExtractor.extractCode("G-582910 is your Google verification code.")
        )

        // 中间中括号包裹
        assertEquals(
            "567890",
            VerificationCodeExtractor.extractCode("您的验证码是【567890】，有效期10分钟。")
        )
    }

    @Test
    fun testNonVerificationSms() {
        // 普通短信不应误提取
        assertNull(VerificationCodeExtractor.extractCode("今天晚上7点在老地方聚餐，别迟到哦！"))
        assertNull(VerificationCodeExtractor.extractCode("【顺丰速运】您的快递已到达丰巢快递柜，请凭提货码取件。"))
        assertNull(VerificationCodeExtractor.extractCode(""))
    }

    @Test
    fun testTraditionalChineseAndMultilingualTemplates() {
        // 港澳台繁体中文（含末四碼卡号干扰排除）
        assertEquals(
            "839201",
            VerificationCodeExtractor.extractCode("【中國移動香港】您的驗證碼為 839201，請於5分鐘內輸入，切勿向他人透露。")
        )
        assertEquals(
            "471920",
            VerificationCodeExtractor.extractCode("【國泰世華】您末四碼8888之信用卡網路交易一次性密碼為 471920，請勿告知他人。")
        )
        assertEquals(
            "6028",
            VerificationCodeExtractor.extractCode("「LINE」認證碼：6028，請於30分鐘內完成輸入。")
        )

        // 日文（Docomo / Yahoo! JAPAN / LINE JP 等）
        assertEquals(
            "591024",
            VerificationCodeExtractor.extractCode("【NTTドコモ】認証コード：591024 有効期限は10分間です。")
        )
        assertEquals(
            "738291",
            VerificationCodeExtractor.extractCode("738291 があなたの確認コードです。他人に教えないでください。")
        )

        // 韩文（Kakao / Naver / 韩国运营商）
        assertEquals(
            "304918",
            VerificationCodeExtractor.extractCode("[Web발신] 카카오 인증번호 [304918]를 입력해주세요.")
        )
        assertEquals(
            "918273",
            VerificationCodeExtractor.extractCode("네이버 인증번호는 918273 입니다.")
        )

        // WhatsApp 分段验证码（自动去除中间短横线）与常见西/德/俄/东南亚语种
        assertEquals(
            "482910",
            VerificationCodeExtractor.extractCode("Your WhatsApp code: 482-910. Don't share this code with others.")
        )
        assertEquals(
            "654321",
            VerificationCodeExtractor.extractCode("Tu código de verificación es 654321.")
        )
        assertEquals(
            "192837",
            VerificationCodeExtractor.extractCode("Ihr Bestätigungscode lautet: 192837")
        )
        assertEquals(
            "564738",
            VerificationCodeExtractor.extractCode("Ваш код подтверждения: 564738")
        )
        assertEquals(
            "847261",
            VerificationCodeExtractor.extractCode("Mã xác nhận của bạn là 847261.")
        )
    }

    @Test
    fun testDurationUnitAndOrderSerialExclusion() {
        // 时间单位词（5mins / 10mins / 15min / 2hours / 24hrs / 30sec / 3days）绝不能被提取为验证码
        assertEquals(
            "839201",
            VerificationCodeExtractor.extractCode("Your verification code (valid for 5mins): 839201")
        )
        assertEquals(
            "482910",
            VerificationCodeExtractor.extractCode("Your OTP expires in 10mins. Use 482910")
        )
        assertNull(VerificationCodeExtractor.extractCode("Your verification code will arrive in 5mins"))
        assertNull(VerificationCodeExtractor.extractCode("Security code valid for 15min / 2hours / 24hrs / 30sec / 3days."))

        // 订单号/编号（A1024 / NO1234）在真实纯数字验证码前绝不抢占匹配
        assertEquals(
            "839201",
            VerificationCodeExtractor.extractCode("Your verification code for order A1024 is 839201")
        )
        assertEquals(
            "654321",
            VerificationCodeExtractor.extractCode("【商城】您的验证码（编号NO1234）：654321")
        )
    }

    @Test
    fun testEarlyKeywordSentenceBridgingPrevention() {
        // 前置“验证码已发送”绝不跨越分句误提取序号 8901
        assertEquals(
            "654321",
            VerificationCodeExtractor.extractCode("【银行】验证码已发送至尾号1234手机，序号8901，登录验证码：654321")
        )
    }

    @Test
    fun testUrlPortTimestampAndPromoZipErrorCodeExclusion() {
        // URL 端口与时间戳绝不误提取为验证码
        assertNull(VerificationCodeExtractor.extractCode("http://example.com:8080"))
        assertNull(VerificationCodeExtractor.extractCode("Your OTP portal: https://auth.example.com:8443/login"))
        assertNull(VerificationCodeExtractor.extractCode("【系统】您的验证码通知已于 12:30:00 发出，请注意查收"))

        // 促销码、邮编、错误码绝不误判为短信验证码
        assertFalse(VerificationCodeExtractor.isVerificationSms("Promo code SAVE20"))
        assertNull(VerificationCodeExtractor.extractCode("Promo code SAVE20"))
        assertFalse(VerificationCodeExtractor.isVerificationSms("Zip code: 94043"))
        assertNull(VerificationCodeExtractor.extractCode("Zip code: 94043"))
        assertFalse(VerificationCodeExtractor.isVerificationSms("Error code: 50012"))
        assertNull(VerificationCodeExtractor.extractCode("Error code: 50012"))
    }
}
