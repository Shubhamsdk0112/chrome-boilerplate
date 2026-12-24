/*
 *     Copyright (C) 2026 Gramophone yt-dlp importer contributors
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.extras.player.eq

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.akanework.gramophone.extras.R
import org.akanework.gramophone.extras.player.ui.HeadphoneActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Which headphones the music is playing on, and the correction chosen for
 * them. Every device keeps its own; the phone's speaker never gets one.
 */
object HeadphoneSound {

    private const val TAG = "HeadphoneSound"
    const val FILE = "extras_headphones.json"
    private const val SETTINGS_ROW = "extras_headphones"
    private const val SETTLE_MS = 1500L

    /** [name] is null for a plain cable, which does not say what is on the other end. */
    data class Device(val key: String, val name: String?)

    /** [line] is the model as the list has it, so the list itself is only read when picking. */
    data class Choice(val device: Device, val line: String, val on: Boolean) {
        val profile: HeadphoneProfile? = HeadphoneList.parse(line)
        val model: String get() = line.substringBefore('\t')
    }

    data class State(val device: Device? = null, val choices: List<Choice> = emptyList()) {
        val current: Choice? get() = device?.let { d -> choices.firstOrNull { it.device.key == d.key } }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** What the player applies right now. Read for every buffer of sound. */
    @Volatile var profile: HeadphoneProfile? = null
        private set

    // One at a time, so a device change and a tap never overwrite each other.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var started = false
    private var list: HeadphoneList? = null

    /** Called from Application.onCreate; returns at once. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        scope.launch { publish(State(playingOn(audio), read(app))) }
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = look()
                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = look()
                private fun look() {
                    scope.launch { publish(_state.value.copy(device = playingOn(audio))) }
                    // It can be told about headphones a moment before the music moves over to them.
                    scope.launch {
                        delay(SETTLE_MS)
                        publish(_state.value.copy(device = playingOn(audio)))
                    }
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    /** Gives [device] a model from the list, switched on. */
    fun choose(context: Context, device: Device, line: String) = change(context) { all ->
        all.filterNot { it.device.key == device.key } + Choice(device, line, on = true)
    }

    fun setOn(context: Context, device: Device, on: Boolean) = change(context) { all ->
        all.map { if (it.device.key == device.key) it.copy(on = on) else it }
    }

    fun forget(context: Context, device: Device) = change(context) { all -> all.filterNot { it.device.key == device.key } }

    /** Six thousand models; takes a moment the first time. */
    suspend fun models(context: Context): HeadphoneList = withContext(Dispatchers.IO) {
        list ?: context.applicationContext.assets.open("headphones.bin").use { raw ->
            HeadphoneList(GZIPInputStream(raw).bufferedReader().readText())
        }.also { list = it }
    }

    /** The row in Audio settings. */
    fun bind(fragment: PreferenceFragmentCompat) {
        val row = fragment.findPreference<Preference>(SETTINGS_ROW) ?: return
        row.setOnPreferenceClickListener {
            fragment.startActivity(Intent(fragment.requireContext(), HeadphoneActivity::class.java))
            true
        }
        fragment.lifecycleScope.launch {
            state.collect { s ->
                val choice = s.current
                row.summary = when {
                    choice != null && choice.on -> fragment.getString(R.string.eq_row_on, choice.model)
                    choice != null -> fragment.getString(R.string.eq_row_off, choice.model)
                    else -> fragment.getString(R.string.eq_row_summary)
                }
            }
        }
    }

    // ------------------------------------------------------------------

    private fun change(context: Context, edit: (List<Choice>) -> List<Choice>) {
        val app = context.applicationContext
        scope.launch {
            val choices = edit(_state.value.choices)
            publish(_state.value.copy(choices = choices))
            save(app, choices)
        }
    }

    private fun publish(state: State) {
        _state.value = state
        profile = state.current?.takeIf { it.on }?.profile
    }

    private fun playingOn(audio: AudioManager): Device? {
        val used = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                audio.getAudioDevicesForAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                )
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        // Older Android does not say; it plays on whatever was plugged in or paired.
        return used.ifEmpty { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).sortedBy { rank(it.type) } }
            .firstNotNullOfOrNull(::describe)
    }

    private fun rank(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID -> 0
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> 1
        else -> 2
    }

    private fun describe(device: AudioDeviceInfo): Device? {
        val name = device.productName?.toString()?.trim().orEmpty()
        return when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID ->
                Device("bt:$name", name)
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE ->
                Device("usb:$name", name.removePrefix("USB-Audio - "))
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> Device("wired", null)
            else -> null
        }
    }

    private fun read(app: Context): List<Choice> {
        val file = File(app.filesDir, FILE)
        if (!file.isFile) return emptyList()
        return runCatching {
            val saved = JSONArray(file.readText())
            (0 until saved.length()).map { saved.getJSONObject(it) }.map { o ->
                Choice(
                    Device(o.getString("device"), o.optString("name").takeIf { it.isNotEmpty() }),
                    o.getString("model"), o.optBoolean("on", true),
                )
            }.filter { it.profile != null }
        }.onFailure { Log.w(TAG, "could not read $FILE", it) }.getOrDefault(emptyList())
    }

    private fun save(app: Context, choices: List<Choice>) {
        val out = JSONArray()
        choices.forEach { c ->
            out.put(JSONObject().put("device", c.device.key).put("name", c.device.name.orEmpty()).put("model", c.line).put("on", c.on))
        }
        runCatching {
            val tmp = File(app.filesDir, "$FILE.tmp")
            tmp.writeText(out.toString())
            val file = File(app.filesDir, FILE)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { Log.w(TAG, "could not write $FILE", it) }
    }
}
