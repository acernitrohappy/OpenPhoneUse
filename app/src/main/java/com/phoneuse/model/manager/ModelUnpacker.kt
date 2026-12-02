package com.phoneuse.model.manager

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Unpacks a verified model archive (`.tar.bz2`, GOLOS K12) into its folder, as voice/LocalVoiceModels reads it:
 *
 * - The archive's SHA-256 is checked first ([CatalogModel.sha256]); a different one deletes it and writes nothing.
 * - Every entry's path is checked before anything is taken from it: an absolute path, a drive letter, a `..` step,
 *   a backslash, a link or a special file refuses the whole archive. Only regular files named in
 *   [ArchiveContents.files] / [ArchiveContents.optional], directly in the archive's top folder, are written, under
 *   their own name and never more than [ArchiveContents.unpackedBytes] together.
 * - The files go into a hidden folder beside the target first. Only when every needed file is there and not empty
 *   does that folder replace the target as a whole, so a half-unpacked model never looks ready. On any refusal the
 *   hidden folder is removed: nothing is left behind.
 * - A refused or unpacked archive is deleted; one that could not be read for another reason (disk) is kept so
 *   the next try does not download it again.
 *
 * Pure java.io plus Apache Commons Compress (Apache-2.0), so it is tested on the JVM.
 */
object ModelUnpacker {
    /** Free space kept beside the unpacked files. */
    const val SPARE_BYTES = 50L shl 20

    /**
     * Checks [archive] against [sha256] and unpacks [contents] into [target]. Throws [ModelDownloader.Failure]
     * (checksum, no space, bad archive) or an IOException.
     */
    fun unpack(
        archive: File,
        sha256: String,
        contents: ArchiveContents,
        target: File,
        freeSpace: (File) -> Long = { it.usableSpace },
    ) {
        val actual = sha256Of(archive)
        if (actual != sha256) {
            archive.delete()
            throw ModelDownloader.Failure.ChecksumMismatch(sha256, actual)
        }
        val parent = target.absoluteFile.parentFile ?: throw IOException("No folder for ${target.name}")
        parent.mkdirs()
        val needed = contents.unpackedBytes + SPARE_BYTES
        val free = freeSpace(parent)
        if (free < needed) throw ModelDownloader.Failure.NotEnoughSpace(needed, free)

        val work = File(parent, ".${target.name}.unpacking")
        work.deleteRecursively()
        if (!work.mkdirs()) throw IOException("The model folder could not be made")
        try {
            archive.inputStream().use { extract(it, contents, work) }
            if (!unpacked(work, contents)) {
                val missing = contents.files.filterNot { usable(File(work, it)) }
                throw ModelDownloader.Failure.BadArchive("missing ${missing.joinToString()}")
            }
            replace(target, work)
        } catch (e: ModelDownloader.Failure.BadArchive) {
            work.deleteRecursively()
            archive.delete()
            throw e
        } catch (e: Throwable) {
            work.deleteRecursively()
            throw e
        }
        archive.delete()
    }

    /** Every file [contents] needs is in [dir] and not empty (an unpacked model, as voice/LocalVoiceModels checks). */
    fun unpacked(dir: File, contents: ArchiveContents): Boolean = contents.files.all { usable(File(dir, it)) }

    private fun usable(f: File) = f.isFile && f.length() > 0

    /** Writes the wanted files of the tar.bz2 [input] into [work]; refuses the archive on any unsafe entry. */
    private fun extract(input: InputStream, contents: ArchiveContents, work: File) {
        val wanted = (contents.files + contents.optional).toSet()
        val root = work.canonicalFile
        var written = 0L
        val taken = mutableSetOf<String>()
        val tar = try {
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(input, BUFFER)))
        } catch (e: IOException) {
            throw ModelDownloader.Failure.BadArchive("not a tar.bz2 archive")
        }
        try {
            while (true) {
                val entry = try {
                    tar.nextEntry
                } catch (e: IOException) {
                    throw ModelDownloader.Failure.BadArchive("damaged: ${e.message}")
                } ?: break
                val parts = safePath(entry.name) ?: throw ModelDownloader.Failure.BadArchive("unsafe path ${entry.name}")
                if (entry.isSymbolicLink || entry.isLink) throw ModelDownloader.Failure.BadArchive("link ${entry.name}")
                if (entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO) {
                    throw ModelDownloader.Failure.BadArchive("special file ${entry.name}")
                }
                if (entry.isDirectory) continue
                if (!entry.isFile) throw ModelDownloader.Failure.BadArchive("special file ${entry.name}")
                // The model's files sit in the archive's top folder ("<name>/tokens.txt"); test_wavs/ and the like
                // are deeper and skipped. An archive without a top folder works too.
                val name = when (parts.size) {
                    1 -> parts[0]
                    2 -> parts[1]
                    else -> continue
                }
                if (name !in wanted || name in taken) continue
                val out = File(root, name)
                if (out.canonicalFile.parentFile != root) throw ModelDownloader.Failure.BadArchive("unsafe path ${entry.name}")
                written += copy(tar, out, contents.unpackedBytes - written)
                taken += name
            }
        } finally {
            tar.close()
        }
    }

    /** Copies the current entry to [out]; more than [limit] bytes refuses the archive. */
    private fun copy(input: InputStream, out: File, limit: Long): Long {
        var n = 0L
        out.outputStream().use { o ->
            val buf = ByteArray(BUFFER)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw IOException("Unpacking stopped")
                val r = input.read(buf)
                if (r < 0) break
                n += r
                if (n > limit) throw ModelDownloader.Failure.BadArchive("larger than expected")
                o.write(buf, 0, r)
            }
        }
        return n
    }

    /**
     * The path components of a tar entry name, or null when the name could leave the folder it is unpacked in:
     * absolute (`/x`, `\x`, `C:x`), a `..` step, a backslash or a NUL. Empty and `.` steps are dropped.
     */
    fun safePath(name: String): List<String>? {
        if (name.isEmpty() || '\u0000' in name || '\\' in name) return null
        if (name.startsWith("/") || DRIVE.containsMatchIn(name)) return null
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts
    }

    /** Puts [work] in place of [target]; the old folder is removed only once the new one is there. */
    private fun replace(target: File, work: File) {
        val old = File(target.absoluteFile.parentFile, ".${target.name}.old")
        old.deleteRecursively()
        if (target.exists() && !target.renameTo(old)) throw IOException("The old model could not be replaced")
        if (!work.renameTo(target)) {
            old.renameTo(target)
            throw IOException("The model folder could not be saved")
        }
        old.deleteRecursively()
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw IOException("Check stopped")
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private const val BUFFER = 256 * 1024
    private val DRIVE = Regex("^[A-Za-z]:")
}
