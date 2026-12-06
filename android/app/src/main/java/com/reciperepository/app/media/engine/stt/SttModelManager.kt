package com.reciperepository.app.media.engine.stt

import com.reciperepository.app.media.engine.await
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

/** Progress of one speech-model installation. */
data class SttInstallProgress(
    val model: SttModel,
    val phase: SttInstallPhase,
    val downloadedBytes: Long,
    val totalBytes: Long,
)

enum class SttInstallPhase { Downloading, Extracting, Done }

/**
 * Downloads and installs the sherpa-onnx speech models under
 * `filesDir/stt/<model>/`. The Silero VAD model is small and shared, so it is
 * installed alongside the first recogniser and kept when a recogniser is
 * deleted. Installs are serialised; a cancelled install leaves the previous
 * copy untouched.
 */
class SttModelManager(
    filesDir: File,
    private val client: OkHttpClient = defaultClient(),
) {
    private val root = File(filesDir, "stt")
    private val installLock = Mutex()

    val models: List<SttModel> get() = SttModel.entries

    val vadFile: File get() = File(File(root, "silero-vad"), "silero_vad.onnx")

    fun modelDir(model: SttModel): File = File(root, model.id)

    fun isInstalled(model: SttModel): Boolean = model.files.all { name ->
        File(modelDir(model), name).let { it.isFile && it.length() > 0 }
    }

    fun installedBytes(model: SttModel): Long =
        if (isInstalled(model)) directorySize(modelDir(model)) else 0L

    fun totalBytesUsed(): Long = directorySize(root)

    suspend fun delete(model: SttModel) {
        installLock.withLock {
            modelDir(model).deleteRecursively()
            File(root, "${model.id}.tar.bz2.part").delete()
            File(root, "${model.id}.tmp").deleteRecursively()
        }
    }

    fun install(model: SttModel): Flow<SttInstallProgress> = flow {
        installLock.withLock {
            root.mkdirs()
            ensureVad { downloaded ->
                emit(
                    SttInstallProgress(
                        model = model,
                        phase = SttInstallPhase.Downloading,
                        downloadedBytes = downloaded,
                        totalBytes = VAD_BYTES,
                    ),
                )
            }
            val archive = File(root, "${model.id}.tar.bz2.part")
            val temporary = File(root, "${model.id}.tmp")
            try {
                download(model.archiveUrl, model.downloadBytes, model.archiveSha256, archive) { downloaded ->
                    emit(
                        SttInstallProgress(
                            model = model,
                            phase = SttInstallPhase.Downloading,
                            downloadedBytes = downloaded,
                            totalBytes = model.downloadBytes,
                        ),
                    )
                }
                emit(
                    SttInstallProgress(
                        model = model,
                        phase = SttInstallPhase.Extracting,
                        downloadedBytes = model.downloadBytes,
                        totalBytes = model.downloadBytes,
                    ),
                )
                temporary.deleteRecursively()
                temporary.mkdirs()
                ModelArchive.extract(archive, temporary) { name ->
                    name.substringAfterLast('/') in model.files
                }
                val missing = model.files.filter { File(temporary, it).length() <= 0 }
                if (missing.isNotEmpty()) {
                    throw IOException("The model download was incomplete.")
                }
                modelDir(model).deleteRecursively()
                Files.move(
                    temporary.toPath(),
                    modelDir(model).toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                )
                emit(
                    SttInstallProgress(
                        model = model,
                        phase = SttInstallPhase.Done,
                        downloadedBytes = model.downloadBytes,
                        totalBytes = model.downloadBytes,
                    ),
                )
            } finally {
                archive.delete()
                temporary.deleteRecursively()
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun ensureVad(onProgress: suspend (Long) -> Unit) {
        val target = vadFile
        if (target.isFile && target.length() == VAD_BYTES && sha256(target) == VAD_SHA256) return
        val part = File(target.parentFile, "${target.name}.part")
        try {
            download(VAD_URL, VAD_BYTES, VAD_SHA256, part, onProgress)
            target.delete()
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            part.delete()
        }
    }

    private suspend fun download(
        url: String,
        expectedBytes: Long,
        expectedSha256: String,
        target: File,
        onProgress: suspend (Long) -> Unit,
    ) {
        target.parentFile?.mkdirs()
        val request = Request.Builder()
            .url(url)
            // The archives are already compressed; transparent gzip would
            // change the byte count the size and digest checks rely on.
            .header("Accept-Encoding", "identity")
            .build()
        val response = client.newCall(request).await()
        response.use {
            if (!it.isSuccessful) throw IOException("The model download failed (HTTP ${it.code}).")
            val body = it.body
            val length = body.contentLength()
            if (length >= 0 && length != expectedBytes) {
                throw IOException("The model download has the wrong size.")
            }
            onProgress(0)
            val digest = MessageDigest.getInstance("SHA-256")
            FileOutputStream(target).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        total += read
                        if (total - lastReport >= PROGRESS_STEP || total == expectedBytes) {
                            onProgress(total)
                            lastReport = total
                        }
                    }
                }
            }
            if (fileSize(target) != expectedBytes) {
                target.delete()
                throw IOException("The model download was incomplete.")
            }
            if (digest.digest().toHex() != expectedSha256) {
                target.delete()
                throw IOException("The model download was corrupted.")
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }

    private fun fileSize(file: File): Long = if (file.isFile) file.length() else 0L

    private fun directorySize(dir: File): Long =
        dir.listFiles()?.sumOf { if (it.isDirectory) directorySize(it) else it.length() } ?: 0L

    private companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        const val VAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
        const val VAD_BYTES = 643_854L
        // From the same release's checksum.txt asset as the model archives.
        const val VAD_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
        const val PROGRESS_STEP = 1024L * 1024
    }
}
