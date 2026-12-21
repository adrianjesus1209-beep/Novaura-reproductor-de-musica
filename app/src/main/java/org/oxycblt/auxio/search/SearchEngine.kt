/*
 * Copyright (c) 2023 Auxio Project
 * SearchEngine.kt is part of Auxio.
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
 
package org.oxycblt.auxio.search

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Normalizer
import javax.inject.Inject
import org.oxycblt.auxio.music.resolve
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * Implements the fuzzy-ish searching algorithm used in the search view.
 *
 * @author Alexander Capehart
 */
interface SearchEngine {
    /**
     * Begin a search.
     *
     * @param items The items to search over.
     * @param query The query to search for.
     * @return A list of items filtered by the given query.
     */
    suspend fun search(items: Items, query: String): Items

    /**
     * Input/output data to use with [SearchEngine].
     *
     * @param songs A list of [Song]s, null if empty.
     * @param albums A list of [Album]s, null if empty.
     * @param artists A list of [Artist]s, null if empty.
     * @param genres A list of [Genre]s, null if empty.
     * @param playlists A list of [Playlist], null if empty.
     */
    data class Items(
        val songs: Collection<Song>? = null,
        val albums: Collection<Album>? = null,
        val artists: Collection<Artist>? = null,
        val genres: Collection<Genre>? = null,
        val playlists: Collection<Playlist>? = null,
    )
}

class SearchEngineImpl
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val searchIndex: SearchIndex,
) : SearchEngine {
    override suspend fun search(items: SearchEngine.Items, query: String): SearchEngine.Items {
        L.d("Launching search for $query")

        if (searchIndex.matchesItems(items)) {
            return SearchEngine.Items(
                songs = items.songs?.let { searchIndex.searchSongs(query, it).ifEmpty { null } },
                albums = items.albums?.let { searchIndex.searchAlbums(query, it).ifEmpty { null } },
                artists =
                    items.artists?.let { searchIndex.searchArtists(query, it).ifEmpty { null } },
                genres = items.genres?.let { searchIndex.searchGenres(query, it).ifEmpty { null } },
                playlists =
                    items.playlists?.let {
                        searchIndex.searchPlaylists(query, it).ifEmpty { null }
                    },
            )
        }

        val cleanQuery = SearchIndex.normalizeString(query)
        return SearchEngine.Items(
            songs =
                items.songs?.searchListImpl(query, cleanQuery) { q, cleanQ, song ->
                    song.path.name?.contains(q, ignoreCase = true) == true ||
                        (cleanQ.isNotEmpty() &&
                            song.path.name?.let {
                                SearchIndex.normalizeString(it).contains(cleanQ)
                            } == true) ||
                        song.artists.any { artist ->
                            val artistName = artist.name.resolve(context)
                            artistName.contains(q, ignoreCase = true) ||
                                (cleanQ.isNotEmpty() &&
                                    SearchIndex.normalizeString(artistName).contains(cleanQ))
                        } ||
                        run {
                            val albumName = song.album.name.resolve(context)
                            albumName.contains(q, ignoreCase = true) ||
                                (cleanQ.isNotEmpty() &&
                                    SearchIndex.normalizeString(albumName).contains(cleanQ))
                        }
                },
            albums =
                items.albums?.searchListImpl(query, cleanQuery) { q, cleanQ, album ->
                    album.artists.any { artist ->
                        val artistName = artist.name.resolve(context)
                        artistName.contains(q, ignoreCase = true) ||
                            (cleanQ.isNotEmpty() &&
                                SearchIndex.normalizeString(artistName).contains(cleanQ))
                    }
                },
            artists = items.artists?.searchListImpl(query, cleanQuery),
            genres = items.genres?.searchListImpl(query, cleanQuery),
            playlists = items.playlists?.searchListImpl(query, cleanQuery),
        )
    }

    /**
     * Search a given [Music] list.
     *
     * @param query The query to search for. The routine will compare this query to the names of
     *   each object in the list and
     * @param fallback Additional comparison code to run if the item does not match the query
     *   initially. This can be used to compare against additional attributes to improve search
     *   result quality.
     */
    private inline fun <T : Music> Collection<T>.searchListImpl(
        query: String,
        cleanQuery: String,
        fallback: (String, String, T) -> Boolean = { _, _, _ -> false },
    ) =
        filter {
                // See if the plain resolved name matches the query. This works for most
                // situations.
                val name = it.name

                val resolvedName = name.resolve(context)
                if (resolvedName.contains(query, ignoreCase = true)) {
                    return@filter true
                }

                // See if the sort name matches. This can sometimes be helpful as certain
                // libraries
                // will tag sort names to have a alphabetized version of the title.
                if (name is Name.Known) {
                    val sortName = name.sort
                    if (
                        sortName != null &&
                            (sortName.contains(query, ignoreCase = true) ||
                                (cleanQuery.isNotEmpty() &&
                                    SearchIndex.normalizeString(sortName).contains(cleanQuery)))
                    ) {
                        return@filter true
                    }
                }

                // As a last-ditch effort, see if the normalized name matches. This will replace
                // any non-alphabetical characters with their alphabetical representations,
                // which
                // could make it match the query.
                val normalizedName =
                    NORMALIZE_POST_PROCESSING_REGEX.replace(
                        Normalizer.normalize(resolvedName, Normalizer.Form.NFKD),
                        "",
                    )
                if (
                    normalizedName.contains(query, ignoreCase = true) ||
                        (cleanQuery.isNotEmpty() &&
                            normalizedName.contains(cleanQuery, ignoreCase = true))
                ) {
                    return@filter true
                }

                fallback(query, cleanQuery, it)
            }
            .ifEmpty { null }

    private companion object {
        /**
         * Converts the output of [Normalizer] to remove any junk characters added by it's
         * replacements, alongside punctuation.
         */
        val NORMALIZE_POST_PROCESSING_REGEX by lazy {
            Regex("(\\p{InCombiningDiacriticalMarks}+)|(\\p{Punct})")
        }
    }
}
