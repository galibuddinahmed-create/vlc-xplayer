package com.vlcxplayer.app.data.subtitle

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Owns app-private files only. A provider or user's selected subtitle source is never modified. */
internal class SubtitleAssetStore(private val filesDir: File) {
    private val working = File(filesDir, "subtitles")
    private val downloads = File(filesDir, "subtitle_downloads")

    fun saveDownload(text: String, extension: String, persistent: Boolean, automaticKey: String? = null): File =
        synchronized(writeLock) {
            val ext = extension.removePrefix(".").lowercase(Locale.ROOT)
            require(ext in extensions)
            val bytes = text.toByteArray(Charsets.UTF_8)
            require(bytes.size <= 8 * 1024 * 1024) { "Subtitle is too large" }
            val parent = (if (persistent || automaticKey != null) downloads else working).apply {
                check(isDirectory || mkdirs()) { "Could not create subtitle storage" }
            }
            check(parent.canonicalFile.parentFile == filesDir.canonicalFile)
            val hash = digest(bytes)
            val name = when {
                automaticKey != null -> {
                    require(matchKeyPattern.matches(automaticKey))
                    "matched_$automaticKey.$ext"
                }
                persistent -> "download_$hash.$ext"
                else -> "auto_$hash.$ext"
            }
            val destination = File(parent, name)
            val existing = Files.isRegularFile(destination.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                destination.length() == bytes.size.toLong() && digest(destination.readBytes()) == hash
            if (!existing) {
                val stage = File.createTempFile("subtitle_stage_", ".partial", parent)
                try {
                    FileOutputStream(stage).use {
                        it.write(bytes)
                        if (persistent || automaticKey != null) it.fd.sync()
                    }
                    Files.move(stage.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    stage.delete()
                }
            }
            if (automaticKey != null) {
                for (otherExt in extensions) {
                    if (otherExt != ext) {
                        File(parent, "matched_$automaticKey.$otherExt").delete()
                    }
                }
            }
            destination.setLastModified(System.currentTimeMillis())
            destination
        }

    fun reuseAutomatic(key: String): File? = synchronized(writeLock) {
        if (!matchKeyPattern.matches(key)) return@synchronized null
        extensions.mapNotNull { ext ->
            exportSource(File(downloads, "matched_$key.$ext").absolutePath)
        }.maxByOrNull(File::lastModified)?.also { it.setLastModified(System.currentTimeMillis()) }
    }

    fun exportSource(path: String): File? {
        val source = File(path)
        if (!source.isAbsolute || !Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        val file = source.canonicalFile
        val parent = file.parentFile ?: return null
        return file.takeIf {
            parent in listOf(working.canonicalFile, downloads.canonicalFile) &&
                parent.parentFile == filesDir.canonicalFile &&
                it.extension.lowercase(Locale.ROOT) in extensions &&
                it.length() in 1..8L * 1024 * 1024
        }
    }

    /**
     * Run only with a successful complete snapshot of Room's saved subtitle paths. Keep recent,
     * saved, unmanaged and manually downloaded tracks even if doing so exceeds the target budget.
     */
    fun pruneUnreferencedWorkingFiles(
        savedSubtitlePaths: Collection<String>,
        now: Long = System.currentTimeMillis()
    ): Int = synchronized(writeLock) {
        val root = filesDir.canonicalFile
        val saved = savedSubtitlePaths.flatMap { path ->
            val file = File(path)
            listOfNotNull(file.absoluteFile.normalize().path, runCatching { file.canonicalPath }.getOrNull())
        }.toHashSet()
        val candidates = listOf(working, downloads).flatMap { dir ->
            if (!dir.isDirectory || dir.canonicalFile.parentFile != root) emptyList()
            else dir.listFiles()?.filter {
                Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    (generated.matches(it.name) || automatic.matches(it.name) || stageName.matches(it.name))
            }.orEmpty()
        }
        val protectedSince = now - TimeUnit.DAYS.toMillis(30)
        val expiresBefore = now - TimeUnit.DAYS.toMillis(90)
        var bytes = candidates.sumOf(File::length)
        var removed = 0
        for (file in candidates.sortedBy(File::lastModified)) {
            val lastUse = file.lastModified()
            if (lastUse <= 0 || lastUse >= protectedSince || (lastUse >= expiresBefore && bytes <= WORKING_BUDGET)) continue
            if (file.absoluteFile.normalize().path in saved || file.canonicalPath in saved) continue
            val size = file.length()
            if (file.delete()) {
                removed++
                bytes -= size
            }
        }
        removed
    }

    companion object {
        private const val WORKING_BUDGET = 64L * 1024 * 1024
        private val writeLock = Any()
        private val extensions = setOf("srt", "ass", "ssa", "vtt", "sbv", "sub", "ttml", "dfxp")
        private val matchKeyPattern = Regex("[0-9a-f]{64}")
        fun automaticMatchKey(hash: String, language: String): String =
            digest("$hash:$language".toByteArray(Charsets.UTF_8))

        private val generated = Regex("""(?:local|online|synced|shift)_\d+\.(?:srt|ass|ssa|vtt|sbv|sub|ttml|dfxp)""")
        private val automatic = Regex("""auto_[0-9a-f]{64}\.(?:srt|ass|ssa|vtt|sbv|sub|ttml|dfxp)""")
        private val stageName = Regex("""subtitle_stage_\d+\.partial""")

        private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }
}
