package com.invictus.kodex.core.git.nativegit

import android.content.Context
import com.invictus.kodex.core.git.GitResult
import com.invictus.kodex.core.git.GitSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Self-test for the native git binary, shown in Settings > Diagnostics > Git logs (native edition only).
 * Proves, on the actual device, that git starts, can commit / branch / merge / rebase, can reach
 * GitHub over HTTPS, and how its speed compares with JGit on a real repo.
 */
object NativeGitSpike {
    private val IDENT = listOf(
        "-c", "user.name=Kodex", "-c", "user.email=kodex@example.invalid",
        "-c", "commit.gpgsign=false", "-c", "init.defaultBranch=main",
    )

    /** [repoPath] (optional) is a work tree to time `git status` on, native vs JGit. [log] gets one line at a time. */
    suspend fun run(context: Context, repoPath: String?, log: (String) -> Unit) {
        val bin = NativeGit.binary(context)
        if (bin == null) {
            log("FAIL  native git is not bundled (libgit.so missing in ${context.applicationInfo.nativeLibraryDir})")
            return
        }
        log("binary  ${bin.path}")

        suspend fun step(name: String, dir: File?, vararg args: String, show: Boolean = false): NativeGit.Output {
            val r = NativeGit.run(context, IDENT + args.toList(), dir)
            val head = if (r.ok) "OK    " else "FAIL  "
            log("$head$name  (${r.millis} ms)")
            val text = (if (r.ok && show) r.stdout else if (!r.ok) (r.stderr.ifBlank { r.stdout }) else "").trim()
            if (text.isNotEmpty()) text.lines().take(12).forEach { log("        $it") }
            return r
        }

        step("git --version", null, "--version", show = true)
        step("git version --build-options", null, "version", "--build-options", show = true)

        // Scratch repo: commit, branch, merge, rebase.
        val dir = File(context.cacheDir, "native-git-spike").apply { deleteRecursively(); mkdirs() }
        withContext(Dispatchers.IO) { File(dir, "a.txt").writeText("a\n") }
        step("init", dir, "init", "-q")
        step("add a", dir, "add", "-A")
        step("commit c1", dir, "commit", "-q", "-m", "c1")
        step("branch feature", dir, "checkout", "-q", "-b", "feature")
        withContext(Dispatchers.IO) { File(dir, "b.txt").writeText("b\n") }
        step("add b", dir, "add", "-A")
        step("commit f1", dir, "commit", "-q", "-m", "f1")
        step("back to main", dir, "checkout", "-q", "main")
        withContext(Dispatchers.IO) { File(dir, "c.txt").writeText("c\n") }
        step("add c", dir, "add", "-A")
        step("commit m1", dir, "commit", "-q", "-m", "m1")
        step("merge --no-ff feature", dir, "merge", "--no-ff", "-m", "merge feature", "feature")
        step("checkout feature", dir, "checkout", "-q", "feature")
        step("rebase main", dir, "rebase", "main")
        step("log", dir, "log", "--oneline", "--graph", "--all", "-n", "6", show = true)
        withContext(Dispatchers.IO) { dir.deleteRecursively() }

        // HTTPS: proves git-remote-https, TLS and the system CA store.
        step("ls-remote https (public repo)", null, "ls-remote", "--heads", "https://github.com/octocat/Hello-World.git", show = true)

        // Speed on a real repo, native vs JGit.
        val repo = repoPath?.trim()?.takeIf { it.isNotEmpty() }?.let { File(it) }
        if (repo != null) {
            if (!File(repo, ".git").exists()) {
                log("FAIL  $repo is not a git work tree")
                return
            }
            log("--- git status on $repo")
            repeat(2) { i ->
                val r = NativeGit.run(context, listOf("status", "--porcelain=v2", "--branch"), repo)
                val n = r.stdout.lines().count { it.isNotBlank() && !it.startsWith("#") }
                log("native  run ${i + 1}: ${r.millis} ms  exit ${r.exitCode}  $n changed paths")
                if (!r.ok) r.stderr.trim().lines().take(5).forEach { log("        $it") }
            }
            log("--- git log -n 300 on $repo")
            repeat(2) { i ->
                val r = NativeGit.run(context, listOf("log", "--format=%H", "-n", "300"), repo)
                log("native  log run ${i + 1}: ${r.millis} ms  exit ${r.exitCode}  ${r.stdout.lines().count { it.isNotBlank() }} commits")
            }
            val session = GitSession(repo)
            try {
                repeat(2) { i ->
                    val t0 = System.nanoTime()
                    val r = session.log(300)
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    val what = when (r) {
                        is GitResult.Ok -> "${r.value.size} commits"
                        is GitResult.Err -> "error: ${r.error.message}"
                    }
                    log("session log run ${i + 1}: $ms ms  $what  (native first, JGit fallback)")
                }
                repeat(2) { i ->
                    val t0 = System.nanoTime()
                    val r = session.status()
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    val what = when (r) {
                        is GitResult.Ok -> "${r.value.changes.size} changed paths"
                        is GitResult.Err -> "error: ${r.error.message}"
                    }
                    log("JGit    run ${i + 1}: $ms ms  $what")
                }
            } finally {
                session.close()
            }
        }
        log("done")
    }
}
