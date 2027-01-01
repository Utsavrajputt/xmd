package com.invictus.xmd.repository

import com.invictus.xmd.utils.LinkParser
import org.json.JSONObject
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import com.invictus.xmd.database.AppDatabase
import com.invictus.xmd.database.dao.QueueItemDao
import com.invictus.xmd.database.entities.Bookmark
import com.invictus.xmd.database.entities.QueueItem
import com.invictus.xmd.domain.download.CategoryDetector
import com.invictus.xmd.domain.download.DownloadCategory
import com.invictus.xmd.domain.download.DownloadScheduler
import com.invictus.xmd.domain.download.ItemStatus
import com.invictus.xmd.domain.download.MediaPlatform
import com.invictus.xmd.domain.download.ScheduleAlarmManager
import com.invictus.xmd.domain.download.ScheduleMode
import com.invictus.xmd.utils.storage.FileNameUtils
import com.invictus.xmd.utils.storage.OnDuplicateStrategy
import java.io.File

/**
 * Single in-memory source of truth for the queue, shared between MainActivity
 * (UI + resolve flow) and DownloadService (background download loop). Both
 * run in the same process, so a plain StateFlow-backed singleton is enough --
 * no cross-process IPC needed. (Was LiveData; switched to StateFlow so the
 * Compose Downloads screen can collect it directly via
 * collectAsStateWithLifecycle() -- see Phase 2's identical Bookmark/History
 * repository conversion in COMPOSE_MIGRATION.md.)
 *
 * IMPORTANT: reads/writes go through [master] under [lock], not through
 * [items].value directly. Even though MutableStateFlow's value setter is
 * itself atomic/thread-safe, a naive "read items.value, map, assign" pattern
 * still race-loses updates when called rapidly from a download thread (e.g.
 * a status change to DOWNLOADING gets silently clobbered by the very next
 * progress tick because that tick's map() was computed from a stale .value
 * read before the status change had been applied). Keeping our own
 * synchronized master list sidesteps that entirely.
 *
 * PERSISTENCE: [master] is mirrored to a Room DB (see core/db/AppDatabase.kt)
 * so the queue survives the app process being killed and restarted -- it
 * used to be purely in-memory, so a restart silently wiped the whole list
 * even though the already-downloaded files on disk were untouched. Call
 * [init] once (from Xmd.onCreate) before anything touches the queue.
 * Writes to Room happen off the main thread and don't block the in-memory
 * update; progress-only ticks (bytesDone/speedBps, which fire up to ~5x/sec
 * per active download) are throttled per-item so we're not hammering SQLite
 * on every tick -- status/error/fileName/directUrl/category changes are
 * always persisted immediately since those matter for correctness after a
 * restart.
 */
object QueueRepository {

    sealed interface EnqueueResult {
        data class Success(val item: QueueItem) : EnqueueResult
        object AlreadyQueued : EnqueueResult
        data class ActiveConflict(val item: QueueItem) : EnqueueResult
        data class DeleteFailed(val file: File) : EnqueueResult
    }

    private val lock = Any()
    private var master: List<QueueItem> = emptyList()

    private val _items = MutableStateFlow<List<QueueItem>>(emptyList())
    val items: StateFlow<List<QueueItem>> = _items.asStateFlow()

    private lateinit var dao: QueueItemDao
    private var appCtx: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lastPersistMs = ConcurrentHashMap<String, Long>()
    private const val PROGRESS_PERSIST_INTERVAL_MS = 1_000L

    /**
     * Loads whatever was persisted from a previous run, then starts
     * mirroring further changes back to disk. Safe to call once at app
     * startup (Xmd.onCreate); harmless if called again.
     *
     * Items that were mid-flight when the process died (RESOLVING /
     * DOWNLOADING / SAVING) can't just resume -- there's no worker thread
     * for them anymore -- so they're rolled back to a restartable state:
     * READY if we already have a directUrl (download can just restart),
     * otherwise PENDING (needs re-resolve). NEEDS_CHALLENGE/PAUSED/READY/
     * DONE/FAILED are left as-is.
     */
    fun init(context: Context) {
        if (::dao.isInitialized) return
        appCtx = context.applicationContext
        dao = AppDatabase.get(context).queueItemDao()
        scope.launch {
            val persisted = runCatching { dao.getAll() }.getOrDefault(emptyList())
            val recovered = persisted.map { item ->
                // YouTube items never have a directUrl (yt-dlp resolves on its
                // own), so "needs re-resolve" would strand them in Queued with
                // no Start button. Their quality is already chosen -- restore
                // them to READY so they can be started/resumed.
                val isConfiguredYoutube = item.platform ==
                    com.invictus.xmd.domain.download.MediaPlatform.YOUTUBE &&
                    item.mediaFormatSelector != null
                when {
                    isConfiguredYoutube && (item.status == ItemStatus.PENDING ||
                        item.status == ItemStatus.RESOLVING ||
                        item.status == ItemStatus.DOWNLOADING ||
                        item.status == ItemStatus.SAVING ||
                        item.status == ItemStatus.RETRYING) ->
                        item.copy(status = ItemStatus.READY)
                    else -> when (item.status) {
                    // A Wi-Fi upload can't survive the process dying; nothing to restart.
                    ItemStatus.RECEIVING -> item.copy(status = ItemStatus.FAILED, error = "Interrupted", speedBps = 0.0)
                    ItemStatus.RESOLVING -> item.copy(status = ItemStatus.PENDING)
                    ItemStatus.DOWNLOADING, ItemStatus.SAVING, ItemStatus.RETRYING ->
                        if (item.directUrl != null) item.copy(status = ItemStatus.READY)
                        else item.copy(status = ItemStatus.PENDING)
                    else -> item
                    }
                }
            }
            synchronized(lock) {
                // Don't clobber anything the UI already queued before this
                // background load finished.
                val current = master.associateBy { it.id }
                val recoveredIds = recovered.map { it.id }.toSet()
                master = recovered.map { current[it.id] ?: it } +
                    master.filter { it.id !in recoveredIds }
                _items.value = master
            }
            // Persist any status rollback we just did.
            val changed = recovered.filter { r ->
                persisted.find { it.id == r.id }?.status != r.status
            }
            if (changed.isNotEmpty()) runCatching { dao.upsertAll(changed) }
            purgeExpiredFinished()
        }
        // Timed auto-clear: re-check every few minutes while the process is alive
        // (app start and every markDone also check, so nothing waits on this loop).
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(AUTO_CLEAR_CHECK_INTERVAL_MS)
                purgeExpiredFinished()
            }
        }
    }

    private const val AUTO_CLEAR_CHECK_INTERVAL_MS = 10 * 60 * 1000L
    // "After download" waits this long so the completion notification / UI
    // can still read the row before it disappears.
    private const val AUTO_CLEAR_AFTER_DOWNLOAD_GRACE_MS = 5_000L

    /**
     * Drops DONE items older than the Settings auto-clear delay (list entry
     * only -- the downloaded file stays on disk). No-op while the mode is OFF.
     * Rows with no finish time (finished before this existed) are left alone,
     * and a playlist item is kept until its batch has had its .m3u8 written.
     * Safe to call from any thread.
     */
    fun purgeExpiredFinished(now: Long = System.currentTimeMillis()) {
        val mode = com.invictus.xmd.preferences.Settings.autoClearMode()
        if (mode == com.invictus.xmd.preferences.Settings.AutoClearMode.OFF) return
        val delay = if (mode.delayMs == 0L) AUTO_CLEAR_AFTER_DOWNLOAD_GRACE_MS else mode.delayMs
        val removedIds: List<String>
        synchronized(lock) {
            val expired = master.filter {
                it.status == ItemStatus.DONE &&
                    it.downloadFinishedAtMs > 0L &&
                    now - it.downloadFinishedAtMs >= delay &&
                    !(it.generatePlaylistFile && it.playlistBatchId != null &&
                        it.playlistBatchId !in generatedPlaylistBatches)
            }
            if (expired.isEmpty()) return
            val ids = expired.map { it.id }.toHashSet()
            master = master.filter { it.id !in ids }
            _items.value = master
            removedIds = ids.toList()
        }
        if (::dao.isInitialized) {
            scope.launch { runCatching { dao.deleteByIds(removedIds) } }
        }
    }

    /**
     * Category is auto-detected per link from its extension (see
     * [CategoryDetector]) -- there's no manual picker anymore. Items
     * already in-flight keep whatever category they were queued under,
     * even if a re-resolve would now detect differently -- their
     * destination folder shouldn't move mid-download.
     *
     * IMPORTANT: this is additive, not a replace. It used to rebuild [master]
     * from just [rawLinks] (the current paste-box contents), which silently
     * dropped every previously-queued item -- including ones actively
     * downloading -- the moment a second batch was pasted, since they weren't
     * present in the new rawLinks. Now we keep every existing item and only
     * add/replace entries for the links just passed in, so an in-flight
     * download from a prior call is never removed from [master].
     */
    fun setLinks(rawLinks: List<String>, pageUrl: String? = null) {
        val toPersist: List<QueueItem>
        synchronized(lock) {
            val current = master.associateBy { it.sourceUrl }
            val updatedOrNew = rawLinks.map { link ->
                val existing = current[link]
                when {
                    existing == null ->
                        QueueItem(id = UUID.randomUUID().toString(), sourceUrl = link, category = CategoryDetector.detect(link), pageUrl = pageUrl)
                    // Finished or failed/cancelled items get a clean retry instead of being
                    // stuck reusing their old terminal status (which Prepare would then skip).
                    existing.status == ItemStatus.DONE || existing.status == ItemStatus.FAILED ->
                        QueueItem(id = UUID.randomUUID().toString(), sourceUrl = link, category = CategoryDetector.detect(link), pageUrl = pageUrl)
                    else -> existing // leave anything still in-flight alone
                }
            }
            val untouched = master.filter { it.sourceUrl !in rawLinks.toSet() }
            master = untouched + updatedOrNew
            _items.value = master
            toPersist = updatedOrNew
        }
        persistNow(toPersist)
    }

    /**
     * Resolves the destination conflict and reserves the resulting filename
     * in one critical section. This keeps simultaneous app/share entry points
     * from choosing the same numbered name or replacing an item that started
     * writing while a duplicate dialog was open.
     */
    fun enqueueResolvingDuplicate(
        item: QueueItem,
        duplicateStrategy: OnDuplicateStrategy?,
    ): EnqueueResult {
        val targetFile = FileNameUtils.destinationFileOf(item)
        var removedIds = emptyList<String>()
        var enqueuedItem: QueueItem? = null

        val torrentKey = torrentKeyOf(item.sourceUrl)

        val result = synchronized(lock) {
            // The same torrent twice would share one libtorrent handle, so cancelling either stops both.
            if (torrentKey != null && master.any {
                    it.id != item.id && it.status != ItemStatus.DONE && it.status != ItemStatus.FAILED &&
                        torrentKeyOf(it.sourceUrl) == torrentKey
                }
            ) {
                return@synchronized EnqueueResult.AlreadyQueued
            }
            if (targetFile == null) {
                enqueuedItem = item
            } else {
                val targetPath = targetFile.absoluteFile
                // A yt-dlp download is queued as "Title" and finishes as "Title.mp4" (or mkv/m4a/...):
                // look for that finished file too, or the duplicate is never noticed.
                val isYtDlp = item.platform == MediaPlatform.YOUTUBE
                val existingYtFile = if (isYtDlp) {
                    FileNameUtils.findExistingYtDlpFile(targetFile.parentFile, targetFile.name)
                } else null
                val conflicts = master.filter { existing ->
                    existing.id != item.id &&
                        FileNameUtils.destinationFileOf(existing)?.absoluteFile.let {
                            it == targetPath || (existingYtFile != null && it == existingYtFile.absoluteFile)
                        }
                }

                val resumeTarget = if (duplicateStrategy == OnDuplicateStrategy.ResumeExisting) {
                    conflicts.firstOrNull { FileNameUtils.isResumableWithNewLink(it) }
                } else null

                if (duplicateStrategy == OnDuplicateStrategy.ResumeExisting && resumeTarget == null) {
                    // Something is already running on this file -- never touch it. Otherwise (e.g. only a
                    // finished file exists) there is nothing to resume, so behave like "numbered file".
                    conflicts.firstOrNull { it.status.isWritingDestination() }
                        ?.let { return@synchronized EnqueueResult.ActiveConflict(it) }
                }

                if (resumeTarget != null) {
                    // Same item, same destination and part files; only the link (and schedule) changes. The
                    // engine resumes from what is on disk regardless of the URL, as with Fetch from browser.
                    enqueuedItem = resumeTarget.copy(
                        sourceUrl = item.sourceUrl,
                        directUrl = item.directUrl ?: item.sourceUrl,
                        pageUrl = item.pageUrl ?: resumeTarget.pageUrl,
                        status = ItemStatus.READY,
                        error = null,
                        speedBps = 0.0,
                        scheduleMode = item.scheduleMode,
                        scheduledAtMs = item.scheduledAtMs,
                        windowStartMinute = item.windowStartMinute,
                        windowEndMinute = item.windowEndMinute,
                        windowDaysMask = item.windowDaysMask,
                    )
                } else if (duplicateStrategy == OnDuplicateStrategy.OverrideDownload) {
                    val activeConflict = conflicts.firstOrNull { it.status.isWritingDestination() }
                    if (activeConflict != null) {
                        return@synchronized EnqueueResult.ActiveConflict(activeConflict)
                    }

                    val fileToDelete = existingYtFile ?: targetFile
                    val deleted = !fileToDelete.exists() || runCatching {
                        fileToDelete.delete() || !fileToDelete.exists()
                    }.getOrDefault(false)
                    if (!deleted) {
                        return@synchronized EnqueueResult.DeleteFailed(fileToDelete)
                    }

                    removedIds = conflicts.map { it.id }
                    enqueuedItem = item
                } else {
                    val activeFiles = master
                        .asSequence()
                        .filter { it.id != item.id }
                        .mapNotNull(FileNameUtils::destinationFileOf)
                        .toSet()
                    enqueuedItem = item.copy(
                        fileName = if (isYtDlp) {
                            FileNameUtils.numberedYtDlpName(targetFile.parentFile, targetFile.name, activeFiles)
                        } else {
                            FileNameUtils.numberedNameIfExists(targetFile, activeFiles)
                        },
                    )
                }
            }

            val finalItem = checkNotNull(enqueuedItem)
            master = master
                .filter { it.id !in removedIds && it.id != finalItem.id } + finalItem
            _items.value = master
            EnqueueResult.Success(finalItem)
        }

        if (result is EnqueueResult.Success) {
            persistReplacement(removedIds, result.item)
            if (result.item.scheduleMode != ScheduleMode.NONE) {
                runCatching { ScheduleAlarmManager.rearm(com.invictus.xmd.preferences.Settings.appContext()) }
            }
        }
        return result
    }

    private fun mutate(id: String, transform: (QueueItem) -> QueueItem): QueueItem? {
        var previous: QueueItem? = null
        var updated: QueueItem? = null
        synchronized(lock) {
            master = master.map {
                if (it.id == id) {
                    previous = it
                    val mutated = transform(it)
                    updated = mutated
                    mutated
                } else it
            }
            _items.value = master
        }
        updated?.let {
            if (it.status != previous?.status) {
                com.invictus.xmd.utils.AppLog.add(
                    "queue",
                    "${it.id.take(8)} ${previous?.status} -> ${it.status} ${it.error.orEmpty()} host=${runCatching { java.net.URI(it.sourceUrl).host }.getOrNull()}",
                )
            }
            persistDebounced(it, previous)
        }
        return updated
    }

    private fun mutateNonTerminal(id: String, transform: (QueueItem) -> QueueItem): QueueItem? = mutate(id) {
        if (it.status == ItemStatus.DONE || it.status == ItemStatus.FAILED) it else transform(it)
    }

    fun markResolving(id: String, resetProgress: Boolean = false) = mutate(id) {
        it.copy(
            status = ItemStatus.RESOLVING,
            error = null,
            bytesDone = if (resetProgress) 0L else it.bytesDone,
            bytesTotal = if (resetProgress) 0L else it.bytesTotal,
            speedBps = if (resetProgress) 0.0 else it.speedBps,
        )
    }

    fun markReady(id: String, directUrl: String? = null, resetMediaProgress: Boolean = false) = mutateNonTerminal(id) {
        it.copy(
            status = ItemStatus.READY,
            directUrl = directUrl ?: it.directUrl,
            error = null,
            progressPercent = if (resetMediaProgress) -1 else it.progressPercent,
            mediaStatusText = if (resetMediaProgress) null else it.mediaStatusText,
            speedBps = if (resetMediaProgress) 0.0 else it.speedBps,
        )
    }

    fun markDownloading(id: String) = mutateNonTerminal(id) {
        it.copy(status = ItemStatus.DOWNLOADING, error = null)
    }

    fun markPaused(id: String, reason: String? = null, resetMediaProgress: Boolean = false) = mutateNonTerminal(id) {
        it.copy(
            status = ItemStatus.PAUSED,
            error = reason,
            progressPercent = if (resetMediaProgress) -1 else it.progressPercent,
            mediaStatusText = if (resetMediaProgress) null else it.mediaStatusText,
            speedBps = if (resetMediaProgress) 0.0 else it.speedBps,
        )
    }

    fun markPending(id: String) = mutateNonTerminal(id) {
        it.copy(status = ItemStatus.PENDING, error = null)
    }

    fun markChallengeNeeded(id: String) = mutateNonTerminal(id) {
        it.copy(status = ItemStatus.NEEDS_CHALLENGE, error = null)
    }

    fun markRetrying(id: String, error: String) = mutateNonTerminal(id) {
        it.copy(status = ItemStatus.RETRYING, error = error)
    }

    fun markSaving(id: String) = mutateNonTerminal(id) {
        it.copy(status = ItemStatus.SAVING, error = null)
    }

    fun markFailed(id: String, error: String?, resetMediaProgress: Boolean = false) {
        val updated = mutate(id) {
            if (it.status == ItemStatus.DONE) {
                it
            } else {
                it.copy(
                    status = ItemStatus.FAILED,
                    error = error,
                    progressPercent = if (resetMediaProgress) -1 else it.progressPercent,
                    mediaStatusText = if (resetMediaProgress) null else it.mediaStatusText,
                    speedBps = if (resetMediaProgress) 0.0 else it.speedBps,
                )
            }
        }
        if (updated?.status == ItemStatus.FAILED) maybeGeneratePlaylistFile(updated)
    }

    /**
     * Pause-all for items with no live worker: READY/PENDING go to PAUSED in one pass so the
     * workers can't pick them up as soon as the running ones are paused.
     */
    fun pauseQueued(ids: Set<String>) {
        if (ids.isEmpty()) return
        val changed = ArrayList<QueueItem>()
        synchronized(lock) {
            master = master.map {
                if (it.id in ids && (it.status == ItemStatus.READY || it.status == ItemStatus.PENDING)) {
                    it.copy(status = ItemStatus.PAUSED, error = null, speedBps = 0.0).also { c -> changed += c }
                } else it
            }
            _items.value = master
        }
        persistNow(changed)
    }

    /**
     * Cancel-all: every item that is not finished yet becomes FAILED("Cancelled") in a single pass,
     * so no worker can claim the next READY one afterwards. Returns the items as they were before.
     */
    fun cancelAllNonTerminal(): List<QueueItem> {
        val before = ArrayList<QueueItem>()
        val after = ArrayList<QueueItem>()
        synchronized(lock) {
            master = master.map {
                if (it.status != ItemStatus.DONE && it.status != ItemStatus.FAILED) {
                    before += it
                    it.copy(
                        status = ItemStatus.FAILED, error = "Cancelled", speedBps = 0.0, mediaStatusText = null,
                        progressPercent = if (it.platform == com.invictus.xmd.domain.download.MediaPlatform.YOUTUBE) -1 else it.progressPercent,
                    ).also { c -> after += c }
                } else it
            }
            _items.value = master
        }
        persistNow(after)
        return before
    }

    fun resetForRetry(id: String, needsResolve: Boolean) = mutate(id) {
        // Wi-Fi receives have no link to retry: the sender has to send the file again.
        if (it.platform == com.invictus.xmd.domain.download.MediaPlatform.WIFI) return@mutate it
        it.copy(
            status = if (needsResolve) ItemStatus.RESOLVING else ItemStatus.READY,
            error = null,
            bytesDone = 0L,
            bytesTotal = 0L,
            speedBps = 0.0,
            directUrl = if (needsResolve) null else (it.directUrl ?: it.sourceUrl),
        )
    }

    fun reportProgress(id: String, bytesDone: Long, bytesTotal: Long, speedBps: Double) = mutateNonTerminal(id) {
        it.copy(bytesDone = bytesDone, bytesTotal = bytesTotal, speedBps = speedBps)
    }

    /**
     * [bytesDone]/[bytesTotal] < 0 mean "this tick carries no byte info" (stage or
     * warning line) -- the previous values are kept so the size doesn't vanish,
     * while [speedBps] drops to 0 so the speed/time-left text hides.
     * A negative [percent] likewise keeps the previous percent.
     */
    fun reportYoutubeProgress(
        id: String,
        percent: Int,
        statusText: String?,
        bytesDone: Long = -1L,
        bytesTotal: Long = -1L,
        speedBps: Double = 0.0,
    ) = mutateNonTerminal(id) {
        if (it.status != ItemStatus.DOWNLOADING) {
            it
        } else {
            it.copy(
                // Negative = "status only" tick (e.g. connecting): keep the percent a resumed item had.
                progressPercent = if (percent >= 0) percent else it.progressPercent,
                mediaStatusText = statusText,
                error = null,
                bytesDone = if (bytesDone > 0) bytesDone else it.bytesDone,
                bytesTotal = if (bytesTotal > 0) bytesTotal else it.bytesTotal,
                speedBps = speedBps,
            )
        }
    }

    /** yt-dlp resolved the real title after the download started: replace a placeholder name only. */
    fun setTitleIfPlaceholder(id: String, title: String) = mutate(id) {
        val n = it.fileName
        if (n.isNullOrBlank() || n.startsWith("YouTube (") || n == "YouTube Video") it.copy(fileName = title) else it
    }

    fun updateDownloadMetadata(id: String, fileName: String, category: DownloadCategory) = mutate(id) {
        it.copy(fileName = fileName, category = category)
    }

    fun configureYoutubeDownload(
        id: String,
        formatSelector: String,
        formatLabel: String,
        category: DownloadCategory,
    ) = mutate(id) {
        it.copy(
            status = ItemStatus.READY,
            platform = com.invictus.xmd.domain.download.MediaPlatform.YOUTUBE,
            mediaFormatSelector = formatSelector,
            mediaFormatLabel = formatLabel,
            category = category,
            error = null,
        )
    }

    fun renameDownloadedFile(id: String, fileName: String, filePath: String) = mutate(id) {
        it.copy(fileName = fileName, filePath = filePath)
    }

    fun markDone(
        id: String,
        filePath: String?,
        fileName: String? = null,
        progressPercent: Int? = null,
        // Final on-disk size (YouTube): yt-dlp's live totals are per-stream
        // estimates, so the finished row shows the real file size instead.
        finalBytes: Long? = null,
    ) {
        val updated = mutate(id) {
            if (it.status != ItemStatus.DOWNLOADING && it.status != ItemStatus.SAVING) {
                it
            } else {
                val realFileLength = filePath?.let { path ->
                    runCatching { java.io.File(path).takeIf { f -> f.exists() }?.length() }.getOrNull()
                }?.takeIf { len -> len > 0L }

                val size = finalBytes
                    ?: realFileLength
                    ?: it.bytesTotal.takeIf { b -> b > 0L }
                    ?: it.bytesDone.takeIf { b -> b > 0L }
                    ?: 0L

                it.copy(
                    bytesDone = if (size > 0L) size else it.bytesDone,
                    bytesTotal = if (size > 0L) size else it.bytesTotal,
                    speedBps = 0.0,
                    status = ItemStatus.DONE,
                    fileName = fileName ?: it.fileName,
                    filePath = filePath ?: it.filePath,
                    progressPercent = progressPercent ?: 100,
                    mediaStatusText = null,
                    error = null,
                    downloadFinishedAtMs = System.currentTimeMillis(),
                )
            }
        }
        if (updated?.status == ItemStatus.DONE) {
            maybeGeneratePlaylistFile(updated)
            scheduleAutoClearAfterDone()
        }
    }

    /**
     * "After download" clears once the grace period passes; timed modes
     * are picked up by the periodic check.
     */
    private fun scheduleAutoClearAfterDone() {
        if (com.invictus.xmd.preferences.Settings.autoClearMode() ==
            com.invictus.xmd.preferences.Settings.AutoClearMode.AFTER_DOWNLOAD
        ) {
            scope.launch {
                kotlinx.coroutines.delay(AUTO_CLEAR_AFTER_DOWNLOAD_GRACE_MS)
                purgeExpiredFinished()
            }
        }
    }

    // ── Wi-Fi Transfer receives (see com.invictus.xmd.share.receive) ────────
    // RECEIVING items are owned by the receive session, never by DownloadService's workers.

    fun addReceiving(item: QueueItem) {
        synchronized(lock) {
            master = master.filter { it.id != item.id } + item
            _items.value = master
        }
        persistNow(listOf(item))
    }

    fun reportReceive(id: String, bytesDone: Long, bytesTotal: Long, speedBps: Double) = mutate(id) {
        if (it.status != ItemStatus.RECEIVING) it
        else it.copy(bytesDone = bytesDone, bytesTotal = bytesTotal, speedBps = speedBps)
    }

    fun finishReceive(id: String, filePath: String, fileName: String, sizeBytes: Long) {
        val updated = mutate(id) {
            if (it.status != ItemStatus.RECEIVING) it
            else it.copy(
                status = ItemStatus.DONE,
                bytesDone = sizeBytes,
                bytesTotal = sizeBytes,
                speedBps = 0.0,
                fileName = fileName,
                filePath = filePath,
                progressPercent = 100,
                error = null,
                downloadFinishedAtMs = System.currentTimeMillis(),
            )
        }
        if (updated?.status == ItemStatus.DONE) scheduleAutoClearAfterDone()
    }

    fun failReceive(id: String, error: String) {
        mutate(id) {
            if (it.status != ItemStatus.RECEIVING) it
            else it.copy(status = ItemStatus.FAILED, error = error, speedBps = 0.0)
        }
    }

    // Tracks which playlist batches have already had their .m3u8 written,
    // so a late-arriving markDone/markFailed for an already-completed batch
    // (shouldn't normally happen, but mutate() can be called from more than
    // one thread) doesn't write the file twice.
    private val generatedPlaylistBatches = ConcurrentHashMap.newKeySet<String>()

    /**
     * Called after any item with a [QueueItem.playlistBatchId] reaches a
     * terminal state. Once every item sharing that batch id is DONE or
     * FAILED, writes the batch's .m3u8 (if [QueueItem.generatePlaylistFile]
     * was on) -- see AddDownloadDialog's "Playlist file" Advanced toggle and
     * PlaylistFileUtils.writeM3u8.
     */
    private fun maybeGeneratePlaylistFile(item: QueueItem) {
        val batchId = item.playlistBatchId ?: return
        if (!item.generatePlaylistFile) return
        if (batchId in generatedPlaylistBatches) return
        val batchItems = current().filter { it.playlistBatchId == batchId }
        val allTerminal = batchItems.isNotEmpty() &&
            batchItems.all { it.status == ItemStatus.DONE || it.status == ItemStatus.FAILED }
        if (!allTerminal) return
        if (!generatedPlaylistBatches.add(batchId)) return
        scope.launch {
            runCatching {
                com.invictus.xmd.utils.storage.PlaylistFileUtils.writeM3u8(batchItems, item.playlistTitle)
            }
        }
    }

    /**
     * Atomically finds the first READY item that the download scheduler
     * currently allows to start (see DownloadScheduler.isAllowedNow -- a
     * plain ScheduleMode.NONE item is always eligible, same as before this
     * existed) and marks it DOWNLOADING in one step, so multiple concurrent
     * download workers can't both grab the same item.
     */
    fun claimNextReady(): QueueItem? {
        var claimedItem: QueueItem? = null
        synchronized(lock) {
            val idx = master.indexOfFirst { it.status == ItemStatus.READY && DownloadScheduler.isAllowedNow(it) }
            if (idx == -1) return null
            val claimed = master[idx].copy(
                status = ItemStatus.DOWNLOADING,
                downloadStartedAtMs = System.currentTimeMillis()
            )
            master = master.toMutableList().also { it[idx] = claimed }
            _items.value = master
            claimedItem = claimed
        }
        claimedItem?.let { persistNow(listOf(it)) }
        return claimedItem
    }

    /** Removes a single item from the queue (used by the per-item "Clear" button). */
    fun removeItem(id: String) {
        synchronized(lock) {
            master = master.filter { it.id != id }
            _items.value = master
        }
        if (::dao.isInitialized) {
            scope.launch { runCatching { dao.deleteByIds(listOf(id)) } }
        }
    }

    /**
     * Drops DONE items whose file no longer exists on disk (deleted externally,
     * e.g. from a file manager). Only completed items with a known path are
     * checked -- active/paused/failed rows are never touched. Does blocking
     * file I/O, so call from a background dispatcher.
     */
    fun removeItemsWithMissingFiles(): Int {
        val restored = restoredPrefs()
        val now = System.currentTimeMillis()
        // Entries restored from a backup get one day of grace (their file is
        // usually not on this device); after that the normal clean-up applies.
        val graceIds = restored.all.filter { (_, v) -> v is Long && now - v < RESTORED_GRACE_MS }.keys
        val staleMarks = restored.all.filter { (_, v) -> v is Long && now - v >= RESTORED_GRACE_MS }.keys
        val missingIds = current()
            .filter { it.status == ItemStatus.DONE && !it.filePath.isNullOrBlank() }
            .filter { it.id !in graceIds }
            .filter { !java.io.File(it.filePath!!).exists() }
            .map { it.id }
        if (staleMarks.isNotEmpty()) {
            restored.edit().apply { staleMarks.forEach { remove(it) } }.apply()
        }
        if (missingIds.isEmpty()) return 0
        val idSet = missingIds.toHashSet()
        synchronized(lock) {
            master = master.filter { it.id !in idSet }
            _items.value = master
        }
        if (::dao.isInitialized) {
            scope.launch { runCatching { dao.deleteByIds(missingIds) } }
        }
        return missingIds.size
    }

    private const val RESTORED_GRACE_MS = 24 * 60 * 60 * 1000L

    private fun restoredPrefs() = checkNotNull(appCtx) { "QueueRepository not initialised" }
        .getSharedPreferences("restored_history", Context.MODE_PRIVATE)

    /**
     * Download list as JSON for the GitHub backup: every item, but only what a history row needs.
     * Unfinished items are saved as PAUSED with no progress so the backup stays identical between
     * runs (auto-backup skips unchanged content) and nothing auto-starts on another phone.
     */
    fun exportHistory(): org.json.JSONArray {
        val arr = org.json.JSONArray()
        current().sortedBy { it.id }.forEach { it0 ->
            val done = it0.status == ItemStatus.DONE
            val failed = it0.status == ItemStatus.FAILED
            val status = when {
                done -> ItemStatus.DONE
                failed -> ItemStatus.FAILED
                it0.status == ItemStatus.RECEIVING -> ItemStatus.FAILED
                else -> ItemStatus.PAUSED
            }
            arr.put(
                org.json.JSONObject()
                    .put("id", it0.id)
                    .put("sourceUrl", it0.sourceUrl)
                    .put("directUrl", it0.directUrl ?: org.json.JSONObject.NULL)
                    .put("pageUrl", it0.pageUrl ?: org.json.JSONObject.NULL)
                    .put("status", status.name)
                    .put("fileName", it0.fileName ?: org.json.JSONObject.NULL)
                    .put("filePath", it0.filePath ?: org.json.JSONObject.NULL)
                    .put("error", if (failed || status == ItemStatus.FAILED) (it0.error ?: org.json.JSONObject.NULL) else org.json.JSONObject.NULL)
                    .put("bytesTotal", if (done) it0.bytesTotal else 0L)
                    .put("startedAtMs", it0.downloadStartedAtMs)
                    .put("finishedAtMs", it0.downloadFinishedAtMs)
                    .put("category", it0.category.name)
                    .put("platform", it0.platform.name)
                    .put("formatSelector", it0.mediaFormatSelector ?: org.json.JSONObject.NULL)
                    .put("formatLabel", it0.mediaFormatLabel ?: org.json.JSONObject.NULL),
            )
        }
        return arr
    }

    /**
     * Adds history rows from a backup to this device's list (merge: nothing here is removed or
     * overwritten). Rows already present (same id, or the same finished file) are skipped.
     * Returns how many were added. Added rows are remembered so the missing-file clean-up
     * leaves them alone for a day.
     */
    fun mergeRestoredHistory(arr: org.json.JSONArray): Int {
        fun JSONObject.str(key: String): String? =
            optString(key).takeIf { it.isNotEmpty() && it != "null" }
        val existing = current()
        val ids = existing.map { it.id }.toHashSet()
        val doneKeys = existing.filter { it.status == ItemStatus.DONE }
            .map { it.sourceUrl + "|" + it.fileName }.toHashSet()
        val added = ArrayList<QueueItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.str("id") ?: continue
            val source = o.str("sourceUrl") ?: continue
            if (id in ids) continue
            val status = runCatching { ItemStatus.valueOf(o.optString("status")) }.getOrDefault(ItemStatus.PAUSED)
                .let { if (it == ItemStatus.DONE || it == ItemStatus.FAILED) it else ItemStatus.PAUSED }
            val fileName = o.str("fileName")
            if (status == ItemStatus.DONE && (source + "|" + fileName) in doneKeys) continue
            added += QueueItem(
                id = id,
                sourceUrl = source,
                directUrl = o.str("directUrl"),
                pageUrl = o.str("pageUrl"),
                status = status,
                fileName = fileName,
                filePath = o.str("filePath"),
                error = o.str("error"),
                bytesDone = if (status == ItemStatus.DONE) o.optLong("bytesTotal") else 0L,
                bytesTotal = o.optLong("bytesTotal"),
                downloadStartedAtMs = o.optLong("startedAtMs"),
                downloadFinishedAtMs = o.optLong("finishedAtMs"),
                category = com.invictus.xmd.domain.download.DownloadCategory.fromId(o.optString("category")),
                platform = runCatching { com.invictus.xmd.domain.download.MediaPlatform.valueOf(o.optString("platform")) }
                    .getOrDefault(com.invictus.xmd.domain.download.MediaPlatform.DIRECT),
                mediaFormatSelector = o.str("formatSelector"),
                mediaFormatLabel = o.str("formatLabel"),
                progressPercent = if (status == ItemStatus.DONE) 100 else -1,
            )
        }
        if (added.isEmpty()) return 0
        val now = System.currentTimeMillis()
        restoredPrefs().edit().apply { added.forEach { putLong(it.id, now) } }.apply()
        synchronized(lock) {
            master = master + added
            _items.value = master
        }
        persistNow(added)
        return added.size
    }

    fun clearFinishedAndFailed() {
        val removedIds: List<String>
        val removedFailed: List<QueueItem>
        synchronized(lock) {
            val (removed, kept) = master.partition { it.status == ItemStatus.DONE || it.status == ItemStatus.FAILED }
            master = kept
            _items.value = master
            removedIds = removed.map { it.id }
            removedFailed = removed.filter { it.status == ItemStatus.FAILED }
        }
        // Failed rows keep their partial file for a manual Retry; clearing the row ends that.
        if (removedFailed.isNotEmpty()) {
            scope.launch {
                removedFailed.forEach { runCatching { com.invictus.xmd.domain.download.PartialFileCleaner.cleanupItem(it) } }
            }
        }
        if (removedIds.isNotEmpty() && ::dao.isInitialized) {
            scope.launch { runCatching { dao.deleteByIds(removedIds) } }
        }
    }

    fun current(): List<QueueItem> = synchronized(lock) { master }

    // ── Persistence helpers ─────────────────────────────────────────────

    private fun persistNow(items: List<QueueItem>) {
        if (items.isEmpty() || !::dao.isInitialized) return
        items.forEach { lastPersistMs[it.id] = System.currentTimeMillis() }
        scope.launch { runCatching { dao.upsertAll(items) } }
    }

    private fun persistReplacement(removedIds: List<String>, item: QueueItem) {
        if (!::dao.isInitialized) return
        removedIds.forEach(lastPersistMs::remove)
        lastPersistMs[item.id] = System.currentTimeMillis()
        scope.launch { runCatching { dao.replace(removedIds, item) } }
    }

    /**
     * Persists immediately on any state-relevant field change (status,
     * error, fileName, directUrl, category); otherwise throttles to at
     * most once per [PROGRESS_PERSIST_INTERVAL_MS] per item so rapid
     * progress ticks don't hit SQLite ~5x/sec per active download.
     */
    private fun persistDebounced(item: QueueItem, previous: QueueItem?) {
        if (!::dao.isInitialized) return
        val stateChanged = previous == null ||
            previous.status != item.status ||
            previous.error != item.error ||
            previous.fileName != item.fileName ||
            previous.directUrl != item.directUrl ||
            previous.category != item.category
        val now = System.currentTimeMillis()
        val last = lastPersistMs[item.id] ?: 0L
        if (!stateChanged && now - last < PROGRESS_PERSIST_INTERVAL_MS) return
        lastPersistMs[item.id] = now
        scope.launch { runCatching { dao.upsert(item) } }
    }

    /** What makes two torrent links the same download: the info-hash of a magnet, else the link itself. */
    private fun torrentKeyOf(url: String): String? = when {
        !LinkParser.isTorrentLink(url) -> null
        else -> Regex("xt=urn:btih:([A-Za-z0-9]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase()
            ?: url.trim()
    }

    private fun ItemStatus.isWritingDestination(): Boolean = when (this) {
        ItemStatus.DOWNLOADING,
        ItemStatus.PAUSED,
        ItemStatus.RETRYING,
        ItemStatus.SAVING -> true
        else -> false
    }
}
