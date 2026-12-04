package com.lostf1sh.pixelplayeross.data.paging

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MediaStorePagingSourceTest {

    private fun song(id: Long) = Song.emptySong().copy(
        id = id.toString(),
        title = "Song $id"
    )

    @Test
    fun `refresh with larger initialLoadSize followed by append loads every item once without gaps or duplicates`() = runTest {
        val ids = (1L..120L).toList()
        val source = MediaStorePagingSource(filteredIds = ids) { requested ->
            // Return reversed to also verify order preservation.
            requested.reversed().map(::song)
        }

        val page1 = source.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 75, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page

        assertThat(page1.data.map { it.id.toLong() }).isEqualTo((1L..75L).toList())
        assertThat(page1.prevKey).isNull()
        assertThat(page1.nextKey).isEqualTo(75)
        assertThat(page1.itemsBefore).isEqualTo(0)
        assertThat(page1.itemsAfter).isEqualTo(45)

        val page2 = source.load(
            PagingSource.LoadParams.Append(key = page1.nextKey!!, loadSize = 25, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page

        assertThat(page2.data.map { it.id.toLong() }).isEqualTo((76L..100L).toList())
        assertThat(page2.prevKey).isEqualTo(75)
        assertThat(page2.nextKey).isEqualTo(100)
        assertThat(page2.itemsBefore).isEqualTo(75)
        assertThat(page2.itemsAfter).isEqualTo(20)

        val page3 = source.load(
            PagingSource.LoadParams.Append(key = page2.nextKey!!, loadSize = 25, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page

        assertThat(page3.data.map { it.id.toLong() }).isEqualTo((101L..120L).toList())
        assertThat(page3.prevKey).isEqualTo(100)
        assertThat(page3.nextKey).isNull()
        assertThat(page3.itemsBefore).isEqualTo(100)
        assertThat(page3.itemsAfter).isEqualTo(0)
    }

    @Test
    fun `mid-list refresh followed by prepend walks cleanly back to index zero`() = runTest {
        val ids = (0L until 100L).toList()
        val source = MediaStorePagingSource(filteredIds = ids) { requested -> requested.map(::song) }

        val midPage = source.load(
            PagingSource.LoadParams.Refresh(key = 40, loadSize = 30, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page

        assertThat(midPage.data.map { it.id.toLong() }).isEqualTo((40L until 70L).toList())
        assertThat(midPage.prevKey).isEqualTo(40)
        assertThat(midPage.nextKey).isEqualTo(70)
        assertThat(midPage.itemsBefore).isEqualTo(40)
        assertThat(midPage.itemsAfter).isEqualTo(30)

        val prev1 = source.load(
            PagingSource.LoadParams.Prepend(key = midPage.prevKey!!, loadSize = 25, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page

        assertThat(prev1.data.map { it.id.toLong() }).isEqualTo((15L until 40L).toList())
        assertThat(prev1.prevKey).isEqualTo(15)
        assertThat(prev1.nextKey).isEqualTo(40)
        assertThat(prev1.itemsBefore).isEqualTo(15)
        assertThat(prev1.itemsAfter).isEqualTo(60)

        val prev2 = source.load(
            PagingSource.LoadParams.Prepend(key = prev1.prevKey!!, loadSize = 25, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page

        assertThat(prev2.data.map { it.id.toLong() }).isEqualTo((0L until 15L).toList())
        assertThat(prev2.prevKey).isNull()
        assertThat(prev2.nextKey).isEqualTo(15)
        assertThat(prev2.itemsBefore).isEqualTo(0)
        assertThat(prev2.itemsAfter).isEqualTo(85)
    }

    @Test
    fun `empty list and out-of-bounds offset return empty pages with accurate placeholders`() = runTest {
        val emptySource = MediaStorePagingSource(filteredIds = emptyList()) { emptyList() }
        val emptyResult = emptySource.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 50, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page
        assertThat(emptyResult.data).isEmpty()
        assertThat(emptyResult.prevKey).isNull()
        assertThat(emptyResult.nextKey).isNull()
        assertThat(emptyResult.itemsBefore).isEqualTo(0)
        assertThat(emptyResult.itemsAfter).isEqualTo(0)

        val smallSource = MediaStorePagingSource(filteredIds = listOf(1L, 2L, 3L)) { it.map(::song) }
        val beyondEnd = smallSource.load(
            PagingSource.LoadParams.Refresh(key = 10, loadSize = 50, placeholdersEnabled = true)
        ) as PagingSource.LoadResult.Page
        assertThat(beyondEnd.data).isEmpty()
        assertThat(beyondEnd.prevKey).isEqualTo(3)
        assertThat(beyondEnd.nextKey).isNull()
        assertThat(beyondEnd.itemsBefore).isEqualTo(3)
        assertThat(beyondEnd.itemsAfter).isEqualTo(0)
    }

    @Test
    fun `getRefreshKey centers around anchor position and clamps at zero`() {
        val source = MediaStorePagingSource(filteredIds = (1L..500L).toList()) { it.map(::song) }
        val config = PagingConfig(pageSize = 50, initialLoadSize = 100)

        val centeredState = PagingState<Int, Song>(
            pages = emptyList(),
            anchorPosition = 200,
            config = config,
            leadingPlaceholderCount = 0
        )
        assertThat(source.getRefreshKey(centeredState)).isEqualTo(150)

        val topState = PagingState<Int, Song>(
            pages = emptyList(),
            anchorPosition = 20,
            config = config,
            leadingPlaceholderCount = 0
        )
        assertThat(source.getRefreshKey(topState)).isEqualTo(0)
    }

    @Test
    fun `cancellation exception is rethrown while other failures return LoadResult Error`() = runTest {
        val cancelledSource = MediaStorePagingSource(filteredIds = listOf(1L)) {
            throw CancellationException("cancelled")
        }
        assertThrows<CancellationException> {
            cancelledSource.load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 10, placeholdersEnabled = true)
            )
        }

        val failingSource = MediaStorePagingSource(filteredIds = listOf(1L)) {
            throw IllegalStateException("mediastore boom")
        }
        val errorResult = failingSource.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 10, placeholdersEnabled = true)
        )
        assertThat(errorResult).isInstanceOf(PagingSource.LoadResult.Error::class.java)
    }
}
