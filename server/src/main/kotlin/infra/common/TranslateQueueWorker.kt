package infra.common

import infra.web.repository.WebNovelChapterRepository
import infra.web.repository.WebNovelMetadataRepository
import infra.wenku.repository.WenkuNovelMetadataRepository
import infra.wenku.repository.WenkuNovelVolumeRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.slf4j.LoggerFactory

class TranslateQueueWorker(
    private val queueRepo: TranslateQueueRepository,
    private val sakuraClient: SakuraClient,
    private val webMetadataRepo: WebNovelMetadataRepository,
    private val webChapterRepo: WebNovelChapterRepository,
    private val wenkuMetadataRepo: WenkuNovelMetadataRepository,
    private val wenkuVolumeRepo: WenkuNovelVolumeRepository,
) {
    private val logger = LoggerFactory.getLogger("TranslateQueueWorker")
    private val concurrency = 10

    private var workerScope: CoroutineScope? = null
    val isRunning: Boolean get() = workerScope?.isActive == true

    // 暫停的小說 key = "type:providerId:novelId"
    private val pausedNovels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun novelKey(type: String, providerId: String?, novelId: String) =
        "$type:${providerId ?: ""}:$novelId"

    fun pauseNovel(type: String, providerId: String?, novelId: String) {
        pausedNovels.add(novelKey(type, providerId, novelId))
    }

    fun resumeNovel(type: String, providerId: String?, novelId: String) {
        pausedNovels.remove(novelKey(type, providerId, novelId))
    }

    fun isNovelPaused(type: String, providerId: String?, novelId: String) =
        pausedNovels.contains(novelKey(type, providerId, novelId))

    fun start(parentScope: CoroutineScope) {
        if (isRunning) return
        pausedNovels.clear()
        val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Default)
        workerScope = scope

        val channel = Channel<TranslateQueueJob>(concurrency)

        // 單一 dispatcher：序列化 claim，避免競爭
        scope.launch {
            logger.info("TranslateQueueWorker dispatcher started")
            sakuraClient.detectModel()

            while (isActive) {
                try {
                    val job = queueRepo.claimNextJob(pausedNovels)
                    if (job == null) {
                        delay(3000)
                        continue
                    }
                    channel.send(job)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Dispatcher error: ${e.message}", e)
                    delay(5000)
                }
            }
        }

        // 多個 worker 從 channel 取任務處理
        repeat(concurrency) { index ->
            scope.launch {
                logger.info("TranslateQueueWorker[$index] started")
                for (job in channel) {
                    var current: TranslateQueueJob? = job
                    // 持續翻譯同一本書直到沒有待處理章節
                    while (current != null) {
                        val j = current
                        logger.info("Worker[$index] processing job ${j.id}: type=${j.type}, novelId=${j.novelId}, chapterId=${j.chapterId}")
                        try {
                            when (j.type) {
                                "web" -> processWebJob(j)
                                "wenku" -> processWenkuJob(j)
                                else -> throw RuntimeException("Unknown job type: ${j.type}")
                            }
                            queueRepo.markCompleted(j.id)
                            logger.info("Worker[$index] job ${j.id} completed")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logger.error("Worker[$index] job ${j.id} failed: ${e.message}", e)
                            queueRepo.markFailed(j.id, e.message)
                        }
                        // 無論成功或失敗，繼續同本書下一章（和 Sakura 工作區一樣）
                        val key = novelKey(j.type, j.providerId, j.novelId)
                        current = if (!pausedNovels.contains(key)) {
                            queueRepo.claimNextJobForNovel(j.type, j.providerId, j.novelId)
                        } else null
                    }
                }
            }
        }

        // 回收卡住的任務
        scope.launch {
            while (isActive) {
                delay(60_000)
                try {
                    val recovered = queueRepo.recoverStuckJobs()
                    if (recovered > 0) {
                        logger.info("Recovered $recovered stuck jobs")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("recoverStuckJobs error: ${e.message}", e)
                }
            }
        }
    }

    fun stop() {
        logger.info("TranslateQueueWorker stopping")
        workerScope?.cancel()
        workerScope = null
        // 不清 pausedNovels，由 route 填入所有活躍小說
    }

    fun pauseAllNovels(keys: List<String>) {
        pausedNovels.addAll(keys)
    }

    private suspend fun processWebJob(job: TranslateQueueJob) {
        val providerId = job.providerId ?: throw RuntimeException("Web job missing providerId")

        // 取 glossary
        val novel = webMetadataRepo.get(providerId, job.novelId)
            ?: throw RuntimeException("Novel not found: ${providerId}/${job.novelId}")
        val glossary = novel.glossary

        // 取章節
        val chapter = webChapterRepo.getOrSyncRemote(providerId, job.novelId, job.chapterId)
            .getOrThrow()

        // 檢查是否已翻譯且未過期
        if (chapter.sakuraParagraphs != null && chapter.sakuraVersion == "0.9") {
            logger.info("Job ${job.id}: chapter already translated, skipping")
            return
        }

        // 翻譯
        val translated = sakuraClient.translateChapter(
            paragraphs = chapter.paragraphs,
            glossary = glossary,
            onSegmentDone = { done, total -> queueRepo.updateSegmentProgress(job.id, done, total) },
        )

        // 儲存
        webChapterRepo.updateTranslation(
            providerId = providerId,
            novelId = job.novelId,
            chapterId = job.chapterId,
            translatorId = TranslatorId.Sakura,
            glossary = Glossary(
                id = novel.glossaryUuid ?: "no glossary",
                map = glossary,
            ),
            paragraphsZh = translated,
        )
    }

    private suspend fun processWenkuJob(job: TranslateQueueJob) {
        val volumeId = job.volumeId ?: throw RuntimeException("Wenku job missing volumeId")

        // 取 glossary
        val novel = wenkuMetadataRepo.get(job.novelId)
            ?: throw RuntimeException("Wenku novel not found: ${job.novelId}")
        val glossary = novel.glossary

        // 取章節
        val volume = wenkuVolumeRepo.getVolume(job.novelId, volumeId)
            ?: throw RuntimeException("Volume not found: ${job.novelId}/$volumeId")
        val jpLines = volume.getChapter(job.chapterId)
            ?: throw RuntimeException("Chapter not found: ${job.chapterId}")

        // 檢查是否已翻譯且未過期
        val chapterGlossary = volume.getChapterGlossary(TranslatorId.Sakura, job.chapterId)
        val translated = volume.translationExist(TranslatorId.Sakura, job.chapterId)
        if (translated && chapterGlossary?.sakuraVersion == "0.9") {
            logger.info("Job ${job.id}: chapter already translated, skipping")
            return
        }

        // 翻譯
        val translatedLines = sakuraClient.translateChapter(
            paragraphs = jpLines,
            glossary = glossary,
            onSegmentDone = { done, total -> queueRepo.updateSegmentProgress(job.id, done, total) },
        )

        // 儲存
        volume.setTranslation(
            translatorId = TranslatorId.Sakura,
            chapterId = job.chapterId,
            lines = translatedLines,
        )
        volume.setChapterGlossary(
            translatorId = TranslatorId.Sakura,
            chapterId = job.chapterId,
            glossaryUuid = novel.glossaryUuid,
            glossary = glossary,
            sakuraVersion = "0.9",
        )
    }
}
