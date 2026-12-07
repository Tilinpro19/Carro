package com.carro.qdlink.core.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BluetoothAudioStatus(
    val supported: Boolean = true,
    val enabled: Boolean = false,
    val permissionGranted: Boolean = false,
    /** Dispositivos conectados por A2DP (audio multimedia). */
    val a2dpDevices: List<String> = emptyList(),
    /** Dispositivos conectados por HFP (llamadas / micrófono). */
    val hfpDevices: List<String> = emptyList(),
) {
    val a2dpConnected get() = a2dpDevices.isNotEmpty()
    val hfpConnected get() = hfpDevices.isNotEmpty()

    /** Texto corto para la UI/log. */
    fun summary(): String = when {
        !supported -> "Bluetooth no disponible"
        !permissionGranted -> "Falta permiso BLUETOOTH_CONNECT"
        !enabled -> "Bluetooth apagado"
        else -> "A2DP: ${a2dpDevices.ifEmpty { listOf("—") }.joinToString()} · HFP: ${hfpDevices.ifEmpty { listOf("—") }.joinToString()}"
    }
}

/**
 * Verifica que el teléfono esté enlazado al auto por A2DP (música) y HFP (llamadas).
 * El audio NO viaja por USB: la radio lo recibe por Bluetooth, como en la Fase 4 del plan.
 */
class BluetoothAudioMonitor(private val context: Context) {

    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _status = MutableStateFlow(BluetoothAudioStatus(supported = adapter != null))
    val status: StateFlow<BluetoothAudioStatus> = _status.asStateFlow()

    private var a2dp: BluetoothA2dp? = null
    private var headset: BluetoothHeadset? = null
    private var registered = false

    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dp = proxy as BluetoothA2dp
                BluetoothProfile.HEADSET -> headset = proxy as BluetoothHeadset
            }
            refresh()
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dp = null
                BluetoothProfile.HEADSET -> headset = null
            }
            refresh()
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refresh()
    }

    fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    fun start() {
        val a = adapter ?: return
        if (!registered) {
            val f = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(context, receiver, f, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        if (hasPermission()) {
            a.getProfileProxy(context, listener, BluetoothProfile.A2DP)
            a.getProfileProxy(context, listener, BluetoothProfile.HEADSET)
        }
        refresh()
    }

    @SuppressLint("MissingPermission")
    fun refresh() {
        val a = adapter
        if (a == null) { _status.value = BluetoothAudioStatus(supported = false); return }
        val perm = hasPermission()
        if (!perm) { _status.value = BluetoothAudioStatus(permissionGranted = false); return }
        _status.value = BluetoothAudioStatus(
            supported = true,
            enabled = a.isEnabled,
            permissionGranted = true,
            a2dpDevices = runCatching { a2dp?.connectedDevices?.map { it.name ?: it.address } }.getOrNull().orEmpty(),
            hfpDevices = runCatching { headset?.connectedDevices?.map { it.name ?: it.address } }.getOrNull().orEmpty(),
        )
    }

    fun stop() {
        if (registered) { runCatching { context.unregisterReceiver(receiver) }; registered = false }
        adapter?.let { a ->
            a2dp?.let { a.closeProfileProxy(BluetoothProfile.A2DP, it) }
            headset?.let { a.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        }
        a2dp = null; headset = null
    }
}
