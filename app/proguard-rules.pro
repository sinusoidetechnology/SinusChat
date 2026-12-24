-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*
-renamesourcefileattribute SourceFile

-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
-dontwarn org.jni_zero.JniZeroJni
-keep class org.signal.libsignal.** { *; }
-keep class net.zetetic.database.** { *; }
-keep class org.torproject.** { *; }
-keep class net.freehaven.tor.control.** { *; }
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.duckduckgo.translatekit.** { *; }

-keep class com.google.crypto.tink.shaded.protobuf.InvalidProtocolBufferException
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite { <fields>; }

-keep public class * implements com.bumptech.glide.module.GlideModule

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class org.bouncycastle.crypto.kems.mlkem.** { *; }
-keep class org.bouncycastle.crypto.kems.MLKEM* { *; }
-keep class org.bouncycastle.crypto.signers.mldsa.** { *; }
-keep class org.bouncycastle.crypto.signers.MLDSA* { *; }
-keep class org.bouncycastle.crypto.generators.MLKEM* { *; }
-keep class org.bouncycastle.crypto.generators.MLDSA* { *; }
-keep class org.bouncycastle.crypto.params.MLKEM* { *; }
-keep class org.bouncycastle.crypto.params.MLDSA* { *; }
-dontwarn org.bouncycastle.**
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
