package io.zer0.muse.live

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import io.zer0.common.Logger

internal data class LiveRoute(val kind: Kind, val deviceId: Int? = null, val name: String = "") {
    enum class Kind { SPEAKER, EARPIECE, HEADSET }

    companion object {
        val SPEAKER = LiveRoute(Kind.SPEAKER)
        val EARPIECE = LiveRoute(Kind.EARPIECE)
        val HEADSET = LiveRoute(Kind.HEADSET)
        val entries = listOf(SPEAKER, EARPIECE, HEADSET)
    }
}

@Suppress("DEPRECATION")
internal class LiveAudioRoutes(
    private val context: Context,
    private val manager: AudioManager,
    private val changed: (LiveRoute?, Set<LiveRoute>, Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val modern = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) CommunicationDevice() else null
    private var selected: LiveRoute? = null

    @Volatile private var requestedDevice: AudioDeviceInfo? = null
    private var speakerBefore = false
    private var scoStarted = false
    private var observing = false
    private var routeFailed = false
    private var fallbackPending = false
    private var track: AudioTrack? = null

    @Volatile var current: LiveRoute? = null
        private set

    private val confirm = Runnable {
        val wanted = selected ?: return@Runnable
        refresh()
        if (wanted != current) {
            selected = null
            routeFailed = true
            releaseSelection()
            refresh()
        }
    }
    private val devicesChanged = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
    }
    private val trackChanged = AudioRouting.OnRoutingChangedListener { refresh() }

    fun start() {
        if (observing) return
        speakerBefore = manager.isSpeakerphoneOn
        observing = true
        manager.registerAudioDeviceCallback(devicesChanged, main)
        modern?.start()
        refresh()
    }

    fun setTrack(track: AudioTrack?) {
        main.post {
            safely {
                this.track?.removeOnRoutingChangedListener(trackChanged)
                this.track = track.takeIf { observing }
                this.track?.let {
                    it.addOnRoutingChangedListener(trackChanged, main)
                    if (modern == null) it.setPreferredDevice(requestedDevice)
                }
                true
            }
            if (observing) refresh()
        }
    }

    fun prepareTrack(track: AudioTrack) {
        if (modern == null) safely { track.setPreferredDevice(requestedDevice) }
    }

    fun select(route: LiveRoute) {
        if (!observing) return
        main.removeCallbacks(confirm)
        val success = safely {
            val device = devices().firstOrNull { it.route() == route } ?: return@safely false
            if (modern != null) modern.set(device) else selectLegacy(device, route)
        }
        if (!success && modern == null) {
            selected = null
            releaseSelection()
        }
        routeFailed = !success
        if (success) {
            selected = route
            main.postDelayed(confirm, 2_000L)
        }
        refresh()
    }

    private fun selectLegacy(device: AudioDeviceInfo, route: LiveRoute): Boolean {
        requestedDevice = device
        if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            if (!manager.isBluetoothScoAvailableOffCall) return false
            if (!manager.isBluetoothScoOn && !scoStarted) {
                manager.startBluetoothSco()
                scoStarted = true
            }
            manager.isBluetoothScoOn = true
        } else if (scoStarted) {
            manager.isBluetoothScoOn = false
            manager.stopBluetoothSco()
            scoStarted = false
        }
        manager.isSpeakerphoneOn = route == LiveRoute.SPEAKER
        return track?.setPreferredDevice(device) ?: true
    }

    private fun refresh() {
        if (!observing) return
        val devices: List<AudioDeviceInfo>
        val actual: LiveRoute?
        try {
            devices = this.devices()
            actual = if (modern != null) modern.current() else legacyRoute(devices)
        } catch (failure: RuntimeException) {
            Logger.w("MuseLive", "Unable to read audio routes (${failure.javaClass.simpleName})")
            current = null
            changed(null, emptySet(), true)
            return
        }
        val available = devices.mapNotNull { it.route() }.toSet()
        val previous = current
        if (selected != null && selected !in available) {
            val removedHeadset = selected?.kind == LiveRoute.Kind.HEADSET
            selected = null
            if (removedHeadset && !fallbackPending && LiveRoute.EARPIECE in available) {
                // 拔掉耳机后先落到听筒，避免私密内容突然从扬声器外放。
                fallbackPending = true
                main.post {
                    fallbackPending = false
                    if (observing && selected == null) select(LiveRoute.EARPIECE)
                }
            } else {
                routeFailed = true
                releaseSelection()
            }
        } else if (selected == null && previous?.kind == LiveRoute.Kind.HEADSET && actual?.kind == LiveRoute.Kind.SPEAKER &&
            !fallbackPending && LiveRoute.EARPIECE in available
        ) {
            // 未手动选路时拔掉耳机：系统若回落到扬声器，立即改落听筒。
            fallbackPending = true
            main.post {
                fallbackPending = false
                if (observing && selected == null) select(LiveRoute.EARPIECE)
            }
        }
        current = actual
        changed(actual, available, routeFailed)
    }

    private fun legacyRoute(devices: List<AudioDeviceInfo>): LiveRoute? =
        track?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING }?.routedDevice?.route() ?: when {
            manager.isSpeakerphoneOn -> LiveRoute.SPEAKER
            manager.isBluetoothScoOn -> devices.singleOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }?.route()
                ?: LiveRoute.HEADSET
            else -> devices.firstOrNull { it.type in WIRED_TYPES }?.route()
                ?: LiveRoute.EARPIECE.takeIf { route -> devices.any { it.route() == route } }
                ?: LiveRoute.SPEAKER.takeIf { route -> devices.any { it.route() == route } }
        }

    private fun devices(): List<AudioDeviceInfo> =
        if (modern != null) modern.devices() else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()

    fun stop() {
        if (!observing) return
        observing = false
        main.removeCallbacks(confirm)
        track?.removeOnRoutingChangedListener(trackChanged)
        track = null
        modern?.stop()
        manager.unregisterAudioDeviceCallback(devicesChanged)
        releaseSelection()
        selected = null
        current = null
    }

    private fun releaseSelection() {
        safely {
            if (modern != null && requestedDevice != null) modern.clear()
            if (modern == null && requestedDevice != null) {
                if (scoStarted) {
                    manager.isBluetoothScoOn = false
                    manager.stopBluetoothSco()
                    scoStarted = false
                }
                track?.setPreferredDevice(null)
                manager.isSpeakerphoneOn = speakerBefore
            }
            requestedDevice = null
            true
        }
    }

    private inline fun safely(block: () -> Boolean): Boolean = try {
        block()
    } catch (error: RuntimeException) {
        Logger.w("MuseLive", "Live route change failed (${error.javaClass.simpleName})")
        false
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class CommunicationDevice {
        private val listener = AudioManager.OnCommunicationDeviceChangedListener { refresh() }

        fun start() = manager.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
        fun stop() = manager.removeOnCommunicationDeviceChangedListener(listener)
        fun devices(): List<AudioDeviceInfo> = manager.availableCommunicationDevices
        fun current(): LiveRoute? = manager.communicationDevice?.route()
        fun clear() = manager.clearCommunicationDevice()

        fun set(device: AudioDeviceInfo): Boolean = manager.setCommunicationDevice(device).also {
            if (it) requestedDevice = device
        }
    }

    companion object {
        private val WIRED_TYPES =
            setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)

        private fun AudioDeviceInfo.route(): LiveRoute? = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> LiveRoute.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> LiveRoute.EARPIECE
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            -> LiveRoute(LiveRoute.Kind.HEADSET, id, productName.toString())
            else -> null
        }
    }
}
