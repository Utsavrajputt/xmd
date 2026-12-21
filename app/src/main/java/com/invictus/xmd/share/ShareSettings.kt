package com.invictus.xmd.share

import android.content.Context
import com.invictus.xmd.share.receive.ReceiveMode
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

    /** Default true: a new device has to be allowed on the phone before it can reach anything. */
    var requireApproval: Boolean
        get() = prefs.getBoolean(KEY_REQUIRE_APPROVAL, true)
        set(v) { prefs.edit().putBoolean(KEY_REQUIRE_APPROVAL, v).apply() }

    /** ON: files from an allowed device are saved right away. OFF: each file needs Accept on this phone. */
    var directSave: Boolean
        get() = prefs.getBoolean(KEY_DIRECT_SAVE, true)
        set(v) { prefs.edit().putBoolean(KEY_DIRECT_SAVE, v).apply() }

    /** Where uploads without an explicit folder go. */
    var receiveMode: ReceiveMode
        get() = ReceiveMode.parse(prefs.getString(KEY_RECEIVE_MODE, null))
        set(v) { prefs.edit().putString(KEY_RECEIVE_MODE, v.name).apply() }

    /** Subfolder of the downloads directory that Transfer shares; "" shares the whole directory. */
    var sharedSubfolder: String
        get() = prefs.getString(KEY_SUBFOLDER, "") ?: ""
        set(v) { prefs.edit().putString(KEY_SUBFOLDER, v).apply() }

    /** Default false: with no Wi-Fi/hotspot, serve on this phone only (127.0.0.1) instead of waiting. */
    var allowLocalOnly: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_ONLY, false)
        set(v) { prefs.edit().putBoolean(KEY_LOCAL_ONLY, v).apply() }

    /** Default false: serve over HTTPS with a self-signed certificate (browsers warn once). */
    var useHttps: Boolean
        get() = prefs.getBoolean(KEY_HTTPS, false)
        set(v) { prefs.edit().putBoolean(KEY_HTTPS, v).apply() }

    /** Default true: advertise this phone to nearby XMD phones on the same Wi-Fi (they still need approval). */
    var discoverable: Boolean
        get() = prefs.getBoolean(KEY_DISCOVERABLE, true)
        set(v) { prefs.edit().putBoolean(KEY_DISCOVERABLE, v).apply() }

    /** Random password for the stored certificate file, created on first use. */
    fun tlsPassword(): CharArray {
        prefs.getString(KEY_TLS_PW, null)?.let { return it.toCharArray() }
        val bytes = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
        val pw = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        prefs.edit().putString(KEY_TLS_PW, pw).apply()
        return pw.toCharArray()
    }

    /** Start the server when the Transfer screen opens. */
    var autoStart: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START, false)
        set(v) { prefs.edit().putBoolean(KEY_AUTO_START, v).apply() }

    var approvalNotifications: Boolean
        get() = prefs.getBoolean(KEY_APPROVAL_NOTIF, true)
        set(v) { prefs.edit().putBoolean(KEY_APPROVAL_NOTIF, v).apply() }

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

    fun addListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(l)

    fun removeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(l)

    companion object {
        const val DEFAULT_PORT = 8000
        private const val PREFS = "xmd_share"
        private const val KEY_PORT = "port"
        private const val KEY_READ_ONLY = "read_only"
        private const val KEY_KEEP_AWAKE = "keep_awake"
        private const val KEY_REQUIRE_APPROVAL = "require_approval"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_LOCAL_ONLY = "local_only"
        private const val KEY_HTTPS = "use_https"
        private const val KEY_DISCOVERABLE = "discoverable"
        private const val KEY_TLS_PW = "tls_pw"
        private const val KEY_DIRECT_SAVE = "direct_save"
        private const val KEY_RECEIVE_MODE = "receive_mode"
        private const val KEY_SUBFOLDER = "shared_subfolder"
        private const val KEY_APPROVAL_NOTIF = "approval_notif"
        private const val KEY_PW_HASH = "pw_hash"
        private const val KEY_PW_SALT = "pw_salt"
    }
}
