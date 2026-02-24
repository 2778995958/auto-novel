package infra.common

import com.mongodb.client.model.Accumulators
import com.mongodb.client.model.Aggregates
import com.mongodb.client.model.Filters.*
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.ReturnDocument
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.Updates.*
import infra.MongoClient
import infra.MongoCollectionNames
import infra.field
import kotlinx.coroutines.flow.toList
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import org.bson.Document
import org.bson.types.ObjectId
import kotlin.time.Duration.Companion.minutes

class TranslateQueueRepository(
    mongo: MongoClient,
) {
    private val col = mongo.database.getCollection<TranslateQueueJob>(
        MongoCollectionNames.TRANSLATE_QUEUE,
    )

    suspend fun enqueueWebChapters(
        providerId: String,
        novelId: String,
        chapters: List<String>,
        titleJp: String?,
        titleZh: String?,
        submittedBy: String?,
    ): Int {
        val now = Clock.System.now()
        var enqueued = 0
        for (chapterId in chapters) {
            val exists = col.countDocuments(
                and(
                    eq(TranslateQueueJob::type.field(), "web"),
                    eq(TranslateQueueJob::providerId.field(), providerId),
                    eq(TranslateQueueJob::novelId.field(), novelId),
                    eq(TranslateQueueJob::chapterId.field(), chapterId),
                    `in`(TranslateQueueJob::status.field(), listOf("pending", "processing")),
                )
            ) > 0
            if (!exists) {
                col.insertOne(
                    TranslateQueueJob(
                        type = "web",
                        providerId = providerId,
                        novelId = novelId,
                        chapterId = chapterId,
                        titleJp = titleJp,
                        titleZh = titleZh,
                        priority = now.toEpochMilliseconds(),
                        submittedBy = submittedBy,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
                enqueued++
            }
        }
        return enqueued
    }

    suspend fun enqueueWenkuChapters(
        novelId: String,
        volumeId: String,
        chapters: List<String>,
        titleJp: String?,
        titleZh: String?,
        submittedBy: String?,
    ): Int {
        val now = Clock.System.now()
        var enqueued = 0
        for (chapterId in chapters) {
            val exists = col.countDocuments(
                and(
                    eq(TranslateQueueJob::type.field(), "wenku"),
                    eq(TranslateQueueJob::novelId.field(), novelId),
                    eq(TranslateQueueJob::volumeId.field(), volumeId),
                    eq(TranslateQueueJob::chapterId.field(), chapterId),
                    `in`(TranslateQueueJob::status.field(), listOf("pending", "processing")),
                )
            ) > 0
            if (!exists) {
                col.insertOne(
                    TranslateQueueJob(
                        type = "wenku",
                        novelId = novelId,
                        volumeId = volumeId,
                        chapterId = chapterId,
                        titleJp = titleJp,
                        titleZh = titleZh,
                        priority = now.toEpochMilliseconds(),
                        submittedBy = submittedBy,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
                enqueued++
            }
        }
        return enqueued
    }

    companion object {
        const val MAX_CONCURRENT_NOVELS = 10
    }

    suspend fun claimNextJob(pausedNovelKeys: Set<String> = emptySet()): TranslateQueueJob? {
        val now = Clock.System.now()

        // 查詢目前正在翻譯的小說（每本書只允許 1 個 processing）
        val processingNovels = col.aggregate<Document>(listOf(
            Aggregates.match(eq(TranslateQueueJob::status.field(), "processing")),
            Aggregates.group(
                Document(mapOf(
                    "type" to "\$type",
                    "novelId" to "\$novelId",
                    "providerId" to "\$providerId",
                )),
            ),
        )).toList().map { it.get("_id", Document::class.java) }

        // 排除已有 processing job 的小說
        val excludeFilters = processingNovels.map { doc ->
            and(
                eq(TranslateQueueJob::type.field(), doc.getString("type")),
                eq(TranslateQueueJob::novelId.field(), doc.getString("novelId")),
                eq(TranslateQueueJob::providerId.field(), doc.getString("providerId")),
            )
        }.toMutableList()

        // 排除暫停的小說
        pausedNovelKeys.forEach { key ->
            val parts = key.split(":", limit = 3)
            if (parts.size == 3) {
                excludeFilters.add(and(
                    eq(TranslateQueueJob::type.field(), parts[0]),
                    eq(TranslateQueueJob::providerId.field(), parts[1].ifEmpty { null }),
                    eq(TranslateQueueJob::novelId.field(), parts[2]),
                ))
            }
        }

        val filter = if (processingNovels.size >= MAX_CONCURRENT_NOVELS) {
            // 已滿 10 本，不再開新書
            return null
        } else if (excludeFilters.isNotEmpty()) {
            // 排除已在翻譯的書，只取其他書的 pending
            and(
                eq(TranslateQueueJob::status.field(), "pending"),
                nor(excludeFilters),
            )
        } else {
            eq(TranslateQueueJob::status.field(), "pending")
        }

        return col.findOneAndUpdate(
            filter,
            combine(
                set(TranslateQueueJob::status.field(), "processing"),
                set(TranslateQueueJob::updatedAt.field(), now),
                set(TranslateQueueJob::heartbeatAt.field(), now),
            ),
            FindOneAndUpdateOptions()
                .sort(Sorts.ascending(TranslateQueueJob::priority.field()))
                .returnDocument(ReturnDocument.AFTER),
        )
    }

    suspend fun claimNextJobForNovel(
        type: String,
        providerId: String?,
        novelId: String,
    ): TranslateQueueJob? {
        val now = Clock.System.now()
        val filters = mutableListOf(
            eq(TranslateQueueJob::status.field(), "pending"),
            eq(TranslateQueueJob::type.field(), type),
            eq(TranslateQueueJob::novelId.field(), novelId),
        )
        if (providerId != null) {
            filters.add(eq(TranslateQueueJob::providerId.field(), providerId))
        }
        return col.findOneAndUpdate(
            and(filters),
            combine(
                set(TranslateQueueJob::status.field(), "processing"),
                set(TranslateQueueJob::updatedAt.field(), now),
                set(TranslateQueueJob::heartbeatAt.field(), now),
            ),
            FindOneAndUpdateOptions()
                .sort(Sorts.ascending(TranslateQueueJob::priority.field()))
                .returnDocument(ReturnDocument.AFTER),
        )
    }

    suspend fun updateHeartbeat(jobId: ObjectId) {
        col.updateOne(
            eq("_id", jobId),
            combine(
                set(TranslateQueueJob::heartbeatAt.field(), Clock.System.now()),
            ),
        )
    }

    suspend fun updateSegmentProgress(jobId: ObjectId, segmentDone: Int, segmentTotal: Int) {
        col.updateOne(
            eq("_id", jobId),
            combine(
                set(TranslateQueueJob::segmentDone.field(), segmentDone),
                set(TranslateQueueJob::segmentTotal.field(), segmentTotal),
                set(TranslateQueueJob::heartbeatAt.field(), Clock.System.now()),
            ),
        )
    }

    suspend fun markCompleted(jobId: ObjectId) {
        col.updateOne(
            eq("_id", jobId),
            combine(
                set(TranslateQueueJob::status.field(), "completed"),
                set(TranslateQueueJob::updatedAt.field(), Clock.System.now()),
            ),
        )
    }

    suspend fun markFailed(jobId: ObjectId, errorMessage: String?) {
        val job = col.find(eq("_id", jobId)).toList().firstOrNull() ?: return
        val now = Clock.System.now()

        if (!job.requeued && job.retryCount < 2) {
            // 同位置重試
            col.updateOne(
                eq("_id", jobId),
                combine(
                    set(TranslateQueueJob::status.field(), "pending"),
                    set(TranslateQueueJob::retryCount.field(), job.retryCount + 1),
                    set(TranslateQueueJob::errorMessage.field(), errorMessage),
                    set(TranslateQueueJob::updatedAt.field(), now),
                ),
            )
        } else if (!job.requeued && job.retryCount >= 2) {
            // 移到隊尾
            col.updateOne(
                eq("_id", jobId),
                combine(
                    set(TranslateQueueJob::status.field(), "pending"),
                    set(TranslateQueueJob::requeued.field(), true),
                    set(TranslateQueueJob::retryCount.field(), 0),
                    set(TranslateQueueJob::priority.field(), now.toEpochMilliseconds()),
                    set(TranslateQueueJob::errorMessage.field(), errorMessage),
                    set(TranslateQueueJob::updatedAt.field(), now),
                ),
            )
        } else if (job.requeued && job.retryCount < 2) {
            // 隊尾重試
            col.updateOne(
                eq("_id", jobId),
                combine(
                    set(TranslateQueueJob::status.field(), "pending"),
                    set(TranslateQueueJob::retryCount.field(), job.retryCount + 1),
                    set(TranslateQueueJob::errorMessage.field(), errorMessage),
                    set(TranslateQueueJob::updatedAt.field(), now),
                ),
            )
        } else {
            // 踢除
            col.updateOne(
                eq("_id", jobId),
                combine(
                    set(TranslateQueueJob::status.field(), "failed"),
                    set(TranslateQueueJob::errorMessage.field(), errorMessage),
                    set(TranslateQueueJob::updatedAt.field(), now),
                ),
            )
        }
    }

    @Serializable
    data class QueueStatus(
        val pendingCount: Long,
        val processingCount: Long,
        val completedCount: Long,
        val failedCount: Long,
        val jobs: List<TranslateQueueJob>,
        val totalPages: Long,
    )

    suspend fun getQueueStatus(page: Int, pageSize: Int, filter: String = "active"): QueueStatus {
        val pendingCount = col.countDocuments(eq(TranslateQueueJob::status.field(), "pending"))
        val processingCount = col.countDocuments(eq(TranslateQueueJob::status.field(), "processing"))
        val completedCount = col.countDocuments(eq(TranslateQueueJob::status.field(), "completed"))
        val failedCount = col.countDocuments(eq(TranslateQueueJob::status.field(), "failed"))

        val statusFilter = when (filter) {
            "completed" -> eq(TranslateQueueJob::status.field(), "completed")
            "failed" -> eq(TranslateQueueJob::status.field(), "failed")
            "finished" -> `in`(TranslateQueueJob::status.field(), listOf("completed", "failed"))
            else -> `in`(TranslateQueueJob::status.field(), listOf("pending", "processing"))
        }
        val total = col.countDocuments(statusFilter)
        val totalPages = if (total == 0L) 0L else (total - 1) / pageSize + 1

        val sortOrder = when (filter) {
            "completed", "failed", "finished" -> Sorts.descending(TranslateQueueJob::updatedAt.field())
            else -> Sorts.ascending(TranslateQueueJob::priority.field())
        }

        val jobs = col.find(statusFilter)
            .sort(sortOrder)
            .skip(page * pageSize)
            .limit(pageSize)
            .toList()

        return QueueStatus(
            pendingCount = pendingCount,
            processingCount = processingCount,
            completedCount = completedCount,
            failedCount = failedCount,
            jobs = jobs,
            totalPages = totalPages,
        )
    }

    data class NovelQueueSummary(
        val type: String,
        val providerId: String?,
        val novelId: String,
        val titleJp: String?,
        val titleZh: String?,
        val pending: Int,
        val processing: Int,
        val completed: Int,
        val failed: Int,
        val segmentTotal: Int,
        val segmentDone: Int,
    )

    suspend fun getNovelSummaries(): List<NovelQueueSummary> {
        // 按 type+novelId+providerId 分組（以書為單位），統計各狀態數量
        val pipeline = listOf(
            Aggregates.group(
                Document(mapOf(
                    "type" to "\$type",
                    "novelId" to "\$novelId",
                    "providerId" to "\$providerId",
                )),
                Accumulators.first("titleJp", "\$titleJp"),
                Accumulators.first("titleZh", "\$titleZh"),
                Accumulators.sum("pending", Document("\$cond", listOf(Document("\$eq", listOf("\$status", "pending")), 1, 0))),
                Accumulators.sum("processing", Document("\$cond", listOf(Document("\$eq", listOf("\$status", "processing")), 1, 0))),
                Accumulators.sum("completed", Document("\$cond", listOf(Document("\$eq", listOf("\$status", "completed")), 1, 0))),
                Accumulators.sum("failed", Document("\$cond", listOf(Document("\$eq", listOf("\$status", "failed")), 1, 0))),
                // 取 processing job 的分段進度（每本書最多 1 個 processing）
                Accumulators.sum("segmentTotal", Document("\$cond", listOf(Document("\$eq", listOf("\$status", "processing")), "\$segmentTotal", 0))),
                Accumulators.sum("segmentDone", Document("\$cond", listOf(Document("\$eq", listOf("\$status", "processing")), "\$segmentDone", 0))),
            ),
            Aggregates.sort(Sorts.descending("pending")),
        )

        return col.aggregate<Document>(pipeline)
            .toList()
            .map { doc ->
                val id = doc.get("_id", Document::class.java)
                NovelQueueSummary(
                    type = id.getString("type"),
                    providerId = id.getString("providerId"),
                    novelId = id.getString("novelId"),
                    titleJp = doc.getString("titleJp"),
                    titleZh = doc.getString("titleZh"),
                    pending = doc.getInteger("pending", 0),
                    processing = doc.getInteger("processing", 0),
                    completed = doc.getInteger("completed", 0),
                    failed = doc.getInteger("failed", 0),
                    segmentTotal = doc.getInteger("segmentTotal", 0),
                    segmentDone = doc.getInteger("segmentDone", 0),
                )
            }
    }

    suspend fun cancelBySubmitter(
        userId: String,
        type: String,
        providerId: String?,
        novelId: String,
        volumeId: String?,
    ): Long {
        val filters = mutableListOf(
            eq(TranslateQueueJob::submittedBy.field(), userId),
            `in`(TranslateQueueJob::status.field(), listOf("pending", "processing")),
            eq(TranslateQueueJob::type.field(), type),
            eq(TranslateQueueJob::novelId.field(), novelId),
        )
        if (type == "web" && providerId != null) {
            filters.add(eq(TranslateQueueJob::providerId.field(), providerId))
        }
        if (type == "wenku" && volumeId != null) {
            filters.add(eq(TranslateQueueJob::volumeId.field(), volumeId))
        }
        return col.deleteMany(and(filters)).deletedCount
    }

    suspend fun forceCancel(
        type: String,
        providerId: String?,
        novelId: String,
        volumeId: String?,
    ): Long {
        val filters = mutableListOf(
            `in`(TranslateQueueJob::status.field(), listOf("pending", "processing")),
            eq(TranslateQueueJob::type.field(), type),
            eq(TranslateQueueJob::novelId.field(), novelId),
        )
        if (type == "web" && providerId != null) {
            filters.add(eq(TranslateQueueJob::providerId.field(), providerId))
        }
        if (type == "wenku" && volumeId != null) {
            filters.add(eq(TranslateQueueJob::volumeId.field(), volumeId))
        }
        return col.deleteMany(and(filters)).deletedCount
    }

    suspend fun addKickVote(jobId: String, userId: String): Boolean {
        val job = col.findOneAndUpdate(
            and(
                eq("_id", ObjectId(jobId)),
                `in`(TranslateQueueJob::status.field(), listOf("pending", "processing")),
                nin(TranslateQueueJob::kickVotes.field(), listOf(userId)),
            ),
            addToSet(TranslateQueueJob::kickVotes.field(), userId),
            FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER),
        ) ?: return false

        if (job.kickVotes.size >= 1) {
            // 刪除該小說所有 pending 任務
            val filters = mutableListOf(
                eq(TranslateQueueJob::type.field(), job.type),
                eq(TranslateQueueJob::novelId.field(), job.novelId),
                eq(TranslateQueueJob::status.field(), "pending"),
            )
            if (job.type == "web" && job.providerId != null) {
                filters.add(eq(TranslateQueueJob::providerId.field(), job.providerId))
            }
            if (job.type == "wenku" && job.volumeId != null) {
                filters.add(eq(TranslateQueueJob::volumeId.field(), job.volumeId))
            }
            col.deleteMany(and(filters))
            return true
        }
        return false
    }

    suspend fun resetAllProcessing(): Long {
        val now = Clock.System.now()
        return col.updateMany(
            eq(TranslateQueueJob::status.field(), "processing"),
            combine(
                set(TranslateQueueJob::status.field(), "pending"),
                set(TranslateQueueJob::segmentDone.field(), 0),
                set(TranslateQueueJob::segmentTotal.field(), 0),
                set(TranslateQueueJob::updatedAt.field(), now),
            ),
        ).modifiedCount
    }

    suspend fun deleteFinished(): Long {
        return col.deleteMany(
            `in`(TranslateQueueJob::status.field(), listOf("completed", "failed"))
        ).deletedCount
    }

    suspend fun retryAllFailed(): Long {
        val now = Clock.System.now()
        return col.updateMany(
            eq(TranslateQueueJob::status.field(), "failed"),
            combine(
                set(TranslateQueueJob::status.field(), "pending"),
                set(TranslateQueueJob::retryCount.field(), 0),
                set(TranslateQueueJob::requeued.field(), false),
                set(TranslateQueueJob::priority.field(), now.toEpochMilliseconds()),
                set(TranslateQueueJob::errorMessage.field(), null),
                set(TranslateQueueJob::updatedAt.field(), now),
            ),
        ).modifiedCount
    }

    suspend fun recoverStuckJobs(): Long {
        val threshold = Clock.System.now() - 10.minutes
        val now = Clock.System.now()

        // heartbeatAt 不為 null 且超時
        val withHeartbeat = col.updateMany(
            and(
                eq(TranslateQueueJob::status.field(), "processing"),
                ne(TranslateQueueJob::heartbeatAt.field(), null),
                lt(TranslateQueueJob::heartbeatAt.field(), threshold),
            ),
            combine(
                set(TranslateQueueJob::status.field(), "pending"),
                set(TranslateQueueJob::updatedAt.field(), now),
            ),
        ).modifiedCount

        // heartbeatAt 為 null，用 updatedAt 判斷
        val withoutHeartbeat = col.updateMany(
            and(
                eq(TranslateQueueJob::status.field(), "processing"),
                eq(TranslateQueueJob::heartbeatAt.field(), null),
                lt(TranslateQueueJob::updatedAt.field(), threshold),
            ),
            combine(
                set(TranslateQueueJob::status.field(), "pending"),
                set(TranslateQueueJob::updatedAt.field(), now),
            ),
        ).modifiedCount

        return withHeartbeat + withoutHeartbeat
    }
}
