-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod
-keep class com.example.GhostApplication { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.capture.** { *; }
-keep class com.example.data.** { *; }
-keep class com.example.models.** { *; }
-keep class com.example.config.** { *; }
-keep class com.example.engine.** { *; }
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
