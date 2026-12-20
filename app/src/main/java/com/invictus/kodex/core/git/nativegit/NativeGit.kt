package com.invictus.kodex.core.git.nativegit

import android.content.Context
import android.system.Os
import android.util.Base64
import com.invictus.kodex.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Runs the real `git` binary bundled in the native edition (`-PnativeGit=true`).
 *
 * Android only lets an app execute files that live in its native-library dir, and that dir only
 * holds `lib*.so` names. So `git` ships as `libgit.so` and the HTTPS helper as
 * `libgit-remote-https.so`; [prepare] symlinks them under the names git looks for
 * (`git`, `git-remote-https`, `git-remote-http`) in a private exec dir that becomes `GIT_EXEC_PATH`.
 *
 * Nothing else in the app calls this yet (spike); it only exists in the native edition, and every
 * entry point reports "not bundled" instead of throwing when the binary is missing, so callers can
 * fall back to JGit.
 */
object NativeGit {
    private const val GIT_LIB = "libgit.so"
    private const val REMOTE_LIB = "libgit-remote-https.so"

    /**
     * Android's own cacerts dir is named with the OLD OpenSSL subject hash, which OpenSSL 3 (bundled
     * here) never looks up, so TLS failed with "unable to get local issuer certificate". Instead we
     * export the platform trust store (system + user CAs) to one PEM file and hand it to git via
     * `GIT_SSL_CAINFO`. [CA_PATH] is only the last-resort fallback if the export fails.
     */
    private const val CA_PATH = "/system/etc/security/cacerts"
    private const val CA_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private const val PREFS = "native_git"
    private const val KEY_ENABLED = "enabled"

    @Volatile private var appContext: Context? = null

    /** User switch (Settings > Diagnostics): off forces JGit everywhere. Default on in the native edition. */
    @Volatile
    var enabled: Boolean = true
        private set

    /** Call once from [android.app.Application.onCreate]. */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        enabled = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean(KEY_ENABLED, value)?.apply()
    }

    /** The app context when native git may be used right now (native edition, switch on, binary present), else null. */
    fun contextIfUsable(): Context? {
        if (!BuildConfig.NATIVE_GIT || !enabled) return null
        val ctx = appContext ?: return null
        return ctx.takeIf { isAvailable(it) }
    }

    data class Output(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val millis: Long,
        val timedOut: Boolean = false,
    ) {
        val ok: Boolean get() = exitCode == 0 && !timedOut
    }

    /** The bundled `git` executable, or null (normal edition, or the binary didn't get extracted). */
    fun binary(context: Context): File? {
        if (!BuildConfig.NATIVE_GIT) return null
        val f = File(context.applicationInfo.nativeLibraryDir, GIT_LIB)
        return f.takeIf { it.exists() && it.canExecute() }
    }

    fun isAvailable(context: Context): Boolean = binary(context) != null

    private class Dirs(val exec: File, val home: File, val templates: File, val caBundle: File?)

    /** Creates the exec dir with its symlinks (repointed when the app was updated and the lib dir moved). */
    private fun prepare(context: Context): Dirs {
        val base = File(context.filesDir, "native-git").apply { mkdirs() }
        val exec = File(base, "exec").apply { mkdirs() }
        val home = File(base, "home").apply { mkdirs() }
        // Empty on purpose: the binary's baked-in template path doesn't exist, and `git init` would warn about it.
        val templates = File(base, "templates").apply { mkdirs() }
        // Repos live on shared storage where the file owner is not this app's uid; without this git
        // refuses them as "dubious ownership".
        val gitConfig = File(home, ".gitconfig")
        // untrackedCache: lets `git status` skip directories whose mtime hasn't changed (big win on large repos).
        // It's an optional index extension, so JGit (the fallback) still reads the index fine.
        // checkout.workers=0: parallel checkout on every core (rebase/merge/checkout of many files).
        // fsyncMethod=batch: one flash sync for a batch of new objects instead of one per object.
        // fetch.writeCommitGraph: history / merge-base / log stay fast after a fetch.
        val wanted = "[safe]\n\tdirectory = *\n" +
            "[core]\n\tuntrackedCache = true\n\tpreloadIndex = true\n\tfsyncMethod = batch\n" +
            "[checkout]\n\tworkers = 0\n" +
            "[fetch]\n\twriteCommitGraph = true\n"
        if (!gitConfig.exists() || gitConfig.readText() != wanted) gitConfig.writeText(wanted)
        val libDir = context.applicationInfo.nativeLibraryDir
        val links = mapOf(
            "git" to File(libDir, GIT_LIB),
            "git-remote-https" to File(libDir, REMOTE_LIB),
            "git-remote-http" to File(libDir, REMOTE_LIB),
        )
        for ((name, target) in links) {
            val link = File(exec, name)
            val current = runCatching { Os.readlink(link.path) }.getOrNull()
            if (current != target.path) {
                link.delete()
                Os.symlink(target.path, link.path)
            }
        }
        return Dirs(exec, home, templates, caBundle(base))
    }

    /** PEM bundle of the platform trust store; rebuilt weekly (or when missing). Null if it can't be made. */
    @Synchronized
    private fun caBundle(base: File): File? {
        val f = File(base, "cacert.pem")
        if (f.length() > 0 && System.currentTimeMillis() - f.lastModified() < CA_MAX_AGE_MS) return f
        return try {
            val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val sb = StringBuilder()
            var count = 0
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val cert = ks.getCertificate(aliases.nextElement()) ?: continue
                sb.append("-----BEGIN CERTIFICATE-----\n")
                sb.append(Base64.encodeToString(cert.encoded, Base64.DEFAULT))
                sb.append("-----END CERTIFICATE-----\n")
                count++
            }
            if (count == 0) {
                f.takeIf { it.length() > 0 }
            } else {
                val tmp = File(base, "cacert.pem.tmp")
                tmp.writeText(sb.toString())
                if (tmp.renameTo(f)) f else f.takeIf { it.length() > 0 }
            }
        } catch (t: Throwable) {
            f.takeIf { it.length() > 0 }
        }
    }

    /**
     * Runs `git <args>` (in [workDir] when given) and waits for it. Credentials never go on the
     * command line: pass them through [extraEnv] (e.g. `GIT_CONFIG_COUNT` / `GIT_CONFIG_KEY_0`).
     */
    suspend fun run(
        context: Context,
        args: List<String>,
        workDir: File? = null,
        extraEnv: Map<String, String> = emptyMap(),
        timeoutMs: Long = 120_000,
    ): Output = withContext(Dispatchers.IO) {
        val bin = binary(context)
            ?: return@withContext Output(127, "", "native git is not bundled in this build", 0)
        val started = System.nanoTime()
        val dirs = try {
            prepare(context)
        } catch (t: Throwable) {
            return@withContext Output(126, "", "could not prepare git exec dir: $t", 0)
        }
        val pb = ProcessBuilder(listOf(bin.path) + args)
        if (workDir != null) pb.directory(workDir)
        pb.environment().apply {
            put("GIT_EXEC_PATH", dirs.exec.path)
            put("PATH", dirs.exec.path + ":/system/bin")
            put("HOME", dirs.home.path)
            put("TMPDIR", context.cacheDir.path)
            put("GIT_TEMPLATE_DIR", dirs.templates.path)
            put("GIT_CONFIG_NOSYSTEM", "1")
            put("GIT_TERMINAL_PROMPT", "0")
            if (dirs.caBundle != null) put("GIT_SSL_CAINFO", dirs.caBundle.path) else put("GIT_SSL_CAPATH", CA_PATH)
            put("GIT_EDITOR", ":")
            put("GIT_SEQUENCE_EDITOR", ":")
            put("LC_ALL", "C")
            putAll(extraEnv)
        }
        val process = try {
            pb.start()
        } catch (t: Throwable) {
            return@withContext Output(126, "", "could not start git: $t", 0)
        }
        runCatching { process.outputStream.close() }
        // readText keeps the output byte-exact (git -z output holds NULs and paths may contain newlines).
        var out = ""
        var err = ""
        val readOut = thread(name = "native-git-out") { out = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("") }
        val readErr = thread(name = "native-git-err") { err = runCatching { process.errorStream.bufferedReader().readText() }.getOrDefault("") }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) process.destroyForcibly()
        readOut.join(2_000)
        readErr.join(2_000)
        Output(
            exitCode = if (finished) process.exitValue() else -1,
            stdout = out,
            stderr = err,
            millis = (System.nanoTime() - started) / 1_000_000,
            timedOut = !finished,
        )
    }
}
