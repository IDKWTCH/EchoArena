# EchoArena ProGuard / R8 rules
-keep class com.echoarena.app.service.BleArenaService { *; }
-keep class com.echoarena.app.core.NativeRustCore { *; }
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
-dontwarn java.awt.**
