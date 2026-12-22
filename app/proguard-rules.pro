# Reglas ProGuard / R8 para QDLink Carro

# Mantener los métodos JNI y la interfaz de callbacks invocada por nombre desde libqdlink_core.so (Rust)
-keep class com.carro.qdlink.core.protocol.NativeQdLinkBridge {
    native <methods>;
}
-keep interface com.carro.qdlink.core.protocol.NativeQdLinkBridge$Callback {
    *;
}
-keep class * implements com.carro.qdlink.core.protocol.NativeQdLinkBridge$Callback {
    *;
}
