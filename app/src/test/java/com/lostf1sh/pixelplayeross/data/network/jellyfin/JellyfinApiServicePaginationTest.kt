package com.lostf1sh.pixelplayeross.data.network.jellyfin

import android.content.Context
import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.database.FavoritesDao
import com.lostf1sh.pixelplayeross.data.database.JellyfinDao
import com.lostf1sh.pixelplayeross.data.database.MusicDao
import com.lostf1sh.pixelplayeross.data.database.SongIdUriMapping
import com.lostf1sh.pixelplayeross.data.jellyfin.JellyfinRepository
import com.lostf1sh.pixelplayeross.data.jellyfin.model.JellyfinCredentials
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.jupiter.api.Test

class JellyfinApiServicePaginationTest {

    private fun jsonResponse(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun serviceWithHandler(handler: (Request) -> Response): JellyfinApiService {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return JellyfinApiService(client).apply {
            setCredentials(
                JellyfinCredentials(
                    serverUrl = "https://jellyfin.example.com",
                    username = "listener",
                    password = "",
                    accessToken = "token",
                    userId = "user-1"
                )
            )
        }
    }

    @Test
    fun `shouldContinueJellyfinPaging respects TotalRecordCount and handles server-capped pages`() {
        // Exact multiple of requested pageSize: stop immediately, no wasted empty trailing request.
        assertThat(shouldContinueJellyfinPaging(500, 500, 500, totalRecordCount = 500)).isFalse()

        // Server capped page to 200 when 500 were requested, but TotalRecordCount says 650: keep going.
        assertThat(shouldContinueJellyfinPaging(200, 200, 500, totalRecordCount = 650)).isTrue()
        assertThat(shouldContinueJellyfinPaging(650, 50, 500, totalRecordCount = 650)).isFalse()

        // Empty page always stops even if TotalRecordCount claims more items.
        assertThat(shouldContinueJellyfinPaging(200, 0, 500, totalRecordCount = 650)).isFalse()

        // Missing TotalRecordCount falls back to pageItemCount >= requestedPageSize.
        assertThat(shouldContinueJellyfinPaging(500, 500, 500, totalRecordCount = 0)).isTrue()
        assertThat(shouldContinueJellyfinPaging(620, 120, 500, totalRecordCount = 0)).isFalse()
    }

    @Test
    fun `getFavoriteAudioIds requests deterministic sort order`() = runTest {
        var capturedRequest: Request? = null
        val service = serviceWithHandler { req ->
            capturedRequest = req
            jsonResponse(req, """{"TotalRecordCount":1,"Items":[{"Id":"fav-1"}]}""")
        }

        val result = service.getFavoriteAudioIds(startIndex = 0, limit = 500)

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow()).isEqualTo(1 to listOf("fav-1"))
        val req = requireNotNull(capturedRequest)
        assertThat(req.url.queryParameter("SortBy")).isEqualTo("SortName")
        assertThat(req.url.queryParameter("SortOrder")).isEqualTo("Ascending")
    }

    @Test
    fun `getPlaylistItems paginates across pages, advances by raw count over non-audio items, and preserves duplicate tracks`() = runTest {
        val seenStartIndices = mutableListOf<String?>()
        val service = serviceWithHandler { req ->
            val start = req.url.queryParameter("StartIndex")
            seenStartIndices.add(start)
            when (start) {
                "0" -> jsonResponse(
                    req,
                    """
                    {
                      "TotalRecordCount": 4,
                      "Items": [
                        {"Id": "song-1", "PlaylistItemId": "pi-1", "Type": "Audio", "MediaType": "Audio"},
                        {"Id": "video-1", "PlaylistItemId": "pi-2", "Type": "Video", "MediaType": "Video"}
                      ]
                    }
                    """.trimIndent()
                )
                "2" -> jsonResponse(
                    req,
                    """
                    {
                      "TotalRecordCount": 4,
                      "Items": [
                        {"Id": "song-1", "PlaylistItemId": "pi-3", "Type": "Audio", "MediaType": "Audio"},
                        {"Id": "song-2", "PlaylistItemId": "pi-4", "Type": "Audio", "MediaType": "Audio"}
                      ]
                    }
                    """.trimIndent()
                )
                else -> error("Unexpected StartIndex=$start")
            }
        }

        val result = service.getPlaylistItems("pl-1")

        assertThat(result.isSuccess).isTrue()
        assertThat(seenStartIndices).containsExactly("0", "2").inOrder()
        assertThat(result.getOrThrow().map { it.optString("Id") })
            .containsExactly("song-1", "song-1", "song-2").inOrder()
    }

    @Test
    fun `getPlaylistItems fails completely if a later page fails`() = runTest {
        val service = serviceWithHandler { req ->
            when (req.url.queryParameter("StartIndex")) {
                "0" -> jsonResponse(
                    req,
                    """{"TotalRecordCount": 4, "Items": [{"Id": "song-1", "PlaylistItemId": "pi-1", "Type": "Audio"}]}"""
                )
                else -> jsonResponse(req, """{"error":"boom"}""", code = 500)
            }
        }

        val result = service.getPlaylistItems("pl-1")
        assertThat(result.isFailure).isTrue()
    }

    @Test
    fun `getPlaylists terminates cleanly when server ignores StartIndex and repeats identical items`() = runTest {
        var calls = 0
        val service = serviceWithHandler { req ->
            calls++
            jsonResponse(
                req,
                """{"TotalRecordCount": 1000, "Items": [{"Id": "pl-1", "Name": "Mix", "MediaType": "Audio"}]}"""
            )
        }

        val result = service.getPlaylists()

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().map { it.optString("Id") }).containsExactly("pl-1")
        assertThat(calls).isEqualTo(2)
    }

    @Test
    fun `repository syncLibrarySongs continues across server-capped pages and stops cleanly on exact multiples`() = runTest {
        val storedPrefs = mutableMapOf<String, Any?>(
            "server_url" to "https://music.example.com",
            "username" to "listener",
            "access_token" to "token",
            "user_id" to "user-1",
        )
        val prefs = mockk<SharedPreferences>(relaxed = true) {
            every { getString(any(), any()) } answers { storedPrefs[firstArg()] as? String ?: secondArg() }
            every { edit() } returns mockk(relaxed = true)
        }
        val api = mockk<JellyfinApiService>(relaxed = true) {
            coEvery { getUserViews() } returns Result.success(emptyList())
            coEvery { getMusicItems(startIndex = 0, limit = 500, parentId = null) } returns Result.success(
                3 to listOf(
                    JSONObject("""{"Id":"s1","Name":"Song 1","RunTimeTicks":1000000000}"""),
                    JSONObject("""{"Id":"s2","Name":"Song 2","RunTimeTicks":1000000000}""")
                )
            )
            coEvery { getMusicItems(startIndex = 2, limit = 500, parentId = null) } returns Result.success(
                3 to listOf(
                    JSONObject("""{"Id":"s3","Name":"Song 3","RunTimeTicks":1000000000}""")
                )
            )
        }
        val dao = mockk<JellyfinDao>(relaxed = true)
        val repo = JellyfinRepository(
            api = api,
            dao = dao,
            musicDao = mockk<MusicDao>(relaxed = true),
            favoritesDao = mockk<FavoritesDao>(relaxed = true),
            playlistPreferencesRepository = mockk(relaxed = true),
            userPreferencesRepository = mockk<UserPreferencesRepository>(relaxed = true) {
                every { jellyfinSelectedLibraryIdsFlow } returns flowOf(emptySet())
                every { jellyfinSyncFavoritesFlow } returns flowOf(false)
                every { groupByAlbumArtistFlow } returns flowOf(true)
            },
            context = mockk<Context>(relaxed = true) {
                every { getSharedPreferences(any(), any()) } returns prefs
            }
        )

        val result = repo.syncLibrarySongs()

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow()).isEqualTo(3)
        // Must stop right at startIndex == totalCount (3) without issuing a 3rd request at startIndex=3.
        coVerify(exactly = 1) { api.getMusicItems(startIndex = 0, limit = 500, parentId = null) }
        coVerify(exactly = 1) { api.getMusicItems(startIndex = 2, limit = 500, parentId = null) }
        coVerify(exactly = 0) { api.getMusicItems(startIndex = 3, limit = 500, parentId = null) }
    }

    @Test
    fun `repository syncFavorites continues across server-capped pages without truncating favorites`() = runTest {
        val storedPrefs = mutableMapOf<String, Any?>(
            "server_url" to "https://music.example.com",
            "username" to "listener",
            "access_token" to "token",
            "user_id" to "user-1",
        )
        val prefs = mockk<SharedPreferences>(relaxed = true) {
            every { getString(any(), any()) } answers { storedPrefs[firstArg()] as? String ?: secondArg() }
            every { getBoolean(any(), any()) } returns false
            every { getStringSet(any(), any()) } returns emptySet()
            every { edit() } returns mockk(relaxed = true)
        }
        val api = mockk<JellyfinApiService>(relaxed = true) {
            coEvery { getFavoriteAudioIds(startIndex = 0, limit = 500) } returns Result.success(3 to listOf("f1", "f2"))
            coEvery { getFavoriteAudioIds(startIndex = 2, limit = 500) } returns Result.success(3 to listOf("f3"))
        }
        val localFavs = mutableSetOf<Long>()
        val favoritesDao = mockk<FavoritesDao>(relaxed = true) {
            coEvery { getFavoriteSongIdsOnce() } answers { localFavs.toList() }
            coEvery { setFavorite(any()) } answers {
                localFavs.add(firstArg<com.lostf1sh.pixelplayeross.data.database.FavoritesEntity>().songId)
            }
        }
        val musicDao = mockk<MusicDao>(relaxed = true) {
            coEvery { getAllJellyfinSongUriMappings() } returns listOf(
                SongIdUriMapping(-1L, "jellyfin://f1"),
                SongIdUriMapping(-2L, "jellyfin://f2"),
                SongIdUriMapping(-3L, "jellyfin://f3")
            )
        }
        val repo = JellyfinRepository(
            api = api,
            dao = mockk<JellyfinDao>(relaxed = true),
            musicDao = musicDao,
            favoritesDao = favoritesDao,
            playlistPreferencesRepository = mockk(relaxed = true),
            userPreferencesRepository = mockk<UserPreferencesRepository>(relaxed = true) {
                every { jellyfinSelectedLibraryIdsFlow } returns flowOf(emptySet())
                every { jellyfinSyncFavoritesFlow } returns flowOf(true)
                every { groupByAlbumArtistFlow } returns flowOf(true)
            },
            context = mockk<Context>(relaxed = true) {
                every { getSharedPreferences(any(), any()) } returns prefs
            }
        )

        val result = repo.syncFavorites()

        assertThat(result.isSuccess).isTrue()
        assertThat(localFavs).containsExactly(-1L, -2L, -3L)
        coVerify(exactly = 0) { api.getFavoriteAudioIds(startIndex = 3, limit = 500) }
    }
}
