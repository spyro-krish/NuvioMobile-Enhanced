package com.nuvio.app.features.linkfinder.app

/**
 * Android is not a Nuvio LF target (Windows + iPad only). This keeps the Android target compiling; settings and
 * the best-links cache live in memory for the process lifetime. Swap for SharedPreferences (see
 * MetaScreenSettingsStorage.android.kt) if an Android build is ever wanted.
 */
internal actual object LinkFinderSettingsStorage {
    private var payload: String? = null
    private var cachePayload: String? = null

    actual fun loadPayload(): String? = payload

    actual fun savePayload(payload: String) {
        this.payload = payload
    }

    actual fun loadCachePayload(): String? = cachePayload

    actual fun saveCachePayload(payload: String) {
        cachePayload = payload
    }
}
