package party.morino.kerria.paper.economy

import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.paper.KerriaTest
import party.morino.kerria.paper.event.KerriaTransactionCompletedEvent
import party.morino.kerria.paper.event.KerriaTransactionEvent
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@ExtendWith(KerriaTest::class)
class EconomyManagerImplTest : KoinTest {
    private val economyManager: EconomyManager by inject()
    private val accountManager: AccountManager by inject()

    private fun createAccount(name: String): UUID {
        val uuid = UUID.randomUUID()
        return accountManager.getOrCreateAccount(uuid, name).getOrNull()!!.accountId
    }

    @Test
    @DisplayName("Deposit with zero amount returns error")
    fun depositZeroAmountReturnsError() {
        val accountId = createAccount("ZeroDeposit")
        val result = economyManager.deposit(accountId, 1, BigDecimal.ZERO)
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("Deposit with negative amount returns error")
    fun depositNegativeAmountReturnsError() {
        val accountId = createAccount("NegDeposit")
        val result = economyManager.deposit(accountId, 1, BigDecimal("-100"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("Deposit with nonexistent currency returns error")
    fun depositNonexistentCurrencyReturnsError() {
        val accountId = createAccount("BadCurrency")
        val result = economyManager.deposit(accountId, 9999, BigDecimal("100"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.CurrencyNotFound)
    }

    @Test
    @DisplayName("Deposit returns updated balance")
    fun depositReturnsUpdatedBalance() {
        val accountId = createAccount("DepositReturn")
        val result = economyManager.deposit(accountId, 1, BigDecimal("250"))
        assertTrue(result.isRight())
        assertEquals(BigDecimal("250.0000"), result.getOrNull())
    }

    @Test
    @DisplayName("Withdraw returns remaining balance")
    fun withdrawReturnsRemainingBalance() {
        val accountId = createAccount("WithdrawReturn")
        economyManager.deposit(accountId, 1, BigDecimal("1000"))
        val result = economyManager.withdraw(accountId, 1, BigDecimal("300"))
        assertTrue(result.isRight())
        assertEquals(BigDecimal("700.0000"), result.getOrNull())
    }

    @Test
    @DisplayName("Withdraw with zero amount returns error")
    fun withdrawZeroAmountReturnsError() {
        val accountId = createAccount("ZeroWithdraw")
        val result = economyManager.withdraw(accountId, 1, BigDecimal.ZERO)
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("SetBalance sets exact amount")
    fun setBalanceSetsExactAmount() {
        val accountId = createAccount("SetBalance")
        economyManager.deposit(accountId, 1, BigDecimal("500"))
        val result = economyManager.setBalance(accountId, 1, BigDecimal("200"))
        assertTrue(result.isRight())
        assertEquals(BigDecimal("200.0000"), result.getOrNull())
    }

    @Test
    @DisplayName("SetBalance with negative amount returns error")
    fun setBalanceNegativeReturnsError() {
        val accountId = createAccount("NegSetBalance")
        val result = economyManager.setBalance(accountId, 1, BigDecimal("-50"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("Transfer moves funds between accounts")
    fun transferMovesFunds() {
        val fromId = createAccount("Sender")
        val toId = createAccount("Receiver")
        economyManager.deposit(fromId, 1, BigDecimal("1000"))

        val result = economyManager.transfer(fromId, toId, 1, BigDecimal("400"))
        assertTrue(result.isRight())

        val fromBalance = accountManager.getBalance(fromId, 1).getOrNull()!!
        val toBalance = accountManager.getBalance(toId, 1).getOrNull()!!
        assertEquals(BigDecimal("600.0000"), fromBalance)
        assertEquals(BigDecimal("400.0000"), toBalance)
    }

    @Test
    @DisplayName("Transfer to self returns error")
    fun transferToSelfReturnsError() {
        val accountId = createAccount("SelfTransfer")
        economyManager.deposit(accountId, 1, BigDecimal("1000"))
        val result = economyManager.transfer(accountId, accountId, 1, BigDecimal("100"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.TransferToSelf)
    }

    @Test
    @DisplayName("Transfer with insufficient balance returns error")
    fun transferInsufficientBalanceReturnsError() {
        val fromId = createAccount("PoorSender")
        val toId = createAccount("RichReceiver")
        val result = economyManager.transfer(fromId, toId, 1, BigDecimal("999"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InsufficientBalance)
    }

    @Test
    @DisplayName("Deposit below the DB scale is rejected without changing the balance")
    fun depositBelowDbScaleReturnsError() {
        val accountId = createAccount("TinyDeposit")
        val result = economyManager.deposit(accountId, 1, BigDecimal("0.00001"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, accountManager.getBalance(accountId, 1).getOrNull()!!.compareTo(BigDecimal.ZERO))
    }

    @Test
    @DisplayName("Deposit truncates the amount to the DB scale")
    fun depositTruncatesToDbScale() {
        val accountId = createAccount("TruncDeposit")
        val result = economyManager.deposit(accountId, 1, BigDecimal("1.23456789"))
        assertEquals(0, result.getOrNull()!!.compareTo(BigDecimal("1.2345")))
    }

    @Test
    @DisplayName("Withdraw below the DB scale is rejected and does not cost anything")
    fun withdrawBelowDbScaleReturnsError() {
        val accountId = createAccount("TinyWithdraw")
        economyManager.deposit(accountId, 1, BigDecimal("1"))

        val result = economyManager.withdraw(accountId, 1, BigDecimal("0.00005"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, accountManager.getBalance(accountId, 1).getOrNull()!!.compareTo(BigDecimal.ONE))
    }

    @Test
    @DisplayName("Withdraw truncates the amount to the DB scale")
    fun withdrawTruncatesToDbScale() {
        val accountId = createAccount("TruncWithdraw")
        economyManager.deposit(accountId, 1, BigDecimal("1"))

        // 0.00019 は 0.0001 に切り捨てられる
        val result = economyManager.withdraw(accountId, 1, BigDecimal("0.00019"))
        assertEquals(0, result.getOrNull()!!.compareTo(BigDecimal("0.9999")))
    }

    @Test
    @DisplayName("Amounts at or above 10^16 are rejected")
    fun tooLargeAmountReturnsError() {
        val accountId = createAccount("HugeDeposit")
        val huge = BigDecimal.TEN.pow(16)
        assertTrue(economyManager.deposit(accountId, 1, huge).leftOrNull() is KerriaError.InvalidAmount)
        assertTrue(economyManager.setBalance(accountId, 1, huge).leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("Set balance truncates the amount to the DB scale")
    fun setBalanceTruncatesToDbScale() {
        val accountId = createAccount("TruncSet")
        val result = economyManager.setBalance(accountId, 1, BigDecimal("5.55559"))
        assertEquals(0, result.getOrNull()!!.compareTo(BigDecimal("5.5555")))
    }

    @Test
    @DisplayName("Transfer below the DB scale is rejected")
    fun transferBelowDbScaleReturnsError() {
        val fromId = createAccount("TinyTransferFrom")
        val toId = createAccount("TinyTransferTo")
        economyManager.deposit(fromId, 1, BigDecimal("1"))

        val result = economyManager.transfer(fromId, toId, 1, BigDecimal("0.00009"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, accountManager.getBalance(fromId, 1).getOrNull()!!.compareTo(BigDecimal.ONE))
    }

    @Test
    @DisplayName("Events receive the truncated amount")
    fun eventsReceiveTruncatedAmount() {
        val accountId = createAccount("EventTrunc")
        val amounts = mutableListOf<BigDecimal>()
        val listener =
            object : Listener {
                @EventHandler
                fun onTransaction(event: KerriaTransactionEvent) {
                    amounts.add(event.amount)
                }

                @EventHandler
                fun onCompleted(event: KerriaTransactionCompletedEvent) {
                    amounts.add(event.amount)
                }
            }
        KerriaTest.server.pluginManager.registerEvents(listener, KerriaTest.plugin)
        try {
            assertTrue(economyManager.deposit(accountId, 1, BigDecimal("2.71828")).isRight())
        } finally {
            HandlerList.unregisterAll(listener)
        }

        assertEquals(2, amounts.size)
        assertTrue(amounts.all { it.compareTo(BigDecimal("2.7182")) == 0 })
    }
}
