package ing.plexus.vpn.storage

import android.content.Context
import java.util.UUID

/** Stable random installation id used exclusively as local ordering input
 * (endpoint tie-break spreading). It is never transmitted, never leaves this
 * preferences file and carries no information about the user or device. */
class InstallationIdentityStore(context: Context) {
    private val preferences = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    val id: String by lazy {
        preferences.getString(KeyId, null) ?: UUID.randomUUID().toString().also { generated ->
            preferences.edit().putString(KeyId, generated).apply()
        }
    }

    private companion object {
        const val PreferencesName = "installation-identity"
        const val KeyId = "id"
    }
}
