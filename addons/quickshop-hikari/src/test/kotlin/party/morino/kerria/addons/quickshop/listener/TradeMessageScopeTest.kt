package party.morino.kerria.addons.quickshop.listener

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 取引メッセージの設定と元の値への復元のテスト
 */
class TradeMessageScopeTest {
    // TransactionContext の代わりに使う、メッセージの保持先
    private var holder: String? = null

    private val scope =
        TradeMessageScope(
            current = { holder },
            set = { holder = it },
            clear = { holder = null },
        )

    @Test
    @DisplayName("Successful trade clears the message when nothing was set before")
    fun successfulTradeClears() {
        scope.begin("trade")
        assertEquals("trade", holder)
        scope.end()
        assertNull(holder)
    }

    @Test
    @DisplayName("Successful trade restores the enclosing message instead of wiping it")
    fun successfulTradeRestoresOuter() {
        holder = "outer"
        scope.begin("trade")
        assertEquals("trade", holder)
        scope.end()
        assertEquals("outer", holder)
    }

    @Test
    @DisplayName("Next trade after a failed trade disposes the stale message before recording the previous value")
    fun nextTradeDisposesStaleMessage() {
        holder = "outer"
        // 成功イベントが来ずに失敗した取引
        scope.begin("failed trade")
        val token = scope.begin("next trade")
        assertEquals("next trade", holder)
        scope.endIfPending(token)
        // 失敗した取引のメッセージではなく、最初の値に戻る
        assertEquals("outer", holder)
    }

    @Test
    @DisplayName("Next-tick cleanup of an old trade does not undo a newer trade")
    fun staleCleanupKeepsNewerTrade() {
        val oldToken = scope.begin("failed trade")
        scope.begin("next trade")
        scope.endIfPending(oldToken)
        assertEquals("next trade", holder)
    }

    @Test
    @DisplayName("Next-tick cleanup clears the message of a failed trade")
    fun nextTickCleanupClearsFailedTrade() {
        val token = scope.begin("failed trade")
        scope.endIfPending(token)
        assertNull(holder)
    }

    @Test
    @DisplayName("Cleanup leaves a value set by someone else untouched")
    fun cleanupKeepsForeignValue() {
        val token = scope.begin("trade")
        // 外側の withMessage が終了して、別の値に戻された状態
        holder = "restored by someone else"
        scope.endIfPending(token)
        assertEquals("restored by someone else", holder)
        // 戻し待ちは破棄されているので、成功イベントが来ても変更しない
        scope.end()
        assertEquals("restored by someone else", holder)
    }

    @Test
    @DisplayName("Cleanup after success does nothing")
    fun cleanupAfterSuccessIsNoop() {
        val token = scope.begin("trade")
        scope.end()
        holder = "later"
        scope.endIfPending(token)
        assertEquals("later", holder)
    }
}
