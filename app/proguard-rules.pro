# FingerprintManager (reprint library, deprecated on Android P+)
-dontwarn android.hardware.fingerprint.FingerprintManager$AuthenticationCallback
-dontwarn android.hardware.fingerprint.FingerprintManager$AuthenticationResult
-dontwarn android.hardware.fingerprint.FingerprintManager$CryptoObject
-dontwarn android.hardware.fingerprint.FingerprintManager

# Apache HTTP Client / Android HTTP Client R8 conflict
-dontwarn org.apache.http.**
-dontwarn android.net.http.**
-dontwarn org.slf4j.**

# OkHttp (DingTalk Stream WebSocket)
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }
-keepattributes *Annotation*
-keepclassmembers class ** {
    @org.greenrobot.eventbus.Subscribe <methods>;
}
-keep enum org.greenrobot.eventbus.ThreadMode { *; }

# Keep `Companion` object fields of serializable classes.
# This avoids serializer lookup through `getDeclaredClasses` as done for named companion objects.
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# Keep `serializer()` on companion objects (both default and named) of serializable classes.
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep `INSTANCE.serializer()` of serializable objects.
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# Gson
-keep class org.fossify.commons.models.SimpleContact { *; }
-keep class org.fossify.messages.models.Attachment { *; }
-keep class org.fossify.messages.models.MessageAttachment { *; }

# ez-vcard's parameter registries use reflection to enumerate public constants
# and create runtime values for unknown TYPE/MEDIATYPE parameters.
-keepclassmembers,allowobfuscation class ezvcard.parameter.* extends ezvcard.parameter.VCardParameter {
    public static final <fields>;
    <init>(java.lang.String);
}

-keepclassmembers,allowobfuscation class ezvcard.parameter.* extends ezvcard.parameter.MediaTypeParameter {
    <init>(java.lang.String, java.lang.String, java.lang.String);
}

# The app is an independently signed GPL fork. Strip upstream branding warnings
# and their hard-coded payload from minified production builds.
-assumenosideeffects class org.fossify.commons.extensions.ActivityKt {
    public static final void showModdedAppWarning(org.fossify.commons.activities.BaseSimpleActivity);
    public static final void showSideloadingDialog(android.app.Activity);
}

# Commons also ships a Compose variant of the same check. The Messages UI does
# not use it, but Compose keep rules can otherwise retain its warning payload in
# the release DEX. Treat both entry points as side-effect free so R8 discards the
# unused check and its embedded message.
-assumenosideeffects class org.fossify.commons.compose.extensions.ActivityExtensionsKt {
    public static final void fakeVersionCheck(android.content.Context, kotlin.jvm.functions.Function0);
}

-assumenosideeffects class org.fossify.commons.compose.extensions.ComposeActivityExtensionsKt {
    public static final void FakeVersionCheck(androidx.compose.runtime.Composer, int);
}
# 飞书官方长连接 SDK 使用 Gson 反射解析事件模型；仅精准保留收消息长连接事件闭包与握手模型，
# 允许 R8 裁剪掉上千个未使用的飞书群管理/审批/文档 REST 模型以缩减安装包体积。
-keepattributes Signature,*Annotation*
-keep class com.lark.oapi.event.model.** { *; }
-keep class com.lark.oapi.service.im.v1.model.P2MessageReceiveV1* { *; }
-keep class com.lark.oapi.service.im.v1.model.EventMessage* { *; }
-keep class com.lark.oapi.service.im.v1.model.EventSender* { *; }
-keep class com.lark.oapi.service.im.v1.model.MentionEvent* { *; }
-keep class com.lark.oapi.service.im.v1.model.UserId* { *; }
-keep class com.lark.oapi.service.im.v1.model.LarkAgentContext* { *; }
-keep class com.lark.oapi.ws.model.** { *; }
-keep class com.lark.oapi.core.response.** { *; }

# Keep BaseSimpleActivity class name for SimpleActivity.getPackageName() caller check.
-keepnames class org.fossify.commons.activities.BaseSimpleActivity

# WorkManager 反射实例化所有自定义 Worker / CoroutineWorker，必须保留类名与双参构造器。
-keep class org.fossify.messages.** extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# org.fossify:mmslib 内置了旧版 android.net.(LinkProperties|LinkAddress|RouteInfo|ProxyProperties) 同名类；
# 严禁 R8 将其重命名混淆，避免与系统 framework android.net.* 签名冲突引发 ART VerifyError。
-dontwarn android.net.**
-keep class android.net.** { *; }


