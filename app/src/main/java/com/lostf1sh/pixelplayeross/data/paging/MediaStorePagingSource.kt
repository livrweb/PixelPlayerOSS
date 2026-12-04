package com.lostf1sh.pixelplayeross.data.paging

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.utils.AlbumArtUtils
import com.lostf1sh.pixelplayeross.utils.normalizeMetadataText
import com.lostf1sh.pixelplayeross.utils.normalizeMetadataTextOrEmpty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.math.min

/**
 * PagingSource that loads songs from MediaStore based on a pre-filtered list of IDs.
 * This ensures complex directory filtering is applied correctly before paging.
 */
class MediaStorePagingSource internal constructor(
    private val filteredIds: List<Long>,
    private val fetchSongs: (List<Long>) -> List<Song>
) : PagingSource<Int, Song>() {

    constructor(
        context: Context,
        filteredIds: List<Long>,
        songIdToGenreMap: Map<Long, String>
    ) : this(
        filteredIds = filteredIds,
        fetchSongs = { ids -> fetchSongDetails(context, ids, songIdToGenreMap) }
    )

    private companion object {
        const val TAG = "MediaStorePagingSource"
        const val MEDIA_STORE_QUERY_CHUNK_SIZE = 500

        fun fetchSongDetails(
            context: Context,
            ids: List<Long>,
            songIdToGenreMap: Map<Long, String>
        ): List<Song> {
            val songs = mutableListOf<Song>()
            if (ids.isEmpty()) return songs

            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ARTIST_ID,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.TRACK,
                MediaStore.Audio.Media.YEAR,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.ALBUM_ARTIST
            )

            ids.chunked(MEDIA_STORE_QUERY_CHUNK_SIZE).forEach { chunk ->
                val selection = "${MediaStore.Audio.Media._ID} IN (${chunk.joinToString(",")})"
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    null
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val artistIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST_ID)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                    val yearCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                    val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                    val dateModifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                    val albumArtistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val albumId = cursor.getLong(albumIdCol)
                        val path = cursor.getString(pathCol) ?: ""
                        val albumArtUriString = AlbumArtUtils.getAlbumArtUri(
                            appContext = context,
                            path = path,
                            songId = id,
                            forceRefresh = false
                        )

                        val song = Song(
                            id = id.toString(),
                            title = cursor.getString(titleCol).normalizeMetadataTextOrEmpty(),
                            artist = cursor.getString(artistCol).normalizeMetadataTextOrEmpty(),
                            artistId = cursor.getLong(artistIdCol),
                            artists = emptyList(),
                            album = cursor.getString(albumCol).normalizeMetadataTextOrEmpty(),
                            albumId = albumId,
                            albumArtist = if (albumArtistCol != -1) cursor.getString(albumArtistCol).normalizeMetadataText() else null,
                            path = path,
                            contentUriString = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString(),
                            albumArtUriString = albumArtUriString,
                            duration = cursor.getLong(durationCol),
                            genre = songIdToGenreMap[id],
                            lyrics = null,
                            isFavorite = false,
                            trackNumber = cursor.getInt(trackCol) % 1000,
                            year = cursor.getInt(yearCol),
                            dateAdded = cursor.getLong(dateAddedCol),
                            dateModified = cursor.getLong(dateModifiedCol),
                            mimeType = null,
                            bitrate = null,
                            sampleRate = null
                        )
                        songs.add(song)
                    }
                }
            }
            return songs
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Song>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            (anchorPosition - state.config.initialLoadSize / 2).coerceAtLeast(0)
        }
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Song> = withContext(Dispatchers.IO) {
        try {
            val total = filteredIds.size
            if (total == 0) {
                return@withContext LoadResult.Page(
                    data = emptyList(),
                    prevKey = null,
                    nextKey = null,
                    itemsBefore = 0,
                    itemsAfter = 0
                )
            }

            val loadSize = params.loadSize.coerceAtLeast(1)
            val (start, end) = when (params) {
                is LoadParams.Prepend -> {
                    val pageEnd = params.key.coerceIn(0, total)
                    val pageStart = (pageEnd - loadSize).coerceAtLeast(0)
                    pageStart to pageEnd
                }
                is LoadParams.Append -> {
                    val pageStart = params.key.coerceIn(0, total)
                    val pageEnd = min(pageStart + loadSize, total)
                    pageStart to pageEnd
                }
                is LoadParams.Refresh -> {
                    val pageStart = (params.key ?: 0).coerceIn(0, total)
                    val pageEnd = min(pageStart + loadSize, total)
                    pageStart to pageEnd
                }
            }

            if (start >= end) {
                return@withContext LoadResult.Page(
                    data = emptyList(),
                    prevKey = if (start > 0) start else null,
                    nextKey = if (end < total) end else null,
                    itemsBefore = start,
                    itemsAfter = (total - end).coerceAtLeast(0)
                )
            }

            val idsToLoad = filteredIds.subList(start, end)
            val songs = fetchSongs(idsToLoad)

            val songsMap = songs.associateBy { it.id.toLongOrNull() }
            val orderedSongs = idsToLoad.mapNotNull { songsMap[it] }

            val prevKey = if (start > 0) start else null
            val nextKey = if (end < total) end else null

            LoadResult.Page(
                data = orderedSongs,
                prevKey = prevKey,
                nextKey = nextKey,
                itemsBefore = start,
                itemsAfter = (total - end).coerceAtLeast(0)
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.tag(TAG).e(
                e,
                "Failed loading page (key=${params.key ?: 0}, loadSize=${params.loadSize}, totalIds=${filteredIds.size})"
            )
            LoadResult.Error(e)
        }
    }
}
