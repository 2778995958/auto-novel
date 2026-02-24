package infra.common

import kotlinx.datetime.Instant
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.bson.types.ObjectId

@Serializable
data class TranslateQueueJob(
    @Contextual @SerialName("_id") val id: ObjectId = ObjectId(),
    val type: String,                   // "web" | "wenku"
    val providerId: String? = null,     // web 用
    val novelId: String,
    val volumeId: String? = null,       // wenku 用
    val chapterId: String,
    val titleJp: String? = null,
    val titleZh: String? = null,
    val status: String = "pending",     // pending / processing / completed / failed
    val retryCount: Int = 0,
    val requeued: Boolean = false,
    val priority: Long,                 // epoch millis, 越小越優先 (FIFO)
    val errorMessage: String? = null,
    val submittedBy: String? = null,
    val kickVotes: List<String> = emptyList(),
    val segmentTotal: Int = 0,
    val segmentDone: Int = 0,
    @Contextual val createdAt: Instant,
    @Contextual val updatedAt: Instant,
    @Contextual val heartbeatAt: Instant? = null,
)
