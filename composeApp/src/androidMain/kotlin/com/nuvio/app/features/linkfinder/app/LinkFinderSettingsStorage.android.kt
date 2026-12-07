package com.nuvio.app.features.linkfinder.app

/**
 * Android is not a Nuvio LF target (Windows + iPad only). This keeps the Android target compiling; settings live
 * in memory for the process lifetime. Swap for SharedPreferences (see MetaScreenSettingsStorage.android.kt) if an
 * Android build is ever wanted.
 */
internal actual object LinkFinderSettingsStorage {
    private var payload: String? = null

    actual fun loadPayload(): String? = payload

    actual fun savePayload(payload: String) {
        this.payload = payload
    }
}
