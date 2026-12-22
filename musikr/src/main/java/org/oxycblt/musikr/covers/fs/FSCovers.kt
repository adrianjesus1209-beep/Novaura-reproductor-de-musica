/*
 * Copyright (c) 2025 Auxio Project
 * FSCovers.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.musikr.covers.fs

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverResult
import org.oxycblt.musikr.covers.CoverUtils
import org.oxycblt.musikr.covers.Covers
import org.oxycblt.musikr.covers.FDCover
import org.oxycblt.musikr.covers.MutableCovers
import org.oxycblt.musikr.fs.File
import org.oxycblt.musikr.metadata.Metadata

private const val PREFIX = "mcf:"

/**
 * A [Covers] implementation that obtains cover art from the filesystem, such as cover.jpg.
 *
 * Cover.jpg is pretty widely used in music libraries to save space, so it's good to use this.
 *
 * This implementation does not search the directory tree given that it cannot access it. Rather, it
 * assumes the provided id ius one yielded by [MutableFSCovers].
 *
 * See [MutableFSCovers] for the mutable variant.
 *
 * @param context The [Context] to use to access the filesystem and check for ID validity.
 */
class FSCovers(private val context: Context) : Covers<FDCover> {
    private val verifiedUris = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    override suspend fun obtain(id: String): CoverResult<FDCover> {
        if (!id.startsWith(PREFIX)) {
            return CoverResult.Miss()
        }

        val rawPayload = id.substring(PREFIX.length)
        val rawUri = rawPayload.substringBefore('#')
        val uri = rawUri.toUri()

        // Check if the cover file still actually exists and is not a poisoned shared-folder cover.
        val cachedExists = verifiedUris[id]
        val resolvedFile =
            if (uri.scheme == "file") {
                withContext(Dispatchers.IO) {
                    try {
                        resolveAllowedFile(context, uri)
                    } catch (_: Exception) {
                        null
                    }
                }
            } else {
                null
            }
        val exists =
            if (cachedExists != null) {
                cachedExists
            } else {
                val res =
                    withContext(Dispatchers.IO) {
                        try {
                            if (uri.scheme == "file") {
                                val file = resolvedFile ?: return@withContext false
                                if (!file.isFile || file.length() <= 0) {
                                    return@withContext false
                                }
                                if (isPoisonedSharedFolderCoverFile(context, file)) {
                                    return@withContext false
                                }
                                true
                            } else {
                                context.contentResolver.openFileDescriptor(uri, "r")?.also {
                                    it.close()
                                } != null
                            }
                        } catch (e: Exception) {
                            false
                        }
                    }
                verifiedUris[id] = res
                res
            }
        return if (exists) {
            val stamp = resolvedFile?.let { "${it.lastModified()}_${it.length()}" }
            CoverResult.Hit(FolderCoverImpl(context, uri, stamp))
        } else {
            CoverResult.Miss()
        }
    }
}

/**
 * A [MutableCovers] implementation that obtains cover art from the filesystem, such as cover.jpg.
 *
 * Cover.jpg is pretty widely used in music libraries to save space, so it's good to use this.
 *
 * This implementation will search the parent directory for the best cover art. "Best" being defined
 * as having cover-art-ish names and having a good format like png/jpg/webp.
 *
 * See [FSCovers] for the immutable variant.
 *
 * @param context The [Context] to use to access the filesystem and check for ID validity.
 */
class MutableFSCovers(private val context: Context) : MutableCovers<FDCover> {
    private val inner = FSCovers(context)

    override suspend fun obtain(id: String): CoverResult<FDCover> = inner.obtain(id)

    override suspend fun create(file: File, metadata: Metadata): CoverResult<FDCover> {
        val fileNameWithoutExt = file.path.name?.substringBeforeLast('.')
        val folderName = file.path.directory.name
        val isSharedFolder = CoverUtils.isSharedGenericFolder(folderName)

        // 1. SAF mode: Parent directory traversal if available
        val parent = file.parent?.await()
        if (parent != null) {
            if (fileNameWithoutExt != null) {
                val exactMatch =
                    parent.children.firstOrNull { child ->
                        child.mimeType.startsWith("image/", ignoreCase = true) &&
                            child.path.name
                                ?.substringBeforeLast('.')
                                ?.equals(fileNameWithoutExt, ignoreCase = true) == true
                    }
                if (exactMatch != null) {
                    return CoverResult.Hit(FolderCoverImpl(context, exactMatch.uri, null))
                }
            }
            if (!isSharedFolder && !CoverUtils.isSharedGenericFolder(parent.path.name)) {
                val bestCover =
                    parent.children.map { it to coverArtScore(it) }.maxByOrNull { it.second }
                if (bestCover != null && bestCover.second > 0) {
                    return CoverResult.Hit(FolderCoverImpl(context, bestCover.first.uri, null))
                }
            }
        }

        // 2. Downloaded covers directory check (for songs downloaded inside Novaura)
        val downloadCoversDir = java.io.File(context.filesDir, "download_covers")
        if (downloadCoversDir.exists()) {
            val candidates = mutableListOf<String>()
            if (fileNameWithoutExt != null) {
                candidates.add("file_${CoverUtils.toMd5(fileNameWithoutExt)}.jpg")
                candidates.add("file_${CoverUtils.toSafeFsName(fileNameWithoutExt)}.jpg")
                candidates.add("${CoverUtils.toSafeFsName(fileNameWithoutExt)}.jpg")
            }
            if (folderName != null && !isSharedFolder) {
                candidates.add("folder_${CoverUtils.toMd5(folderName)}.jpg")
                candidates.add("folder_${CoverUtils.toSafeFsName(folderName)}.jpg")
                candidates.add("${CoverUtils.toSafeFsName(folderName)}.jpg")
            }
            for (candidate in candidates) {
                val coverFile = java.io.File(downloadCoversDir, candidate)
                if (coverFile.exists() && coverFile.length() > 0) {
                    val stamp = "${coverFile.lastModified()}_${coverFile.length()}"
                    return CoverResult.Hit(FolderCoverImpl(context, Uri.fromFile(coverFile), stamp))
                }
            }
        }

        // 3. MediaStore mode: Check external filesystem directory for sibling cover image
        val volumeStr = file.path.volume.components?.unixString
        val dirStr = file.path.directory.components.unixString
        if (volumeStr != null && dirStr.isNotEmpty()) {
            val fullDirPath = "/$volumeStr/$dirStr"
            val dirFile = java.io.File(fullDirPath)
            if (dirFile.exists() && dirFile.isDirectory) {
                if (fileNameWithoutExt != null) {
                    for (ext in preferredExtensions) {
                        val exactSibling = java.io.File(dirFile, "$fileNameWithoutExt.$ext")
                        if (exactSibling.exists() && exactSibling.length() > 0) {
                            val stamp = "${exactSibling.lastModified()}_${exactSibling.length()}"
                            return CoverResult.Hit(
                                FolderCoverImpl(context, Uri.fromFile(exactSibling), stamp)
                            )
                        }
                    }
                }
                if (!isSharedFolder && !CoverUtils.isSharedGenericFolder(dirFile.name)) {
                    val candidateNames =
                        listOf(
                            "cover.jpg",
                            "cover.png",
                            "folder.jpg",
                            "folder.png",
                            "artwork.jpg",
                            "front.jpg",
                        )
                    for (name in candidateNames) {
                        val candidateFile = java.io.File(dirFile, name)
                        if (candidateFile.exists() && candidateFile.length() > 0) {
                            val stamp = "${candidateFile.lastModified()}_${candidateFile.length()}"
                            return CoverResult.Hit(
                                FolderCoverImpl(context, Uri.fromFile(candidateFile), stamp)
                            )
                        }
                    }
                }
            }
        }

        // No useful cover art was found.
        return CoverResult.Miss()
    }

    override suspend fun cleanup(excluding: Collection<Cover>) {
        // No cleanup needed for folder covers as they are external files
        // that should not be managed by the app
    }

    private suspend fun coverArtScore(file: File): Int {
        if (!file.mimeType.startsWith("image/", ignoreCase = true)) {
            // Not an image file. You lose!
            return 0
        }

        val filename = requireNotNull(file.path.name)
        val name = filename.substringBeforeLast('.')
        val extension = filename.substringAfterLast('.', "")
        val parentName = file.parent?.await()?.path?.name
        val searchNames =
            if (parentName != null) preferredCoverNames + parentName else preferredCoverNames
        // See if the name contains any of the preferred cover names. This helps weed out
        // images that are not actually cover art and are just there.,
        var score =
            searchNames
                .withIndex()
                .filter { name.contains(it.value, ignoreCase = true) }
                .sumOf { it.index + 1 }
        // Multiply the score for preferred formats & extensions. Weirder formats are harder for
        // android to decode, but not the end of the world.
        score *= preferredFormats.indexOfFirst { file.mimeType.equals(it, ignoreCase = true) } + 2
        score *= preferredExtensions.indexOfFirst { extension.equals(it, ignoreCase = true) } + 2
        return score
    }

    private companion object {
        private val preferredCoverNames = listOf("front", "art", "album", "folder", "cover")

        private val preferredFormats = listOf("image/webp", "image/jpg", "image/jpeg", "image/png")

        private val preferredExtensions = listOf("webp", "jpg", "jpeg", "png")
    }
}

private class FolderCoverImpl(
    private val context: Context,
    private val uri: Uri,
    versionStamp: String? = null,
) : FDCover {
    override val id =
        if (versionStamp != null) {
            "$PREFIX$uri#v=$versionStamp"
        } else {
            PREFIX + uri.toString()
        }

    // Implies that client will manage freeing the resources themselves.

    @SuppressLint("Recycle")
    override suspend fun open(): InputStream? =
        withContext(Dispatchers.IO) {
            if (uri.scheme == "file") {
                try {
                    val file = resolveAllowedFile(context, uri) ?: return@withContext null
                    java.io.FileInputStream(file)
                } catch (e: Exception) {
                    null
                }
            } else {
                context.contentResolver.openInputStream(uri)
            }
        }

    @SuppressLint("Recycle")
    override suspend fun fd(): ParcelFileDescriptor? =
        withContext(Dispatchers.IO) {
            if (uri.scheme == "file") {
                try {
                    val file = resolveAllowedFile(context, uri) ?: return@withContext null
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                } catch (e: Exception) {
                    null
                }
            } else {
                context.contentResolver.openFileDescriptor(uri, "r")
            }
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FolderCoverImpl) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()
}

private val allowedImageExtensions = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
private val genericFolderCoverNames =
    setOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "artwork.jpg", "front.jpg")

internal fun isPoisonedSharedFolderCoverFile(context: Context, file: java.io.File): Boolean {
    val downloadCoversDir = java.io.File(context.filesDir, "download_covers").canonicalFile
    val canonical = file.canonicalFile
    if (canonical.path.startsWith(downloadCoversDir.path + java.io.File.separator)) {
        val fileName = canonical.name.lowercase()
        for (genericFolder in CoverUtils.sharedGenericFolderNames()) {
            val md5Key = "folder_${CoverUtils.toMd5(genericFolder)}.jpg"
            val safeFolderKey = "folder_${CoverUtils.toSafeFsName(genericFolder)}.jpg"
            val bareKey = "${CoverUtils.toSafeFsName(genericFolder)}.jpg"
            if (fileName == md5Key || fileName == safeFolderKey || fileName == bareKey) {
                return true
            }
        }
        return false
    }
    val lowerName = canonical.name.lowercase()
    return lowerName in genericFolderCoverNames &&
        CoverUtils.isSharedGenericFolder(canonical.parentFile?.name)
}

private fun resolveAllowedFile(context: Context, uri: Uri): java.io.File? {
    val path = uri.path ?: return null
    val candidate = java.io.File(path).canonicalFile
    val ext = candidate.extension.lowercase()
    if (ext !in allowedImageExtensions) {
        return null
    }
    val dataDir = context.applicationInfo?.dataDir?.let { java.io.File(it).canonicalFile }
    if (dataDir != null && candidate.path.startsWith(dataDir.path + java.io.File.separator)) {
        val downloadCoversDir = java.io.File(context.filesDir, "download_covers").canonicalFile
        if (!candidate.path.startsWith(downloadCoversDir.path + java.io.File.separator)) {
            return null
        }
    }
    return candidate
}
