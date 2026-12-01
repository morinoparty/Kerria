package party.morino.kerria.paper.commands

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [TopCommand] のページ番号の扱いを確認するテスト
 */
class TopCommandTest {
    @Test
    @DisplayName("Pages below 1 are clamped to the first page")
    fun clampsLowerBound() {
        assertEquals(1, TopCommand.clampPage(0))
        assertEquals(1, TopCommand.clampPage(-5))
        assertEquals(3, TopCommand.clampPage(3))
    }

    @Test
    @DisplayName("Huge pages are clamped so the offset does not overflow")
    fun clampsUpperBoundWithoutOverflow() {
        val page = TopCommand.clampPage(Int.MAX_VALUE)
        val offset = (page - 1) * TopCommand.PAGE_SIZE
        assertTrue(offset >= 0, "offset must not overflow to a negative value: $offset")
        assertEquals(TopCommand.MAX_PAGE, page)
    }
}
