package app.nectar.calls.matrix

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where a call is heard: earpiece, speaker or a headset. Element Call picks
 * (its own menu, or a sensible default for voice and video) from the list
 * given here, and Android is told to use that. Main thread only.
 */
class CallAudio(context: Context, private val onDevicesChanged: (String) -> Unit) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val power = context.getSystemService(PowerManager::class.java)
    private val proximity = if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
        power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "nectar:call")
    } else {
        null
    }
    private var selected: Int? = null
    private var running = false
    private var previousMode = AudioManager.MODE_NORMAL

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .build()

    private val changes = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = announce()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = announce()
    }

    fun start() {
        if (running) return
        running = true
        previousMode = audio.mode
        audio.requestAudioFocus(focus) // Pauses music.
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        audio.registerAudioDeviceCallback(changes, handler)
    }

    fun stop() {
        if (!running) return
        running = false
        audio.unregisterAudioDeviceCallback(changes)
        holdProximity(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = false
            stopSco()
        }
        audio.mode = previousMode
        audio.abandonAudioFocusRequest(focus)
    }

    /** Sends the list again, for a page that has only just started listening. */
    fun announce() {
        if (running) onDevicesChanged(json(devices()))
    }

    fun select(id: Int) {
        selected = id
        apply()
    }

    /** The web view sets up its own audio when sound starts, which resets the choice; make it again. */
    fun reapply() = apply()

    private fun apply() {
        if (!running) return
        val device = devices().firstOrNull { it.id == selected } ?: return
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.setCommunicationDevice(device)
        } else {
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) startSco() else stopSco()
        }
        // Turns the screen off against your ear.
        holdProximity(device.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
    }

    @Suppress("DEPRECATION")
    private fun startSco() {
        audio.startBluetoothSco()
        audio.isBluetoothScoOn = true
    }

    @Suppress("DEPRECATION")
    private fun stopSco() {
        if (!audio.isBluetoothScoOn) return
        audio.isBluetoothScoOn = false
        audio.stopBluetoothSco()
    }

    private fun holdProximity(hold: Boolean) {
        val lock = proximity ?: return
        if (hold && !lock.isHeld) {
            lock.acquire(MAX_CALL_MS)
        } else if (!hold && lock.isHeld) {
            lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
        }
    }

    /** Usable devices, most likely wanted first, one of each kind. */
    private fun devices(): List<AudioDeviceInfo> {
        val all = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio.availableCommunicationDevices
        } else {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }
        return all.filter { it.type in ORDER }
            .distinctBy { it.type to it.productName }
            .sortedBy { ORDER.indexOf(it.type) }
    }

    private companion object {
        const val MAX_CALL_MS = 6 * 60 * 60 * 1000L

        val ORDER = buildList {
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add(AudioDeviceInfo.TYPE_HEARING_AID)
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            add(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }

        /** Element Call's `OutputDevice` list. */
        fun json(devices: List<AudioDeviceInfo>): String = JSONArray().apply {
            devices.forEach { device ->
                val speaker = device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                val earpiece = device.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                put(
                    JSONObject()
                        .put("id", device.id.toString())
                        .put(
                            "name",
                            when {
                                speaker -> "Speaker"
                                earpiece -> "Earpiece"
                                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                                    device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
                                else -> device.productName.toString().ifBlank { "Headset" }
                            },
                        )
                        .put("isSpeaker", speaker)
                        .put("isEarpiece", earpiece)
                        .put("isExternalHeadset", !speaker && !earpiece),
                )
            }
        }.toString()
    }
}
