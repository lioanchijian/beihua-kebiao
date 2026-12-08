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
# 高德地图 SDK 可选定位模块未随地图包引入，R8 不需要为此阻断 release
-dontwarn com.amap.api.location.**
-dontwarn com.autonavi.**
# 高德 2D 地图通过 JNI 按类名回调，混淆后会在 MapView 初始化/销毁时触发 native SIGABRT。
# 这些类必须保持原名，不能用 R8 的短名。
-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }
-keep class com.loc.** { *; }
