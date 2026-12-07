package com.purevoice.recorder.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbMicInfo(
    val deviceId: Int,
    val productName: String,
    val address: String = "",
    val type: Int = AudioDeviceInfo.TYPE_USB_DEVICE,
    val sampleRates: IntArray = intArrayOf(),
    val channelCounts: IntArray = intArrayOf()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UsbMicInfo) return false
        return deviceId == other.deviceId && productName == other.productName && address == other.address
    }

    override fun hashCode(): Int {
        var result = deviceId
        result = 31 * result + productName.hashCode()
        result = 31 * result + address.hashCode()
        return result
    }
}

/**
 * Tracks USB microphone connection state using AudioManager/AudioDeviceCallback.
 * Also exposes a manual "allow built-in mic" toggle for testing.
 */
class UsbAudioTracker(context: Context) {

    companion object {
        private const val TAG = "UsbAudioTracker"
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private val _connectedUsbMic = MutableStateFlow<UsbMicInfo?>(null)
    val connectedUsbMic: StateFlow<UsbMicInfo?> = _connectedUsbMic.asStateFlow()

    private val _allowBuiltinMicForTesting = MutableStateFlow(false)
    val allowBuiltinMicForTesting: StateFlow<Boolean> = _allowBuiltinMicForTesting.asStateFlow()

    @Volatile
    private var started = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { isUsbInputDevice(it) }) {
                Log.i(TAG, "USB input device added")
                refresh()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { isUsbInputDevice(it) }) {
                Log.i(TAG, "USB input device removed")
                refresh()
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        audioManager.registerAudioDeviceCallback(callback, handler)
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            audioManager.unregisterAudioDeviceCallback(callback)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister audio device callback", e)
        }
    }

    fun setAllowBuiltinMicForTesting(allow: Boolean) {
        _allowBuiltinMicForTesting.value = allow
    }

    /**
     * Returns the device ID to use for Oboe. -1 means system default (only when testing toggle is on).
     * Returns null when no USB mic is connected and testing is not allowed.
     */
    fun resolveInputDeviceId(): Int? {
        val usb = _connectedUsbMic.value
        if (usb != null) return usb.deviceId
        return if (_allowBuiltinMicForTesting.value) -1 else null
    }

    fun refresh() {
        val usb = findConnectedUsbMic()
        _connectedUsbMic.value = usb
        if (usb != null) {
            Log.i(TAG, "USB mic connected: id=${usb.deviceId} name=${usb.productName} addr=${usb.address}")
        } else {
            Log.i(TAG, "No USB mic connected")
        }
    }

    private fun findConnectedUsbMic(): UsbMicInfo? {
        val devices = try {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enumerate audio devices", e)
            return null
        }

        // Prefer TYPE_USB_DEVICE, then TYPE_USB_HEADSET.
        val usbDevice = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE && isUsbInputDevice(it) }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET && isUsbInputDevice(it) }
            ?: return null

        val name = usbDevice.productName?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "USB Microphone"

        return UsbMicInfo(
            deviceId = usbDevice.id,
            productName = name,
            address = usbDevice.address ?: "",
            type = usbDevice.type,
            sampleRates = usbDevice.sampleRates ?: intArrayOf(),
            channelCounts = usbDevice.channelCounts ?: intArrayOf()
        )
    }

    private fun isUsbInputDevice(device: AudioDeviceInfo): Boolean {
        if (!device.isSource) return false
        return when (device.type) {
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> true
            else -> false
        }
    }
}
