package com.musheer360.swiftslate.manager

import android.content.Context
import com.musheer360.swiftslate.model.OnDeviceModels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Owns the downloaded GGUF files in app-private storage. Downloads stream
 * to a `.tmp` sibling and are renamed into place only after size AND
 * SHA-256 match the pinned [OnDeviceModels.Spec] — a partial file can
 * never be mistaken for a ready model. Runs only while the user is in
 * Settings (SettingsScreen drives it); nothing here schedules background
 * work.
 */
object OnDeviceModelManager {

    enum class Status { MISSING, READY, WRONG_SIZE }

    fun dir(context: Context): File = File(context.filesDir, "models")

    fun file(context: Context, modelId: String?): File =
        OnDeviceModels.fileIn(dir(context), modelId)

    fun status(context: Context, modelId: String?): Status =
        statusOf(file(context, modelId), OnDeviceModels.spec(modelId))

    fun statusOf(file: File, spec: OnDeviceModels.Spec): Status = when {
        !file.isFile -> Status.MISSING
        file.length() == spec.sizeBytes -> Status.READY
        else -> Status.WRONG_SIZE
    }

    fun delete(context: Context, modelId: String?): Boolean {
        val target = file(context, modelId)
        val tmp = File(target.parentFile, target.name + ".tmp")
        val removedTarget = !target.exists() || target.delete()
        val removedTmp = !tmp.exists() || tmp.delete()
        return removedTarget && removedTmp
    }

    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun download(
        context: Context,
        modelId: String?,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        val spec = OnDeviceModels.spec(modelId)
        val modelsDir = dir(context)
        if (!modelsDir.exists()) modelsDir.mkdirs()
        val target = OnDeviceModels.fileIn(modelsDir, spec.id)
        val tmp = File(modelsDir, spec.fileName + ".tmp")
        tmp.delete()

        var connection: HttpURLConnection? = null
        try {
            connection = URL(spec.downloadUrl).openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            if (connection.responseCode !in 200..299) {
                return@withContext Result.failure(Exception("HTTP ${connection.responseCode}"))
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        total += read
                        onProgress((total.toFloat() / spec.sizeBytes).coerceIn(0f, 1f))
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (total != spec.sizeBytes || hash != spec.sha256Hex) {
                tmp.delete()
                return@withContext Result.failure(Exception("Download verification failed"))
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return@withContext Result.failure(Exception("Could not store model file"))
            }
            Result.success(target)
        } catch (e: CancellationException) {
            tmp.delete()
            throw e
        } catch (e: Exception) {
            tmp.delete()
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }
}
