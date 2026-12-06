package com.voiceguard.ai.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

sealed class TranscriptionResult {
    data class Success(val text: String) : TranscriptionResult()
    data class Error(val message: String) : TranscriptionResult()
}

class OpenAiTranscriptionClient {

    suspend fun transcribeWav(
        wavFile: File,
        apiKey: String,
        model: String = "gpt-transcribe",
        language: String = ""
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext TranscriptionResult.Error("No OpenAI API key configured in Settings.")
        }
        if (!wavFile.exists() || wavFile.length() <= 44L) {
            return@withContext TranscriptionResult.Error("Audio file is missing or empty.")
        }
        if (wavFile.length() > MAX_UPLOAD_BYTES) {
            return@withContext TranscriptionResult.Error("Recording exceeds OpenAI 25 MB upload limit.")
        }

        val boundary = "----VoiceGuardBoundary${UUID.randomUUID().toString().replace("-", "")}"
        var conn: HttpURLConnection? = null
        try {
            val url = URL("https://api.openai.com/v1/audio/transcriptions")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                doInput = true
                useCaches = false
                connectTimeout = 20_000
                readTimeout = 90_000
                setChunkedStreamingMode(16 * 1024)
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }

            BufferedOutputStream(conn.outputStream, 16 * 1024).use { out ->
                fun writeTextPart(name: String, value: String) {
                    val header = "--$boundary\r\n" +
                        "Content-Disposition: form-data; name=\"$name\"\r\n\r\n" +
                        "$value\r\n"
                    out.write(header.toByteArray(Charsets.UTF_8))
                }

                writeTextPart("model", model.ifBlank { "gpt-transcribe" })
                if (language.isNotBlank()) {
                    writeTextPart("language", language.trim())
                }

                val fileHeader = "--$boundary\r\n" +
                    "Content-Disposition: form-data; name=\"file\"; filename=\"${wavFile.name}\"\r\n" +
                    "Content-Type: audio/wav\r\n\r\n"
                out.write(fileHeader.toByteArray(Charsets.UTF_8))

                FileInputStream(wavFile).use { fis ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = fis.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
                out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }

            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code in 200..299) {
                val text = JsonResponseParser.extractStringField(body, "text")?.trim()
                if (!text.isNullOrEmpty()) {
                    TranscriptionResult.Success(text)
                } else {
                    TranscriptionResult.Error("Transcription returned empty text.")
                }
            } else {
                val apiErr = JsonResponseParser.extractStringField(body, "message")
                val readable = when (code) {
                    401 -> "Invalid or revoked API key (HTTP 401)."
                    429 -> "Rate limit or quota exceeded (HTTP 429)."
                    else -> apiErr ?: "OpenAI API error (HTTP $code)."
                }
                TranscriptionResult.Error(readable)
            }
        } catch (e: Exception) {
            TranscriptionResult.Error("Network error: ${e.message ?: "Unable to reach OpenAI"}")
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        private const val MAX_UPLOAD_BYTES = 25L * 1024L * 1024L
    }
}
