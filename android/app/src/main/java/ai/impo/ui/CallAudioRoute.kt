package ai.impo.ui

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

internal val callHeadsets = listOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_HEARING_AID,
)

internal fun callHeadset(types: Collection<Int>): Int? = callHeadsets.firstOrNull { it in types }

internal class CallAudioRoute(context: Context) {
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var bluetooth = false
    private val changes = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = route()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = route()
    }

    fun start() {
        route()
        manager.registerAudioDeviceCallback(changes, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        manager.unregisterAudioDeviceCallback(changes)
        if (Build.VERSION.SDK_INT >= 31) runCatching { manager.clearCommunicationDevice() }
        else { useBluetooth(false); @Suppress("DEPRECATION") { manager.isSpeakerphoneOn = false } }
    }

    private fun route() {
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = manager.availableCommunicationDevices
            val wanted = callHeadset(devices.map { it.type }) ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            val device = devices.firstOrNull { it.type == wanted } ?: return
            if (manager.communicationDevice?.id != device.id) runCatching { manager.setCommunicationDevice(device) }
            return
        }
        val headset = callHeadset(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type })
        @Suppress("DEPRECATION")
        manager.isSpeakerphoneOn = headset == null
        useBluetooth(headset == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
    }

    @Suppress("DEPRECATION")
    private fun useBluetooth(on: Boolean) {
        if (bluetooth == on) return
        bluetooth = on
        if (on) manager.startBluetoothSco() else manager.stopBluetoothSco()
        manager.isBluetoothScoOn = on
    }
}
