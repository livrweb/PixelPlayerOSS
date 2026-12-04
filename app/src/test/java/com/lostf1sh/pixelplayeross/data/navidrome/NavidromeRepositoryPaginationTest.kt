package com.lostf1sh.pixelplayeross.data.navidrome

import android.content.Context
import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.database.MusicDao
import com.lostf1sh.pixelplayeross.data.database.NavidromeDao
import com.lostf1sh.pixelplayeross.data.network.navidrome.NavidromeApiService
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.Test

class NavidromeRepositoryPaginationTest {

    private fun loggedInRepository(
        api: NavidromeApiService,
        dao: NavidromeDao = mockk(relaxed = true),
        selectedFolderIds: Set<String> = emptySet()
    ): NavidromeRepository {
        val storedPrefs = mapOf(
            "server_url" to "https://navidrome.example.com",
            "username" to "listener",
            "password" to "secret",
            "auth_method" to "TOKEN"
        )
        val prefs = mockk<SharedPreferences>(relaxed = true) {
            every { getString(any(), any()) } answers { storedPrefs[firstArg()] ?: secondArg() }
            every { edit() } returns mockk(relaxed = true)
        }
        val context = mockk<Context>(relaxed = true) {
            every { getSharedPreferences(any(), any()) } returns prefs
            every { getString(any()) } returns ""
            every { getString(any(), *anyVararg()) } returns ""
        }
        val userPrefs = mockk<UserPreferencesRepository>(relaxed = true) {
            every { navidromeSelectedMusicFolderIdsFlow } returns flowOf(selectedFolderIds)
            every { groupByAlbumArtistFlow } returns flowOf(true)
        }
        return NavidromeRepository(
            api = api,
            dao = dao,
            musicDao = mockk<MusicDao>(relaxed = true),
            playlistPreferencesRepository = mockk(relaxed = true),
            userPreferencesRepository = userPrefs,
            context = context
        )
    }

    private fun albumJson(id: String, title: String = "Album $id") =
        JSONObject("""{"id":"$id","title":"$title"}""")

    private fun songJson(id: String, albumId: String) =
        JSONObject("""{"id":"$id","title":"Song $id","artist":"Artist","album":"Album $albumId","albumId":"$albumId","duration":180}""")

    @Test
    fun `syncLibrarySongs continues across server-capped album pages until empty`() = runTest {
        val api = mockk<NavidromeApiService>(relaxed = true) {
            coEvery { getMusicFolders() } returns Result.success(emptyList())
            // Server caps page size at 2 even though 500 was requested.
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 0, musicFolderId = null) } returns
                Result.success(listOf(albumJson("a1"), albumJson("a2")))
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 2, musicFolderId = null) } returns
                Result.success(listOf(albumJson("a3")))
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 3, musicFolderId = null) } returns
                Result.success(emptyList())
            coEvery { getAlbum("a1") } returns Result.success(listOf(songJson("s1", "a1")))
            coEvery { getAlbum("a2") } returns Result.success(listOf(songJson("s2", "a2")))
            coEvery { getAlbum("a3") } returns Result.success(listOf(songJson("s3", "a3")))
        }
        val dao = mockk<NavidromeDao>(relaxed = true)
        val repo = loggedInRepository(api, dao)

        val result = repo.syncLibrarySongs()

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow()).isEqualTo(3)
        coVerify(exactly = 1) { dao.replaceLibrarySongs(match { it.size == 3 }) }
    }

    @Test
    fun `syncLibrarySongs stops without infinite loop when server ignores offset and repeats album ids`() = runTest {
        var pageCalls = 0
        val api = mockk<NavidromeApiService>(relaxed = true) {
            coEvery { getMusicFolders() } returns Result.success(emptyList())
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = any(), musicFolderId = null) } answers {
                pageCalls++
                Result.success(listOf(albumJson("a1"), albumJson("a2")))
            }
            coEvery { getAlbum("a1") } returns Result.success(listOf(songJson("s1", "a1")))
            coEvery { getAlbum("a2") } returns Result.success(listOf(songJson("s2", "a2")))
        }
        val dao = mockk<NavidromeDao>(relaxed = true)
        val repo = loggedInRepository(api, dao)

        val result = repo.syncLibrarySongs()

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow()).isEqualTo(2)
        assertThat(pageCalls).isEqualTo(2)
        coVerify(exactly = 1) { api.getAlbum("a1") }
        coVerify(exactly = 1) { api.getAlbum("a2") }
    }

    @Test
    fun `syncLibrarySongs fails and preserves cached library when any album song fetch fails`() = runTest {
        val api = mockk<NavidromeApiService>(relaxed = true) {
            coEvery { getMusicFolders() } returns Result.success(emptyList())
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 0, musicFolderId = null) } returns
                Result.success(listOf(albumJson("a1"), albumJson("a2")))
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 2, musicFolderId = null) } returns
                Result.success(emptyList())
            coEvery { getAlbum("a1") } returns Result.success(listOf(songJson("s1", "a1")))
            coEvery { getAlbum("a2") } returns Result.failure(Exception("timeout"))
        }
        val dao = mockk<NavidromeDao>(relaxed = true)
        val repo = loggedInRepository(api, dao)

        val result = repo.syncLibrarySongs()

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { dao.replaceLibrarySongs(any()) }
    }

    @Test
    fun `syncLibrarySongs fails and preserves cached library when a later album page fails`() = runTest {
        val api = mockk<NavidromeApiService>(relaxed = true) {
            coEvery { getMusicFolders() } returns Result.success(emptyList())
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 0, musicFolderId = null) } returns
                Result.success(listOf(albumJson("a1")))
            coEvery { getAlbumList(type = "alphabeticalByName", size = 500, offset = 1, musicFolderId = null) } returns
                Result.failure(Exception("502 Bad Gateway"))
        }
        val dao = mockk<NavidromeDao>(relaxed = true)
        val repo = loggedInRepository(api, dao)

        val result = repo.syncLibrarySongs()

        assertThat(result.isFailure).isTrue()
        coVerify(exactly = 0) { api.getAlbum(any()) }
        coVerify(exactly = 0) { dao.replaceLibrarySongs(any()) }
    }
}
