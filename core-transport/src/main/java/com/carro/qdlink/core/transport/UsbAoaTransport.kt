package com.carro.qdlink.core.transport

import android.content.Context
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** Metadatos que la radio anuncia al iniciar el modo AOA. Clave para identificar la variante QDLink. */
data class AccessoryInfo(
    val manufacturer: String?,
    val model: String?,
    val description: String?,
    val version: String?,
    val uri: String?,
    val serial: String?,
) {
    override fun toString(): String =
        "manufacturer=$manufacturer model=$model version=$version description=$description uri=$uri serial=$serial"

    companion object {
        fun from(a: UsbAccessory): AccessoryInfo = AccessoryInfo(
            manufacturer = a.manufacturer,
            model = a.model,
            description = a.description,
            version = a.version,
            uri = a.uri,
            // getSerial() requiere permiso concedido; puede lanzar SecurityException.
            serial = runCatching { a.serial }.getOrNull(),
        )
    }
}

/**
 * Transporte Android Open Accessory: la radio actúa como USB host y el teléfono como accesorio.
 * Requiere que el permiso sobre [accessory] ya esté concedido (automático si la app fue lanzada
 * por el intent USB_ACCESSORY_ATTACHED, o tras UsbManager.requestPermission).
 */
class UsbAoaTransport(
    context: Context,
    private val accessory: UsbAccessory,
    sniffer: HexSniffer? = null,
) : StreamTransport(
    sniffer = sniffer,
    // CRÍTICO: La radio Neusoft QDLink envía paquetes exactamente de 512 bytes (MaxPacketSize USB 2.0)
    // sin ZLP. Con un buffer mayor (ej. 16 KB), el driver f_accessory se queda bloqueado esperando
    // llenar el buffer y nunca entrega la respuesta de la radio.
    readBufferSize = 512,
) {

    private val usbManager = context.getSystemService(UsbManager::class.java)

    val info: AccessoryInfo = AccessoryInfo.from(accessory)

    override fun openStreams(): Streams {
        if (!usbManager.hasPermission(accessory)) {
            throw IOException("sin permiso USB para el accesorio ${info.model ?: info.manufacturer ?: "AOA"}")
        }
        var pfd = usbManager.openAccessory(accessory)
        if (pfd == null) {
            // En muchos teléfonos openAccessory() devuelve null brevemente tras conectar o reconectar.
            repeat(3) { attempt ->
                runCatching { Thread.sleep(250L * (attempt + 1)) }
                pfd = usbManager.openAccessory(accessory)
                if (pfd != null) return@repeat
            }
        }
        val opened = pfd
            ?: throw IOException("openAccessory devolvió null tras reintentos (accesorio ocupado o desconectado)")
        val fd = opened.fileDescriptor
        return Streams(
            input = FileInputStream(fd),
            output = FileOutputStream(fd),
            resource = opened,
            description = "AOA ${info.manufacturer}/${info.model} v${info.version}",
        )
    }
}
