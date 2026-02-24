package infra.common

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.java.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import kotlin.math.ceil
import kotlin.math.max

class SakuraClient(
    endpoint: String,
) {
    private val logger = LoggerFactory.getLogger("SakuraClient")

    private val baseUrl = endpoint.trimEnd('/')
    private val apiBase = if (baseUrl.endsWith("/v1")) baseUrl else "$baseUrl/v1"

    private val httpClient = HttpClient(Java) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true })
        }
        engine {
            config {
                connectTimeout(java.time.Duration.ofSeconds(30))
            }
        }
    }

    private var version: String = "0.9"

    @Serializable
    private data class ModelsResponse(val data: List<ModelData>)

    @Serializable
    private data class ModelData(val id: String)

    @Serializable
    private data class ChatMessage(val role: String, val content: String)

    @Serializable
    private data class ChatRequest(
        val model: String = "",
        val messages: List<ChatMessage>,
        val temperature: Double = 0.1,
        val top_p: Double = 0.3,
        val max_tokens: Int,
        val frequency_penalty: Double = 0.0,
    )

    @Serializable
    private data class ChatResponse(
        val choices: List<Choice>,
        val usage: Usage,
    )

    @Serializable
    private data class Choice(val message: ChoiceMessage)

    @Serializable
    private data class ChoiceMessage(val content: String?)

    @Serializable
    private data class Usage(
        val completion_tokens: Int,
        val prompt_tokens: Int = 0,
        val total_tokens: Int = 0,
    )

    suspend fun detectModel() {
        try {
            val resp = httpClient.get("$apiBase/models") {
                header("ngrok-skip-browser-warning", "69420")
            }
            val models = resp.body<ModelsResponse>()
            val modelId = models.data.firstOrNull()?.id?.removeSuffix(".gguf") ?: return
            version = when {
                modelId.contains("0.8") -> "0.8"
                modelId.contains("0.9") -> "0.9"
                modelId.contains("0.10") -> "0.10"
                modelId.contains("1.0") -> "1.0"
                else -> "0.9"
            }
            logger.info("Sakura model detected: $modelId, version: $version")
        } catch (e: Exception) {
            logger.warn("Failed to detect Sakura model: ${e.message}")
        }
    }

    private data class TranslateResult(val text: String, val hasDegradation: Boolean)

    private suspend fun createChatCompletions(
        text: String,
        glossary: Map<String, String>,
        prevText: String,
        hasDegradation: Boolean = false,
    ): TranslateResult {
        val messages = mutableListOf<ChatMessage>()

        // 全形數字轉半形
        var processedText = text.replace(Regex("[\uff10-\uff19]")) { match ->
            val ch = match.value[0]
            (ch.code - 0xFEE0).toChar().toString()
        }

        when (version) {
            "1.0" -> {
                messages.add(ChatMessage("system",
                    "你是一个轻小说翻译模型，可以流畅通顺地以日本轻小说的风格将日文翻译成简体中文，并联系上下文正确使用人称代词，不擅自添加原文中没有的代词。"))
                if (prevText.isNotEmpty()) {
                    messages.add(ChatMessage("assistant", prevText))
                }
                if (glossary.isEmpty()) {
                    messages.add(ChatMessage("user", "将下面的日文文本翻译成中文：$processedText"))
                } else {
                    val glossaryHint = glossary.entries.joinToString("\n") { "${it.key}->${it.value}" }
                    messages.add(ChatMessage("user",
                        "根据以下术语表（可以为空）：\n$glossaryHint\n将下面的日文文本根据对应关系和备注翻译成中文：$processedText"))
                }
            }
            "0.10" -> {
                messages.add(ChatMessage("system",
                    "你是一个轻小说翻译模型，可以流畅通顺地使用给定的术语表以日本轻小说的风格将日文翻译成简体中文，并联系上下文正确使用人称代词，注意不要混淆使役态和被动态的主语和宾语，不要擅自添加原文中没有的代词，也不要擅自增加或减少换行。"))
                if (prevText.isNotEmpty()) {
                    messages.add(ChatMessage("assistant", prevText))
                }
                val glossaryHint = glossary.entries.joinToString("\n") { "${it.key}->${it.value}" }
                messages.add(ChatMessage("user",
                    "根据以下术语表（可以为空）：\n$glossaryHint\n\n将下面的日文文本根据上述术语表的对应关系和备注翻译成中文：$processedText"))
            }
            else -> {
                messages.add(ChatMessage("system",
                    "你是一个轻小说翻译模型，可以流畅通顺地以日本轻小说的风格将日文翻译成简体中文，并联系上下文正确使用人称代词，不擅自添加原文中没有的代词。"))
                if (prevText.isNotEmpty()) {
                    messages.add(ChatMessage("assistant", prevText))
                }
                // 替換術語表詞彙（按長度降序）
                for (wordJp in glossary.keys.sortedByDescending { it.length }) {
                    processedText = processedText.replace(wordJp, glossary[wordJp]!!)
                }
                messages.add(ChatMessage("user", "将下面的日文文本翻译成中文：$processedText"))
            }
        }

        val maxNewToken = max(ceil(processedText.length * 1.7).toInt(), 100)
        val resp = httpClient.post("$apiBase/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody(ChatRequest(
                messages = messages,
                max_tokens = maxNewToken,
                frequency_penalty = if (hasDegradation) 0.2 else 0.0,
            ))
        }
        val completion = resp.body<ChatResponse>()
        val content = completion.choices.firstOrNull()?.message?.content ?: ""

        return TranslateResult(
            text = content,
            hasDegradation = completion.usage.completion_tokens >= maxNewToken,
        )
    }

    /**
     * 翻譯完整章節。
     * @param paragraphs 日文段落列表
     * @param glossary 術語表
     * @param onSegmentDone 每完成一個 segment 的回調（用於更新心跳）
     * @return 翻譯後的段落列表
     */
    suspend fun translateChapter(
        paragraphs: List<String>,
        glossary: Map<String, String>,
        onSegmentDone: suspend (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<String> {
        // 分段（500 字元）
        val segments = segmentParagraphs(paragraphs, 500)
        val allResults = mutableListOf<String>()
        val prevSegResults = mutableListOf<List<String>>()

        for ((index, seg) in segments.withIndex()) {
            val translated = translateSegment(seg, glossary, prevSegResults)
            allResults.addAll(translated)
            prevSegResults.add(translated)
            onSegmentDone(index + 1, segments.size)
        }

        return allResults
    }

    private fun segmentParagraphs(paragraphs: List<String>, maxLength: Int): List<List<String>> {
        val segments = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var currentLength = 0

        for (p in paragraphs) {
            if (current.isNotEmpty() && currentLength + p.length > maxLength) {
                segments.add(current)
                current = mutableListOf()
                currentLength = 0
            }
            current.add(p)
            currentLength += p.length
        }
        if (current.isNotEmpty()) {
            segments.add(current)
        }
        return segments
    }

    private suspend fun translateSegment(
        seg: List<String>,
        glossary: Map<String, String>,
        prevSegResults: List<List<String>>,
    ): List<String> {
        val concatedSeg = seg.joinToString("\n")
        val prevSegCount = -ceil(500.0 / 500.0).toInt() // = -1
        val concatedPrevSeg = if (prevSegCount == 0) "" else {
            prevSegResults.takeLast(-prevSegCount).flatten().joinToString("\n")
        }

        // 正常翻譯，最多重試 2 次
        for (retry in 1..2) {
            val result = createChatCompletions(
                text = concatedSeg,
                glossary = glossary,
                prevText = concatedPrevSeg,
                hasDegradation = retry > 1,
            )
            val splitText = result.text.replace("<|im_end|>", "").split("\n")

            val linesNotMatched = seg.size != splitText.size
            if (!result.hasDegradation && !linesNotMatched) {
                logger.debug("Segment translated successfully on attempt $retry")
                return splitText
            }
            logger.debug("Segment attempt $retry: degradation=${result.hasDegradation}, linesNotMatched=$linesNotMatched")
        }

        // 逐行翻譯
        logger.debug("Falling back to line-by-line translation")
        var degradationLineCount = 0
        val resultPerLine = mutableListOf<String>()
        for (line in seg) {
            val result = createChatCompletions(
                text = line,
                glossary = glossary,
                prevText = (listOf(concatedPrevSeg) + resultPerLine).joinToString("\n"),
                hasDegradation = true,
            )
            if (result.hasDegradation) {
                degradationLineCount++
                logger.warn("Line degradation count: $degradationLineCount")
                if (degradationLineCount >= 2) {
                    throw RuntimeException("单个分段有2行退化，Sakura翻译器可能存在异常")
                }
                resultPerLine.add(line) // 保留原文
            } else {
                resultPerLine.add(result.text.replace("<|im_end|>", ""))
            }
        }
        return resultPerLine
    }

    fun close() {
        httpClient.close()
    }
}
