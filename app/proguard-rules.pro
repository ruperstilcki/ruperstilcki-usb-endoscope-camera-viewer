# JNI: native code calls back into these classes / fields by name.
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class io.github.ruperstilcki.endoscopeviewer.camera.UvcCamera {
    void onRecordFrame(java.nio.ByteBuffer, long);
}
