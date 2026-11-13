package io.github.ruperstilcki.endoscopeviewer.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

private val Context.dataStore by preferencesDataStore(name = "viewer_settings")

data class ViewTransform(
    val rotation: Int = 0,
    val mirrorH: Boolean = false,
    val mirrorV: Boolean = false,
)

class ViewerSettings(context: Context) {
    private val store = context.applicationContext.dataStore

    suspend fun loadTransform(): ViewTransform {
        val p = store.data.first()
        return ViewTransform(p[ROTATION] ?: 0, p[MIRROR_H] ?: false, p[MIRROR_V] ?: false)
    }

    suspend fun saveTransform(t: ViewTransform) {
        store.edit {
            it[ROTATION] = t.rotation
            it[MIRROR_H] = t.mirrorH
            it[MIRROR_V] = t.mirrorV
        }
    }

    /** Preferred stream mode per camera model (VID:PID). */
    suspend fun loadMode(deviceId: String): String? = store.data.first()[modeKey(deviceId)]

    suspend fun saveMode(deviceId: String, modeKey: String) {
        store.edit { it[modeKey(deviceId)] = modeKey }
    }

    private fun modeKey(deviceId: String): Preferences.Key<String> = stringPreferencesKey("mode_$deviceId")

    /**
     * App chosen inside this app to open photos or videos, as a flattened ComponentName.
     * Kept here because some Android builds (e.g. Xiaomi HyperOS) silently forget "Always".
     */
    suspend fun loadViewer(video: Boolean): String? = store.data.first()[viewerKey(video)]

    suspend fun saveViewer(video: Boolean, component: String?) {
        store.edit { if (component == null) it.remove(viewerKey(video)) else it[viewerKey(video)] = component }
    }

    private fun viewerKey(video: Boolean) = stringPreferencesKey(if (video) "viewer_video" else "viewer_photo")

    private companion object {
        val ROTATION = intPreferencesKey("rotation")
        val MIRROR_H = booleanPreferencesKey("mirror_h")
        val MIRROR_V = booleanPreferencesKey("mirror_v")
    }
}
