# Keep JNI bridge methods called from native code
-keep class org.linuxmobile.core.vm.NativeVmBridge { *; }
-keep class org.linuxmobile.core.model.** { *; }
-keep class org.linuxmobile.core.vnc.** { *; }

# Preserve line numbers for diagnostic logs
-keepattributes SourceFile,LineNumberTable
