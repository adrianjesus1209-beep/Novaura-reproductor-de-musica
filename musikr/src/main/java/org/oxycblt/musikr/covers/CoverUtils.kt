/*
 * Copyright (c) 2026 Auxio Project
 * CoverUtils.kt is part of Auxio.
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
 
package org.oxycblt.musikr.covers

import java.security.MessageDigest
import java.util.Locale

object CoverUtils {
    private val SHARED_GENERIC_FOLDERS =
        setOf(
            "novaura",
            "download",
            "downloads",
            "descargas",
            "music",
            "musica",
            "música",
            "audio",
            "audios",
            "whatsapp audio",
            "whatsapp voice notes",
            "telegram",
            "telegram audio",
            "recordings",
            "grabaciones",
            "podcasts",
            "audiobooks",
            "notifications",
            "ringtones",
            "alarms",
            "media",
            "0",
            "emulated",
            "storage",
        )

    fun isSharedGenericFolder(folderName: String?): Boolean {
        val normalized = folderName?.trim()?.lowercase(Locale.ROOT) ?: return true
        if (normalized.isEmpty()) return true
        return normalized in SHARED_GENERIC_FOLDERS
    }

    fun sharedGenericFolderNames(): Set<String> = SHARED_GENERIC_FOLDERS

    fun toMd5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.trim().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun toSafeFsName(input: String): String {
        return input.replace(Regex("[\\\\/:*?\"<>|\\s]"), "_").trim('_').lowercase(Locale.ROOT)
    }
}
