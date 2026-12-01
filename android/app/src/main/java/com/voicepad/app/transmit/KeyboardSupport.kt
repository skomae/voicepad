package com.voicepad.app.transmit

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.voicepad.app.DebugLog
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Whether this device can present itself to a computer as a Bluetooth keyboard.
 *
 * Not every Android device can: the "type as keyboard" feature is the HID Device
 * role of the Bluetooth standard, and manufacturers are free to leave that role
 * out of their firmware. When it is missing there is nothing for VoicePad to
 * register as, and no settings can bring it back, so the button is not shown at
 * all and Settings says why.
 */
enum class KeyboardSupport {
    /** The Bluetooth stack hasn't answered yet (or needs permission to be asked). */
    UNKNOWN,
    SUPPORTED,

    /** Android 11 is the first version with the API that registers a keyboard app. */
    ANDROID_TOO_OLD,

    /** No Bluetooth adapter at all — a TV stick, an emulator, a Wi-Fi-only tablet. */
    NO_BLUETOOTH,

    /** Bluetooth is there, but without the HID Device profile: no keyboard role exists. */
    NO_HID_PROFILE,
    ;

    /** Whether to offer the keyboard button. Unknown counts as yes until the stack says otherwise. */
    val showsKeyboard: Boolean get() = this == SUPPORTED || this == UNKNOWN

    /**
     * Why the feature is off, in the detail Settings shows. Null when it works.
     * Written for someone who wants to know whether a firmware update could fix it.
     */
    fun explanation(deviceModel: String, androidVersion: String): String? = when (this) {
        SUPPORTED, UNKNOWN -> null

        ANDROID_TOO_OLD ->
            "Typing as a keyboard needs Android 11 or newer, because that is the first version with " +
                "the part of the system that lets an app register itself as a Bluetooth keyboard. " +
                "$deviceModel runs Android $androidVersion. Nothing in VoicePad can add it: the system " +
                "API simply isn't there. Updating the device to Android 11 or newer turns the feature on."

        NO_BLUETOOTH ->
            "Typing as a keyboard works over Bluetooth, and this device reports no Bluetooth adapter. " +
                "That is usually a Wi-Fi-only tablet, an emulator, or a device whose Bluetooth is " +
                "switched off in firmware. There is nothing to advertise as a keyboard over. Everything " +
                "else still works: recording, transcription, copying to the clipboard and sharing."

        NO_HID_PROFILE ->
            "VoicePad types by presenting itself to a computer as a Bluetooth keyboard, and that role " +
                "is optional in Android: it is the HID Device profile, and manufacturers are free to " +
                "leave it out of their firmware. This device's Bluetooth stack ($deviceModel, Android " +
                "$androidVersion) has Bluetooth, but it does not offer the keyboard role — the system " +
                "exposes headsets, audio and GATT, and nothing that can be registered as a keyboard, so " +
                "no computer would ever see this device in its Bluetooth list as one. No setting can turn " +
                "it on and VoicePad can't add it; only the manufacturer can ship a firmware build that " +
                "includes the profile. Everything else still works: recording, transcription, copying to " +
                "the clipboard, sharing, and typing into this device's own text fields."
    }
}

/** Bluetooth serial port / HID device roles need the same permission pair. */
private val bluetoothPermissions: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        emptyArray()
    }

private fun Context.hasBluetoothPermission(): Boolean =
    bluetoothPermissions.isEmpty() ||
        bluetoothPermissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

private fun Context.bluetoothAdapter(): BluetoothAdapter? =
    (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

/**
 * What can be decided without asking the Bluetooth stack: the Android version and
 * whether there is an adapter. Returns [KeyboardSupport.UNKNOWN] when only the
 * profile probe can tell.
 */
fun quickKeyboardSupport(context: Context): KeyboardSupport {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return KeyboardSupport.ANDROID_TOO_OLD
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)) {
        return KeyboardSupport.NO_BLUETOOTH
    }
    if (context.bluetoothAdapter() == null) return KeyboardSupport.NO_BLUETOOTH
    return KeyboardSupport.UNKNOWN
}

/**
 * Asks the Bluetooth stack for the HID Device profile and reports whether it exists.
 *
 * A device whose firmware left the profile out either refuses the proxy outright or
 * never answers; both mean the same thing here. Below Android 12 the permission
 * isn't needed; from then on a missing permission means "can't tell yet", because
 * the button asks for it when tapped.
 */
suspend fun probeKeyboardSupport(context: Context, timeoutMs: Long = 1500): KeyboardSupport {
    // A registration attempt already proved this stack can't be a keyboard.
    if (context.getSharedPreferences("keyboard", Context.MODE_PRIVATE).getBoolean("noHidProfile", false)) {
        return KeyboardSupport.NO_HID_PROFILE
    }
    val quick = quickKeyboardSupport(context)
    if (quick != KeyboardSupport.UNKNOWN) return quick
    val adapter = context.bluetoothAdapter() ?: return KeyboardSupport.NO_BLUETOOTH
    DebugLog.i("VoicePadKeyboard", "probe: permission=${context.hasBluetoothPermission()}")

    // true: the stack handed out a keyboard; false: it says there is none; null: it
    // wouldn't say (no permission, or it never answered).
    val answered: Boolean? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Boolean?> { cont ->
            val listener = object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                    runCatching { adapter.closeProfileProxy(profile, proxy) }
                    if (cont.isActive) cont.resume(proxy != null)
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            val asked = try {
                adapter.getProfileProxy(context, listener, BluetoothProfile.HID_DEVICE)
            } catch (e: Throwable) {
                // Android 12+ wants BLUETOOTH_CONNECT for this one. Without it there is
                // no way to ask, so the answer stays unknown until the button asks.
                DebugLog.i("VoicePadKeyboard", "probe refused: $e")
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            DebugLog.i("VoicePadKeyboard", "HID profile proxy asked=$asked sdk=${Build.VERSION.SDK_INT}")
            // Refused outright: this stack has no HID Device profile to hand out.
            if (!asked && cont.isActive) cont.resume(false)
        }
    }
    DebugLog.i("VoicePadKeyboard", "HID profile probe: $answered")
    return when (answered) {
        true -> KeyboardSupport.SUPPORTED
        false -> KeyboardSupport.NO_HID_PROFILE
        // Asked, never answered: the stack is slow or disabled mid-boot. Don't hide
        // the button over that; the registration attempt reports the truth if tapped.
        null -> KeyboardSupport.UNKNOWN
    }
}
