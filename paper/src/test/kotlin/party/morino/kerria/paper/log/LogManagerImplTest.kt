package party.morino.kerria.paper.log

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.api.log.LogManager
import party.morino.kerria.common.log.LogManagerImpl
import party.morino.kerria.paper.KerriaTest
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@ExtendWith(KerriaTest::class)
class LogManagerImplTest : KoinTest {
    private val accountManager: AccountManager by inject()
    private val economyManager: EconomyManager by inject()
    private val logManager: LogManager by inject()

    @Test
    @DisplayName("Transaction log is recorded after deposit")
    fun transactionLogRecordedAfterDeposit() {
        val uuid = UUID.randomUUID()
        val account = accountManager.getOrCreateAccount(uuid, "LogTestPlayer").getOrNull()!!

        economyManager.deposit(account.accountId, 1, BigDecimal("100.00"), "test deposit", "TestPlugin")

        val logs = logManager.getTransactionHistory(account.accountId, 10, 0).getOrNull()!!
        assertTrue(logs.isNotEmpty())
        assertEquals("test deposit", logs.first().message)
        assertEquals("TestPlugin", logs.first().treatePluginName)
    }

    @Test
    @DisplayName("Transaction history returns empty for new account")
    fun emptyHistoryForNewAccount() {
        val uuid = UUID.randomUUID()
        val account = accountManager.getOrCreateAccount(uuid, "NoLogPlayer").getOrNull()!!

        val logs = logManager.getTransactionHistory(account.accountId, 10, 0).getOrNull()!!
        assertTrue(logs.isEmpty())
    }

    @Test
    @DisplayName("Transaction history tracks caller plugin name")
    fun transactionTracksCallerPlugin() {
        val uuid = UUID.randomUUID()
        val account = accountManager.getOrCreateAccount(uuid, "PluginTrackPlayer").getOrNull()!!

        economyManager.deposit(account.accountId, 1, BigDecimal("50.00"), null, "ShopPlugin")

        val logs = logManager.getTransactionHistory(account.accountId).getOrNull()!!
        assertEquals("ShopPlugin", logs.first().treatePluginName)
    }

    @Test
    @DisplayName("Old logs are counted and deleted while recent logs remain")
    fun deleteLogsOlderThanCutoff() {
        val account = accountManager.getOrCreateAccount(UUID.randomUUID(), "LogClearPlayer").getOrNull()!!
        val id = account.accountId
        // 基準日時より前のログ 2 件と、現在時刻のログ 1 件を記録する
        val old = LocalDateTime.of(2000, 1, 1, 0, 0)
        logManager.logTransaction(id, id, 1, BigDecimal.ONE, "old-1", null, old)
        logManager.logTransaction(id, id, 1, BigDecimal.ONE, "old-2", null, old)
        logManager.logTransaction(id, id, 1, BigDecimal.ONE, "recent", null, LocalDateTime.now())

        val cutoff = LocalDateTime.of(2001, 1, 1, 0, 0)
        assertEquals(2L, logManager.countLogsOlderThan(cutoff).getOrNull())
        assertEquals(2, logManager.deleteLogsOlderThan(cutoff).getOrNull())

        // 古いログだけが消え、新しいログは残る
        assertEquals(0L, logManager.countLogsOlderThan(cutoff).getOrNull())
        val remaining = logManager.getTransactionHistory(id).getOrNull()!!
        assertEquals(listOf("recent"), remaining.map { it.message })
    }

    @Test
    @DisplayName("Set balance logs the change from the previous balance instead of the target balance")
    fun setBalanceLogsDelta() {
        val account = accountManager.getOrCreateAccount(UUID.randomUUID(), "SetDeltaPlayer").getOrNull()!!
        val id = account.accountId
        economyManager.deposit(id, 1, BigDecimal("1000"), "deposit", null)

        // 1000 → 100 は -900、100 → 250 は +150 として記録される
        economyManager.setBalance(id, 1, BigDecimal("100"), "set-down", null)
        economyManager.setBalance(id, 1, BigDecimal("250"), "set-up", null)

        val logs = logManager.getTransactionHistory(id, 10, 0).getOrNull()!!.sortedBy { it.id }
        assertEquals(listOf("deposit", "set-down", "set-up"), logs.map { it.message })
        assertEquals(0, BigDecimal("-900").compareTo(logs[1].amount))
        assertEquals(0, BigDecimal("150").compareTo(logs[2].amount))
        // ログの合計が最終残高と一致する
        assertEquals(0, BigDecimal("250").compareTo(logs.fold(BigDecimal.ZERO) { acc, log -> acc + log.amount }))
    }

    @Test
    @DisplayName("Set balance to the current balance writes no log row")
    fun setBalanceWithoutChangeWritesNoLog() {
        val account = accountManager.getOrCreateAccount(UUID.randomUUID(), "SetSamePlayer").getOrNull()!!
        val id = account.accountId
        economyManager.deposit(id, 1, BigDecimal("100"), "deposit", null)

        val result = economyManager.setBalance(id, 1, BigDecimal("100"), "same", null)

        assertEquals(0, BigDecimal("100").compareTo(result.getOrNull()))
        val logs = logManager.getTransactionHistory(id, 10, 0).getOrNull()!!
        assertEquals(listOf("deposit"), logs.map { it.message })
    }

    @Test
    @DisplayName("Over-long message and plugin name are truncated and the deposit still succeeds")
    fun overLongMessageAndPluginNameAreTruncated() {
        val account = accountManager.getOrCreateAccount(UUID.randomUUID(), "LongMessagePlayer").getOrNull()!!
        val id = account.accountId

        val result = economyManager.deposit(id, 1, BigDecimal("10"), "a".repeat(600), "P".repeat(200))

        assertTrue(result.isRight())
        val log = logManager.getTransactionHistory(id, 10, 0).getOrNull()!!.single()
        assertEquals("a".repeat(LogManagerImpl.MESSAGE_MAX_LENGTH - 1) + LogManagerImpl.ELLIPSIS, log.message)
        assertEquals("P".repeat(LogManagerImpl.PLUGIN_NAME_MAX_LENGTH), log.treatePluginName)
    }

    @Test
    @DisplayName("Messages within the limit are stored unchanged")
    fun messageWithinLimitIsUnchanged() {
        val message = "b".repeat(LogManagerImpl.MESSAGE_MAX_LENGTH)
        assertEquals(message, LogManagerImpl.truncateMessage(message))
    }

    @Test
    @DisplayName("Truncation drops a tag that would be cut in the middle")
    fun truncationDropsCutTag() {
        val prefix = "x".repeat(LogManagerImpl.MESSAGE_MAX_LENGTH - 5)
        val truncated = LogManagerImpl.truncateMessage(prefix + "<gradient:red:blue>tail")
        assertEquals(prefix + LogManagerImpl.ELLIPSIS, truncated)
    }

    @Test
    @DisplayName("Truncation keeps an escaped tag start and drops an unpaired escape")
    fun truncationHandlesEscapes() {
        val limit = LogManagerImpl.MESSAGE_MAX_LENGTH - LogManagerImpl.ELLIPSIS.length
        // エスケープされた < はタグではないため残す
        val escaped = "y".repeat(limit - 2) + "\\<" + "z".repeat(100)
        assertEquals("y".repeat(limit - 2) + "\\<" + LogManagerImpl.ELLIPSIS, LogManagerImpl.truncateMessage(escaped))
        // 切れ目で対になっていない \ は取り除く
        val unpaired = "y".repeat(limit - 1) + "\\<" + "z".repeat(100)
        assertEquals("y".repeat(limit - 1) + LogManagerImpl.ELLIPSIS, LogManagerImpl.truncateMessage(unpaired))
    }

    @Test
    @DisplayName("Truncation does not split a surrogate pair")
    fun truncationKeepsSurrogatePairs() {
        val limit = LogManagerImpl.MESSAGE_MAX_LENGTH - LogManagerImpl.ELLIPSIS.length
        val message = "c".repeat(limit - 1) + "\uD83D\uDE00" + "d".repeat(10)
        assertEquals("c".repeat(limit - 1) + LogManagerImpl.ELLIPSIS, LogManagerImpl.truncateMessage(message))
    }
}
