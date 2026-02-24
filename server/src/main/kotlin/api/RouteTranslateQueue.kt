package api

import api.plugins.*
import infra.common.TranslateQueueJob
import infra.common.TranslateQueueRepository
import infra.common.TranslateQueueWorker
import infra.common.TranslatorId
import infra.web.repository.WebNovelChapterRepository
import infra.web.repository.WebNovelMetadataRepository
import infra.wenku.repository.WenkuNovelMetadataRepository
import infra.wenku.repository.WenkuNovelVolumeRepository
import io.ktor.server.request.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import org.koin.ktor.ext.inject

fun Route.routeTranslateQueue() {
    val service by inject<TranslateQueueApi>()
    val worker by inject<TranslateQueueWorker>()
    val queueRepo by inject<TranslateQueueRepository>()
    service.workerRef = worker

    authenticateDb {
        post("/translate-queue/enqueue") {
            val user = call.user()
            val body = call.receive<TranslateQueueApi.EnqueueBody>()
            call.tryRespond {
                service.enqueue(user, body)
            }
        }

        post("/translate-queue/cancel") {
            val user = call.user()
            val body = call.receive<TranslateQueueApi.CancelBody>()
            call.tryRespond {
                service.cancel(user, body)
            }
        }

        post("/translate-queue/force-cancel") {
            val user = call.user()
            val body = call.receive<TranslateQueueApi.CancelBody>()
            call.tryRespond {
                service.forceCancel(user, body)
            }
        }

        post("/translate-queue/vote-kick") {
            val user = call.user()
            val body = call.receive<TranslateQueueApi.VoteKickBody>()
            call.tryRespond {
                service.voteKick(user, body)
            }
        }

        post("/translate-queue/start") {
            val user = call.user()
            user.requireAdmin()
            call.tryRespond {
                val scope = kotlinx.coroutines.CoroutineScope(
                    kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
                )
                worker.start(scope)
                "ok"
            }
        }

        post("/translate-queue/stop") {
            val user = call.user()
            user.requireAdmin()
            call.tryRespond {
                worker.stop()
                queueRepo.resetAllProcessing()
                // 把所有活躍小說標記為暫停
                val novels = queueRepo.getNovelSummaries()
                    .filter { it.pending > 0 || it.processing > 0 }
                val keys = novels.map { worker.novelKey(it.type, it.providerId, it.novelId) }
                worker.pauseAllNovels(keys)
                "ok"
            }
        }

        post("/translate-queue/delete-finished") {
            val user = call.user()
            user.requireAdmin()
            call.tryRespond {
                queueRepo.deleteFinished()
                "ok"
            }
        }

        post("/translate-queue/retry-failed") {
            val user = call.user()
            user.requireAdmin()
            call.tryRespond {
                queueRepo.retryAllFailed()
                "ok"
            }
        }

        post("/translate-queue/pause-novel") {
            val user = call.user()
            user.requireAdmin()
            val body = call.receive<TranslateQueueApi.CancelBody>()
            call.tryRespond {
                worker.pauseNovel(body.type, body.providerId, body.novelId)
                "ok"
            }
        }

        post("/translate-queue/resume-novel") {
            val user = call.user()
            user.requireAdmin()
            val body = call.receive<TranslateQueueApi.CancelBody>()
            call.tryRespond {
                worker.resumeNovel(body.type, body.providerId, body.novelId)
                "ok"
            }
        }
    }

    get("/translate-queue/status") {
        val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
        val pageSize = call.request.queryParameters["pageSize"]?.toIntOrNull() ?: 20
        val filter = call.request.queryParameters["filter"] ?: "active"
        call.tryRespond {
            service.getStatus(page, pageSize, filter, worker.isRunning)
        }
    }
}

class TranslateQueueApi(
    private val queueRepo: TranslateQueueRepository,
    private val webMetadataRepo: WebNovelMetadataRepository,
    private val webChapterRepo: WebNovelChapterRepository,
    private val wenkuMetadataRepo: WenkuNovelMetadataRepository,
    private val wenkuVolumeRepo: WenkuNovelVolumeRepository,
    var workerRef: TranslateQueueWorker? = null,
) {
    @Serializable
    data class EnqueueBody(
        val type: String,
        val providerId: String? = null,
        val novelId: String,
        val volumeId: String? = null,
        val total: Int? = null,
    )

    @Serializable
    data class EnqueueResult(
        val enqueuedCount: Int,
        val skippedCount: Int,
    )

    @Serializable
    data class CancelBody(
        val type: String,
        val providerId: String? = null,
        val novelId: String,
        val volumeId: String? = null,
    )

    @Serializable
    data class VoteKickBody(
        val jobId: String,
    )

    suspend fun enqueue(user: User, body: EnqueueBody): EnqueueResult {
        user.requireNovelAccess()

        return when (body.type) {
            "web" -> enqueueWeb(user.id, body)
            "wenku" -> enqueueWenku(user.id, body)
            else -> throwBadRequest("不支持的类型: ${body.type}")
        }
    }

    private suspend fun enqueueWeb(userId: String, body: EnqueueBody): EnqueueResult {
        val providerId = body.providerId ?: throwBadRequest("缺少 providerId")

        val novel = webMetadataRepo.get(providerId, body.novelId)
        val outlines = webChapterRepo.getTranslationOutlines(
            providerId = providerId,
            novelId = body.novelId,
            translatorId = TranslatorId.Sakura,
        )

        val chaptersToEnqueue = if (outlines.isNotEmpty()) {
            outlines
                .filter { !it.translated || it.sakuraVersion != "0.9" }
                .map { it.chapterId }
        } else if (body.total != null && body.total > 0) {
            (1..body.total).map { it.toString() }
        } else {
            emptyList()
        }

        if (chaptersToEnqueue.isEmpty()) {
            return EnqueueResult(enqueuedCount = 0, skippedCount = outlines.size)
        }

        val enqueued = queueRepo.enqueueWebChapters(
            providerId = providerId,
            novelId = body.novelId,
            chapters = chaptersToEnqueue,
            titleJp = novel?.titleJp,
            titleZh = novel?.titleZh,
            submittedBy = userId,
        )

        return EnqueueResult(
            enqueuedCount = enqueued,
            skippedCount = chaptersToEnqueue.size - enqueued,
        )
    }

    private suspend fun enqueueWenku(userId: String, body: EnqueueBody): EnqueueResult {
        val volumeId = body.volumeId ?: throwBadRequest("缺少 volumeId")

        val novel = wenkuMetadataRepo.get(body.novelId)
        val volume = if (novel != null) wenkuVolumeRepo.getVolume(body.novelId, volumeId) else null

        val chaptersToEnqueue = if (volume != null) {
            val chapters = volume.listChapter()
            chapters.filter { chapterId ->
                val translated = volume.translationExist(TranslatorId.Sakura, chapterId)
                val chapterGlossary = volume.getChapterGlossary(TranslatorId.Sakura, chapterId)
                !translated || chapterGlossary?.sakuraVersion != "0.9"
            }
        } else if (body.total != null && body.total > 0) {
            (1..body.total).map { it.toString() }
        } else {
            emptyList()
        }

        if (chaptersToEnqueue.isEmpty()) {
            return EnqueueResult(enqueuedCount = 0, skippedCount = 0)
        }

        val enqueued = queueRepo.enqueueWenkuChapters(
            novelId = body.novelId,
            volumeId = volumeId,
            chapters = chaptersToEnqueue,
            titleJp = novel?.title,
            titleZh = novel?.titleZh,
            submittedBy = userId,
        )

        return EnqueueResult(
            enqueuedCount = enqueued,
            skippedCount = chaptersToEnqueue.size - enqueued,
        )
    }

    @Serializable
    data class QueueJobDto(
        val id: String,
        val type: String,
        val providerId: String? = null,
        val novelId: String,
        val volumeId: String? = null,
        val chapterId: String,
        val titleJp: String? = null,
        val titleZh: String? = null,
        val status: String,
        val retryCount: Int,
        val requeued: Boolean,
        val priority: Long,
        val errorMessage: String? = null,
        val submittedBy: String? = null,
        val kickVotes: List<String>,
        val createdAt: Long,
        val updatedAt: Long,
        val heartbeatAt: Long? = null,
    )

    @Serializable
    data class NovelSummaryDto(
        val type: String,
        val providerId: String? = null,
        val novelId: String,
        val titleJp: String? = null,
        val titleZh: String? = null,
        val pending: Int,
        val processing: Int,
        val completed: Int,
        val failed: Int,
        val paused: Boolean = false,
        val segmentTotal: Int = 0,
        val segmentDone: Int = 0,
    )

    @Serializable
    data class QueueStatusDto(
        val pendingCount: Long,
        val processingCount: Long,
        val completedCount: Long,
        val failedCount: Long,
        val workerRunning: Boolean,
        val novels: List<NovelSummaryDto>,
        val jobs: List<QueueJobDto>,
        val totalPages: Long,
    )

    private fun TranslateQueueJob.toDto() = QueueJobDto(
        id = id.toHexString(),
        type = type,
        providerId = providerId,
        novelId = novelId,
        volumeId = volumeId,
        chapterId = chapterId,
        titleJp = titleJp,
        titleZh = titleZh,
        status = status,
        retryCount = retryCount,
        requeued = requeued,
        priority = priority,
        errorMessage = errorMessage,
        submittedBy = submittedBy,
        kickVotes = kickVotes,
        createdAt = createdAt.toEpochMilliseconds(),
        updatedAt = updatedAt.toEpochMilliseconds(),
        heartbeatAt = heartbeatAt?.toEpochMilliseconds(),
    )

    suspend fun getStatus(page: Int, pageSize: Int, filter: String = "active", workerRunning: Boolean = false): QueueStatusDto {
        validatePageNumber(page)
        validatePageSize(pageSize)
        val status = queueRepo.getQueueStatus(page, pageSize, filter)
        val novels = queueRepo.getNovelSummaries()
            .filter { if (filter == "active") it.pending > 0 || it.processing > 0 else true }
            .map {
            NovelSummaryDto(
                type = it.type,
                providerId = it.providerId,
                novelId = it.novelId,
                titleJp = it.titleJp,
                titleZh = it.titleZh,
                pending = it.pending,
                processing = it.processing,
                completed = it.completed,
                failed = it.failed,
                paused = workerRef?.isNovelPaused(it.type, it.providerId, it.novelId) ?: false,
                segmentTotal = it.segmentTotal,
                segmentDone = it.segmentDone,
            )
        }
        return QueueStatusDto(
            pendingCount = status.pendingCount,
            processingCount = status.processingCount,
            completedCount = status.completedCount,
            failedCount = status.failedCount,
            workerRunning = workerRunning,
            novels = novels,
            jobs = status.jobs.map { it.toDto() },
            totalPages = status.totalPages,
        )
    }

    suspend fun cancel(user: User, body: CancelBody) {
        queueRepo.cancelBySubmitter(
            userId = user.id,
            type = body.type,
            providerId = body.providerId,
            novelId = body.novelId,
            volumeId = body.volumeId,
        )
    }

    suspend fun forceCancel(user: User, body: CancelBody) {
        user.requireAdmin()
        queueRepo.forceCancel(
            type = body.type,
            providerId = body.providerId,
            novelId = body.novelId,
            volumeId = body.volumeId,
        )
    }

    suspend fun voteKick(user: User, body: VoteKickBody) {
        user.requireSeniorAccess()
        queueRepo.addKickVote(body.jobId, user.id)
    }
}
