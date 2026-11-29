# 北化课表 release rules
# Keep app entry points/reflection metadata; the app uses direct calls and WebView bridges.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class com.buct.course.** { *; }
# 小组件兼容壳：老实例绑的是旧包名组件，不能被混淆/裁掉
-keep class com.tyust.course.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn org.conscrypt.**
