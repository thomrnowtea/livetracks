package com.thomrnowtea.livetracks.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

data class AudioOutputDevice(
    val id: Int,
    val name: String,
    val type: String,
    val channelCounts: List<Int>,
    val sampleRates: List<Int>,
    val encodings: List<Int>,
)

class AudioHardwareMonitor(
    context: Context,
    private val onChanged: (List<AudioOutputDevice>) -> Unit,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val lifecycleLock = Any()
    private var callback: AudioDeviceCallback? = null

    fun start() {
        val registered: AudioDeviceCallback
        synchronized(lifecycleLock) {
            if (callback != null) return
            registered = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = publish(this)
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = publish(this)
            }
            callback = registered
            try {
                // Registration stays inside the lifecycle lock so stop() cannot
                // unregister before this call and leave a callback registered but
                // no longer owned by the monitor.
                audioManager.registerAudioDeviceCallback(registered, handler)
            } catch (error: RuntimeException) {
                callback = null
                runCatching { audioManager.unregisterAudioDeviceCallback(registered) }
                throw error
            }
        }
        publish(registered)
    }

    fun stop() {
        val registered = synchronized(lifecycleLock) {
            callback.also { callback = null }
        } ?: return
        // unregister may race a callback already queued on the main looper. The
        // identity check in publish prevents that stale callback from escaping.
        runCatching { audioManager.unregisterAudioDeviceCallback(registered) }
    }

    fun nativeOutputSampleRate(): Int = audioManager
        .getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
        ?.toIntOrNull()
        ?: 0

    private fun publish(owner: AudioDeviceCallback) {
        synchronized(lifecycleLock) {
            if (callback !== owner) return
        }
        val snapshot = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { device ->
                AudioOutputDevice(
                    id = device.id,
                    name = device.productName?.toString().orEmpty().ifBlank { "Android output" },
                    type = typeName(device.type),
                    channelCounts = device.channelCounts.distinct().sorted(),
                    sampleRates = device.sampleRates.distinct().sorted(),
                    encodings = device.encodings.distinct().sorted(),
                )
            }
            .sortedBy(AudioOutputDevice::id)
        synchronized(lifecycleLock) {
            if (callback !== owner) return
            // stop() waits for an in-flight publication to finish, so it never
            // returns while a stale hardware snapshot can still escape.
            onChanged(snapshot)
        }
    }

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in speaker"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB audio device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset/DAC"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP (preview only)"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE (preview only)"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        else -> "Android device type $type"
    }
}
