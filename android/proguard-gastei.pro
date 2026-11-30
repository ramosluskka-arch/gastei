
# ---- Gastei (v54): o R8 embaralha os nomes do código, mas o Capacitor encontra plugins e métodos pelo nome ----
-keep class com.getcapacitor.** { *; }
-keep class com.capacitorjs.** { *; }
-keep @com.getcapacitor.annotation.CapacitorPlugin public class * {
    @com.getcapacitor.PluginMethod public <methods>;
    @com.getcapacitor.annotation.ActivityCallback <methods>;
    @com.getcapacitor.annotation.PermissionCallback <methods>;
}
-keep public class * extends com.getcapacitor.Plugin
-keep class com.gastei.app.MainActivity { *; }
-keep class com.gastei.app.GasteiWidgetProvider { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class org.apache.cordova.** { *; }
-dontwarn org.apache.cordova.**
