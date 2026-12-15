package com.carro.qdlink.core.protocol

import java.nio.ByteBuffer

/**
 * Wrapper JNI opcional hacia el motor nativo en Rust (`libqdlink_core.so`).
 *
 * Cuando el `.so` está empaquetado en `app/src/main/jniLibs/<abi>/libqdlink_core.so`,
 * permite ejecutar el transporte sobre el `fd` del USB AOA y el empaquetado `!BIN`/`5A5A`
 * + `writev` zero-copy directamente en Rust (cero GC, cero copias por frame H.264).
 * Si la librería nativa no está presente en el APK, [isAvailable] devuelve `false` y la app
 * usa automáticamente el motor Kotlin sin fallar.
 */
object NativeQdLinkBridge {

    interface Callback {
        fun onHandshaking(dialect: String)
        fun onActive(dialect: String, width: Int, height: Int, fps: Int, carWidth: Int, carHeight: Int)
        fun onTouch(action: Int, pointerId: Int, x: Int, y: Int)
        fun onKeyFrameRequest()
        fun onVideoControl(enabled: Boolean)
        fun onInfo(message: String)
        fun onClosed(reason: String)
    }

    val isAvailable: Boolean = try {
        System.loadLibrary("qdlink_core")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    external fun nativeStart(
        fd: Int,
        sdkInt: Int,
        phoneLong: Int,
        phoneShort: Int,
        brand: String,
        model: String,
        uuid: String,
        forcedProto: Int,
        callback: Callback,
    ): Long

    external fun nativeSendVideoDirect(
        handle: Long,
        directBuffer: ByteBuffer,
        offset: Int,
        length: Int,
        csdBytes: ByteArray?,
    ): Int

    external fun nativeUpdateFrameSize(handle: Long, width: Int, height: Int)
    external fun nativeSendProbe(handle: Long): Boolean
    external fun nativeStop(handle: Long)
}
