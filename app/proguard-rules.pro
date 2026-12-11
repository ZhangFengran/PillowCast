# 枕边声 (PillowCast) — R8 / ProGuard rules

-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# Keep WebView @JavascriptInterface bridge methods used by WebViewDouyinParser
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep WorkManager workers & Hilt EntryPoints
-keep class io.github.zhangfengran.pillowcast.core.media.update.CollectionUpdateWorker { *; }
-keep class io.github.zhangfengran.pillowcast.core.media.auth.BilibiliSessionKeepAliveWorker { *; }
-keep @dagger.hilt.EntryPoint interface * { *; }

# Keep Kotlinx Serialization models & generated serializers
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.zhangfengran.pillowcast.core.media.backup.**$$serializer { *; }
-keepclassmembers class io.github.zhangfengran.pillowcast.core.media.backup.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.zhangfengran.pillowcast.core.media.backup.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio optional platform warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
