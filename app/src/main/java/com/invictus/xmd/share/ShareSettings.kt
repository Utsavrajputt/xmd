package com.invictus.xmd.share

import android.content.Context
import com.invictus.xmd.share.server.PasswordHasher
import com.invictus.xmd.share.server.PasswordStore

/** Wi-Fi Transfer preferences. Read live by the server, so toggles apply without a restart. */
class ShareSettings(context: Context) : PasswordStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT).takeIf { it in 1024..65535 } ?: DEFAULT_PORT
        set(v) { prefs.edit().putInt(KEY_PORT, v.coerceIn(1024, 65535)).apply() }

    /** Default true: nothing can be uploaded, renamed, moved or deleted until the user opts in. */
    var readOnly: Boolean
        get() = prefs.getBoolean(KEY_READ_ONLY, true)
        set(v) { prefs.edit().putBoolean(KEY_READ_ONLY, v).apply() }

    var keepAwake: Boolean
        get() = prefs.getBoolean(KEY_KEEP_AWAKE, true)
        set(v) { prefs.edit().putBoolean(KEY_KEEP_AWAKE, v).apply() }

    override val hasPassword: Boolean get() = prefs.contains(KEY_PW_HASH)

    /** Blank or null clears the password. */
    fun setPassword(password: String?) {
        if (password.isNullOrEmpty()) {
            prefs.edit().remove(KEY_PW_HASH).remove(KEY_PW_SALT).apply()
        } else {
            val (salt, hash) = PasswordHasher.hash(password)
            prefs.edit().putString(KEY_PW_SALT, salt).putString(KEY_PW_HASH, hash).apply()
        }
    }

    override fun verifyPassword(password: String): Boolean {
        val salt = prefs.getString(KEY_PW_SALT, null) ?: return false
        val hash = prefs.getString(KEY_PW_HASH, null) ?: return false
        return PasswordHasher.verify(password, salt, hash)
    }

    companion object {
        const val DEFAULT_PORT = 8000
        private const val PREFS = "xmd_share"
        private const val KEY_PORT = "port"
        private const val KEY_READ_ONLY = "read_only"
        private const val KEY_KEEP_AWAKE = "keep_awake"
        private const val KEY_PW_HASH = "pw_hash"
        private const val KEY_PW_SALT = "pw_salt"
    }
}
