package com.invictus.kodex.core.git.nativegit

import android.util.Log
import com.invictus.kodex.core.diagnostics.GitLog
import com.invictus.kodex.core.git.model.GitCommitSummary
import com.invictus.kodex.core.git.model.GitPathChange
import com.invictus.kodex.core.git.model.GitRepoSnapshot
import com.invictus.kodex.core.git.model.GitStageState
import com.invictus.kodex.core.git.model.GitTagInfo
import com.invictus.kodex.core.git.model.GitTrackingInfo
import com.invictus.kodex.core.git.model.GitWorkingState
import com.invictus.kodex.core.git.model.GitWorkingTreeStatus
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Snapshot + status from ONE `git status` call. [snapshot].trackingInfo is null when git reported no upstream. */
class NativeStatus(val snapshot: GitRepoSnapshot, val status: GitWorkingTreeStatus)

/**
 * Native-git side of one [com.invictus.kodex.core.git.GitSession]. Every method returns null when native git
 * can't be used or fails (not bundled, switch off, non-zero exit, timeout, parse error); the caller then
 * runs its JGit path. [MAX_FAILURES] failures in a row switch native off for this session.
 * Callers hold the session's per-repo mutex, so native and JGit never touch the repo at the same time.
 */
class NativeGitBackend(private val workTree: File) {
    private val failures = AtomicInteger(0)

    /**
     * Runs one git command and parses its stdout, or returns null (caller uses JGit). Counts a failure
     * (non-zero exit, timeout, parse error) toward [MAX_FAILURES]; success resets the count.
     * An empty repo ("does not have any commits yet") is not a failure: JGit answers that case too.
     */
    private suspend fun <T> call(
        op: String,
        args: List<String>,
        env: Map<String, String> = READ_ENV,
        refusalExits: Set<Int> = emptySet(),
        hooksOff: Boolean = false,
        timeoutMs: Long = 60_000,
        parse: (String) -> T,
    ): T? {
        val ctx = NativeGit.contextIfUsable() ?: return null
        if (failures.get() >= MAX_FAILURES) return null
        // Hooks stay off like JGit's checkout/add/reset (git would run post-checkout etc. from .git/hooks).
        val global = buildList {
            add("--literal-pathspecs")
            if (hooksOff) { add("-c"); add("core.hooksPath=/dev/null") }
        }
        val out = NativeGit.run(ctx, global + args, workTree, env, timeoutMs = timeoutMs)
        if (!out.ok) {
            if (out.exitCode == 128 && "does not have any commits yet" in out.stderr) return null
            if (out.exitCode in refusalExits && !out.timedOut) {
                // Git refused the operation (local changes in the way, unknown branch...). Not a native
                // problem: JGit runs next and raises its own, familiar error. Nothing was changed.
                Log.i("KodexGit", "native git $op refused (exit ${out.exitCode}), JGit takes over: ${out.stderr.trim().take(160)}")
                return null
            }
            fail(op, "exit ${out.exitCode}${if (out.timedOut) " (timeout)" else ""}: ${out.stderr.trim().take(200)}", out)
            return null
        }
        val value = try {
            parse(out.stdout)
        } catch (t: Throwable) {
            fail(op, "parse error: $t", out)
            return null
        }
        failures.set(0)
        return value
    }

    /** Index/work-tree writers (callers hold the session mutex). True = native did it; false = caller runs JGit. */
    private suspend fun mutate(op: String, args: List<String>): Boolean =
        call(op, args, env = emptyMap(), refusalExits = setOf(1, 128), hooksOff = true, timeoutMs = 600_000) { true } == true

    /** `git add -A`: new, modified and deleted files in one pass (JGit needed two whole-tree `add .` walks). */
    suspend fun stageAll(): Boolean = mutate("stage-all", listOf("add", "-A"))

    /** Mixed reset to HEAD: empties the index changes, leaves the working tree alone. */
    suspend fun unstageAll(): Boolean = mutate("unstage-all", listOf("reset", "-q"))

    /** Switch to the existing local branch [name], or create it from HEAD and switch ([create]). No remote guessing. */
    suspend fun switchBranch(name: String, create: Boolean): Boolean =
        mutate("switch", if (create) listOf("switch", "-q", "-c", name) else listOf("switch", "-q", "--no-guess", name))

    /** Status writes the refreshed index back (that is what makes run 2 fast), so no GIT_OPTIONAL_LOCKS=0 here. */
    suspend fun statusFull(): NativeStatus? = call(
        "status",
        listOf("status", "--porcelain=v2", "--branch", "-z", "--untracked-files=all", "--no-renames"),
        env = emptyMap(),
    ) { parse(it) }

    /** `git log` as [GitCommitSummary]s. Empty list for an empty repo. */
    suspend fun log(max: Int, skip: Int, path: String?): List<GitCommitSummary>? {
        val args = buildList {
            add("log"); add("--no-color"); add("-z")
            add("--format=%H%x1f%an%x1f%ae%x1f%at%x1f%B")
            add("--max-count=$max")
            if (skip > 0) add("--skip=$skip")
            if (path != null) { add("--"); add(path) }
        }
        return call("log", args) { raw ->
            raw.split('\u0000').filter { it.isNotBlank() }.map { rec ->
                val f = rec.trimStart('\n').split('\u001f', limit = 5)
                if (f.size < 5) error("bad log record")
                GitCommitSummary(
                    id = f[0],
                    shortId = f[0].take(7),
                    message = f[4],
                    author = f[1],
                    timeMs = f[3].toLong() * 1000L,
                    authorEmail = f[2],
                )
            }
        }
    }

    /** Tags with the commit they point at (peeled once) and that commit's subject / author time, sorted by name. */
    suspend fun tags(): List<GitTagInfo>? {
        val sep = "%1f"
        val fmt = listOf(
            "%(refname:lstrip=2)", "%(if)%(*objectname)%(then)%(*objectname)%(else)%(objectname)%(end)",
            "%(if)%(*objectname)%(then)%(*contents:subject)%(else)%(contents:subject)%(end)",
            "%(if)%(*objectname)%(then)%(*authordate:unix)%(else)%(authordate:unix)%(end)",
        ).joinToString(sep)
        return call("tags", listOf("for-each-ref", "--format=$fmt", "refs/tags")) { raw ->
            raw.lineSequence().filter { it.isNotEmpty() }.map { line ->
                val f = line.split('\u001f', limit = 4)
                if (f.size < 4) error("bad tag record")
                GitTagInfo(
                    name = f[0],
                    commitId = f[1],
                    message = f[2],
                    timeMs = (f[3].toLongOrNull() ?: 0L) * 1000L,
                )
            }.toList()
        }
    }

    /** (ahead, behind) of [local] against [remote]: commits only on local, commits only on remote. */
    suspend fun divergence(local: String, remote: String): Pair<Int, Int>? =
        call("divergence", listOf("rev-list", "--left-right", "--count", "$local...$remote")) { raw ->
            val p = raw.trim().split(Regex("\\s+"))
            if (p.size != 2) error("bad count '$raw'")
            p[0].toInt() to p[1].toInt()
        }

    private fun fail(op: String, reason: String, out: NativeGit.Output) {
        val n = failures.incrementAndGet()
        val msg = "native git $op failed, using JGit ($n/$MAX_FAILURES): $reason"
        Log.w("KodexGit", msg)
        GitLog.record(
            op = "native-fallback", ok = false, totalMs = out.millis, waitMs = 0,
            trigger = "native", repo = workTree.path, branch = null, error = RuntimeException(msg),
        )
    }

    private fun parse(raw: String): NativeStatus {
        var oid: String? = null
        var head: String? = null
        var upstream: String? = null
        var ahead = 0
        var behind = 0
        var hasAb = false
        val staged = HashMap<String, GitStageState>()
        val unstaged = HashMap<String, GitWorkingState>()
        var conflicts = false

        fun apply(xy: String, path: String) {
            if (xy.length < 2) error("bad XY '$xy'")
            when (xy[0]) {
                'A' -> staged[path] = GitStageState.ADDED
                'M', 'T', 'R', 'C' -> staged[path] = GitStageState.MODIFIED
                'D' -> staged[path] = GitStageState.DELETED
            }
            when (xy[1]) {
                'M', 'T' -> unstaged[path] = GitWorkingState.MODIFIED
                'D' -> unstaged[path] = GitWorkingState.DELETED
            }
        }

        val tokens = raw.split('\u0000')
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i++]
            if (t.isEmpty()) continue
            when (t[0]) {
                '#' -> when {
                    t.startsWith("# branch.oid ") -> oid = t.removePrefix("# branch.oid ")
                    t.startsWith("# branch.head ") -> head = t.removePrefix("# branch.head ")
                    t.startsWith("# branch.upstream ") -> upstream = t.removePrefix("# branch.upstream ")
                    t.startsWith("# branch.ab ") -> {
                        val p = t.removePrefix("# branch.ab ").split(' ')
                        ahead = p[0].removePrefix("+").toInt()
                        behind = p[1].removePrefix("-").toInt()
                        hasAb = true
                    }
                }
                '1' -> {
                    val p = t.split(' ', limit = 9)
                    if (p.size < 9) error("bad entry '$t'")
                    apply(p[1], p[8])
                }
                '2' -> {
                    val p = t.split(' ', limit = 10)
                    if (p.size < 10) error("bad entry '$t'")
                    apply(p[1], p[9])
                    i++ // the original path follows as its own NUL token
                }
                'u' -> {
                    val p = t.split(' ', limit = 11)
                    if (p.size < 11) error("bad entry '$t'")
                    staged[p[10]] = GitStageState.CONFLICT
                    unstaged[p[10]] = GitWorkingState.CONFLICT
                    conflicts = true
                }
                '?' -> unstaged[t.substring(2)] = GitWorkingState.UNTRACKED
                '!' -> Unit
                else -> error("unexpected entry '$t'")
            }
        }

        // Same shape as GitSession.statusToChanges: one entry per path, sorted.
        val changes = (staged.keys + unstaged.keys).distinct().sorted().map {
            GitPathChange(
                repoRelativePath = it,
                staged = staged[it] ?: GitStageState.NONE,
                unstaged = unstaged[it] ?: GitWorkingState.NONE,
            )
        }
        val hasCommits = oid != null && oid != "(initial)"
        // JGit's Repository.branch is the commit id on a detached HEAD; match it.
        val headName = when (head) {
            null -> null
            "(detached)" -> oid?.takeIf { hasCommits }
            else -> head
        }
        val tracking = if (hasAb && upstream != null) {
            val slash = upstream.indexOf('/')
            if (slash > 0) GitTrackingInfo(upstream.substring(0, slash), upstream.substring(slash + 1), ahead, behind) else null
        } else null

        val gitDir = File(workTree, ".git")
        val snapshot = GitRepoSnapshot(
            gitRoot = workTree,
            hasCommits = hasCommits,
            headId = oid?.takeIf { hasCommits },
            headName = headName,
            trackingInfo = tracking,
            mergeInProgress = File(gitDir, "MERGE_HEAD").exists(),
            rebaseInProgress = File(gitDir, "rebase-merge").exists() || File(gitDir, "rebase-apply/rebasing").exists(),
        )
        return NativeStatus(snapshot, GitWorkingTreeStatus(changes, hasUnmerged = conflicts))
    }

    companion object {
        const val MAX_FAILURES = 3

        /** Read-only queries must never take index.lock, so they cannot fight a concurrent write. */
        private val READ_ENV = mapOf("GIT_OPTIONAL_LOCKS" to "0")
    }
}
