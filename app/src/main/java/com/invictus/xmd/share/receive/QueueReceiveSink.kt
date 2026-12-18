package com.invictus.xmd.share.receive

import com.invictus.xmd.database.entities.QueueItem
import com.invictus.xmd.domain.download.CategoryDetector
import com.invictus.xmd.domain.download.ItemStatus
import com.invictus.xmd.domain.download.MediaPlatform
import com.invictus.xmd.repository.QueueRepository

/** Shows each received file as a normal row in the Downloads list (source = Wi-Fi, status = Receiving). */
class QueueReceiveSink : ReceiveSink {
    override fun start(id: String, fileName: String, source: String, saveDir: String, bytesTotal: Long, startedAtMs: Long) {
        QueueRepository.addReceiving(
            QueueItem(
                id = id,
                sourceUrl = source,
                status = ItemStatus.RECEIVING,
                fileName = fileName,
                bytesTotal = bytesTotal,
                downloadStartedAtMs = startedAtMs,
                category = CategoryDetector.detect(fileName, fileName),
                customSaveDirPath = saveDir,
                platform = MediaPlatform.WIFI,
            ),
        )
    }

    override fun progress(id: String, bytesDone: Long, bytesTotal: Long, speedBps: Double) {
        QueueRepository.reportReceive(id, bytesDone, bytesTotal, speedBps)
    }

    override fun finish(id: String, filePath: String, fileName: String, sizeBytes: Long) {
        QueueRepository.finishReceive(id, filePath, fileName, sizeBytes)
    }

    override fun fail(id: String, error: String) {
        QueueRepository.failReceive(id, error)
    }
}
