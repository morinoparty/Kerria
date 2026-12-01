package party.morino.kerria.paper.commands

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import party.morino.kerria.api.log.TransactionLog
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.UUID
import kotlin.test.assertEquals

/**
 * 取引ログ 1 件の表示テンプレートと表示用金額の決定を確認するテスト
 */
class LogCommandEntryTest {
    private val self = UUID.randomUUID()
    private val other = UUID.randomUUID()

    private fun log(
        from: UUID,
        to: UUID,
        amount: String,
    ) = TransactionLog(
        id = 1L,
        fromAccountId = from,
        toAccountId = to,
        currencyId = 1,
        amount = BigDecimal(amount),
        message = null,
        treatePluginName = null,
        timestamp = LocalDateTime.now(),
    )

    @Test
    @DisplayName("A self-logged deposit is shown as incoming")
    fun selfDepositIsIncoming() {
        val (key, amount) = LogCommand.resolveEntry(log(self, self, "100"), self)
        assertEquals("log.entry.incoming", key)
        assertEquals(BigDecimal("100"), amount)
    }

    @Test
    @DisplayName("A self-logged withdrawal is shown as outgoing without a double minus")
    fun selfWithdrawalIsOutgoingWithAbsoluteAmount() {
        val (key, amount) = LogCommand.resolveEntry(log(self, self, "-100"), self)
        assertEquals("log.entry.outgoing", key)
        assertEquals(BigDecimal("100"), amount)
    }

    @Test
    @DisplayName("A transfer sent by the viewed account is shown as outgoing")
    fun sentTransferIsOutgoing() {
        val (key, amount) = LogCommand.resolveEntry(log(self, other, "50"), self)
        assertEquals("log.entry.outgoing", key)
        assertEquals(BigDecimal("50"), amount)
    }

    @Test
    @DisplayName("A transfer received by the viewed account is shown as incoming")
    fun receivedTransferIsIncoming() {
        val (key, amount) = LogCommand.resolveEntry(log(other, self, "50"), self)
        assertEquals("log.entry.incoming", key)
        assertEquals(BigDecimal("50"), amount)
    }
}
