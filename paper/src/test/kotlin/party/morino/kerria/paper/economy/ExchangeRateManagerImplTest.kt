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
import party.morino.kerria.api.currency.CurrencyManager
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.api.economy.ExchangeRateManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.paper.KerriaTest
import party.morino.kerria.paper.event.KerriaTransactionCompletedEvent
import party.morino.kerria.paper.event.KerriaTransactionEvent
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@ExtendWith(KerriaTest::class)
class ExchangeRateManagerImplTest : KoinTest {
    private val exchangeRateManager: ExchangeRateManager by inject()
    private val currencyManager: CurrencyManager by inject()
    private val economyManager: EconomyManager by inject()
    private val accountManager: AccountManager by inject()

    private fun createAccount(name: String): UUID {
        val uuid = UUID.randomUUID()
        return accountManager.getOrCreateAccount(uuid, name).getOrNull()!!.accountId
    }

    // 通貨名は大文字小文字を区別せず一意にする必要があるため、テストごとに異なる名前で作成する
    private fun createSecondCurrency(): Int {
        val currency =
            currencyManager
                .createCurrency(
                    "USD${UUID.randomUUID().toString().take(8)}",
                    "$",
                    "%amount% USD",
                    2,
                    "Dollars",
                ).getOrNull()!!
        return currency.id
    }

    @Test
    @DisplayName("Set and get exchange rate")
    fun setAndGetRate() {
        val usdId = createSecondCurrency()
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.0067"))

        val result = exchangeRateManager.getRate(1, usdId)
        assertTrue(result.isRight())
        assertEquals(BigDecimal("0.00670000"), result.getOrNull())
    }

    @Test
    @DisplayName("Set rate with zero value returns error")
    fun setRateZeroReturnsError() {
        val usdId = createSecondCurrency()
        val result = exchangeRateManager.setRate(1, usdId, BigDecimal.ZERO)
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("Set rate for same currency returns error")
    fun setRateSameCurrencyReturnsError() {
        val result = exchangeRateManager.setRate(1, 1, BigDecimal("1.0"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }

    @Test
    @DisplayName("Get rate for nonexistent pair returns error")
    fun getRateNonexistentPairReturnsError() {
        val result = exchangeRateManager.getRate(1, 9999)
        assertTrue(result.isLeft())
    }

    @Test
    @DisplayName("Delete removes a configured rate")
    fun deleteRateRemovesRate() {
        val usdId = createSecondCurrency()
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.0067"))

        assertTrue(exchangeRateManager.deleteRate(1, usdId).isRight())
        // 削除後は取得できない
        assertTrue(exchangeRateManager.getRate(1, usdId).isLeft())
    }

    @Test
    @DisplayName("Delete for nonexistent pair returns not found")
    fun deleteRateNonexistentPairReturnsNotFound() {
        val result = exchangeRateManager.deleteRate(1, 9999)
        assertTrue(result.leftOrNull() is KerriaError.CurrencyNotFound)
    }

    @Test
    @DisplayName("Get all rates returns configured pairs")
    fun getAllRatesReturnsConfiguredPairs() {
        val usdId = createSecondCurrency()
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.0067"))

        val result = exchangeRateManager.getAllRates()
        assertTrue(result.isRight())
        val rates = result.getOrNull()!!
        // 設定した JPY -> USD のペアが含まれることを確認する
        assertTrue(rates.any { it.fromCurrencyId == 1 && it.toCurrencyId == usdId })
    }

    @Test
    @DisplayName("Convert currency between accounts")
    fun convertCurrency() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("Converter")

        // JPY を 10000 入金、レートを 0.01 (1 JPY = 0.01 USD) に設定
        economyManager.deposit(accountId, 1, BigDecimal("10000"))
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.01"))

        val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("5000"))
        assertTrue(result.isRight())
        assertEquals(BigDecimal("50.00"), result.getOrNull())

        // 残高を確認
        val jpyBalance = accountManager.getBalance(accountId, 1).getOrNull()!!
        val usdBalance = accountManager.getBalance(accountId, usdId).getOrNull()!!
        assertEquals(BigDecimal("5000.0000"), jpyBalance)
        assertEquals(BigDecimal("50.0000"), usdBalance)
    }

    @Test
    @DisplayName("Convert with insufficient balance returns error")
    fun convertInsufficientBalanceReturnsError() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("PoorConverter")
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.01"))

        val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("5000"))
        assertTrue(result.isLeft())
    }

    @Test
    @DisplayName("Convert to same currency returns error")
    fun convertSameCurrencyReturnsError() {
        val accountId = createAccount("SameConvert")
        val result = exchangeRateManager.convert(accountId, 1, 1, BigDecimal("100"))
        assertTrue(result.isLeft())
    }

    @Test
    @DisplayName("Cancelled convert event rolls back both balances")
    fun cancelledConvertRollsBack() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("CancelConvert")

        economyManager.deposit(accountId, 1, BigDecimal("10000"))
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.01"))

        // CONVERT イベントをキャンセルするリスナーを登録し、変換を失敗させる
        val listener =
            object : Listener {
                @EventHandler
                fun onConvert(event: KerriaTransactionEvent) {
                    if (event.type == KerriaTransactionEvent.TransactionType.CONVERT) {
                        event.isCancelled = true
                    }
                }
            }
        KerriaTest.server.pluginManager.registerEvents(listener, KerriaTest.plugin)
        try {
            val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("5000"))
            assertTrue(result.isLeft())
        } finally {
            HandlerList.unregisterAll(listener)
        }

        // 出金・入金いずれも確定していないことを確認する（資金消失が起きない）。
        // 残高行が作られていない場合はスケール0で返るため、値の比較で検証する。
        val jpyBalance = accountManager.getBalance(accountId, 1).getOrNull()!!
        val usdBalance = accountManager.getBalance(accountId, usdId).getOrNull()!!
        assertEquals(0, jpyBalance.compareTo(BigDecimal("10000")))
        assertEquals(0, usdBalance.compareTo(BigDecimal.ZERO))
    }

    @Test
    @DisplayName("Convert without a configured rate returns CurrencyNotFound from getRate")
    fun convertWithoutRateReturnsNotFound() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("NoRateConverter")
        economyManager.deposit(accountId, 1, BigDecimal("10000"))

        val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("100"))
        // getRate のエラーがそのまま返る
        assertTrue(result.leftOrNull() is KerriaError.CurrencyNotFound)
    }

    @Test
    @DisplayName("Successful convert fires completed event for each currency")
    fun convertFiresCompletedEventPerCurrency() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("CompletedConverter")

        economyManager.deposit(accountId, 1, BigDecimal("10000"))
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.01"))

        val events = mutableListOf<KerriaTransactionCompletedEvent>()
        val listener =
            object : Listener {
                @EventHandler
                fun onCompleted(event: KerriaTransactionCompletedEvent) {
                    events.add(event)
                }
            }
        KerriaTest.server.pluginManager.registerEvents(listener, KerriaTest.plugin)
        try {
            val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("5000"))
            assertTrue(result.isRight())
        } finally {
            HandlerList.unregisterAll(listener)
        }

        // 変換元・変換先の通貨ごとに 1 回ずつ発火し、確定後残高を持つ
        assertEquals(2, events.size)
        assertTrue(events.all { it.type == KerriaTransactionEvent.TransactionType.CONVERT })
        val fromEvent = events.single { it.currencyId == 1 }
        val toEvent = events.single { it.currencyId == usdId }
        assertEquals(0, fromEvent.amount.compareTo(BigDecimal("5000")))
        assertEquals(0, fromEvent.toBalance.compareTo(BigDecimal("5000")))
        assertEquals(0, toEvent.amount.compareTo(BigDecimal("50")))
        assertEquals(0, toEvent.toBalance.compareTo(BigDecimal("50")))
    }

    private fun createCurrency(
        prefix: String,
        digits: Int,
    ): Int {
        val name = "$prefix${UUID.randomUUID().toString().take(8)}"
        return currencyManager.createCurrency(name, prefix, "%amount% $name", digits, name).getOrNull()!!.id
    }

    private fun balanceOf(
        accountId: UUID,
        currencyId: Int,
    ): BigDecimal = accountManager.getBalance(accountId, currencyId).getOrNull()!!

    @Test
    @DisplayName("Convert that rounds to zero in the target currency is rejected without debiting")
    fun convertRoundingToZeroIsRejected() {
        val twoDigits = createCurrency("A", 2)
        val zeroDigits = createCurrency("B", 0)
        val accountId = createAccount("ZeroConverter")
        economyManager.deposit(accountId, twoDigits, BigDecimal("10"))
        exchangeRateManager.setRate(twoDigits, zeroDigits, BigDecimal("1"))

        // 0.5 は変換先（0 桁）で 0 に切り捨てられるため拒否される（以前は四捨五入で 1 になっていた）
        val result = exchangeRateManager.convert(accountId, twoDigits, zeroDigits, BigDecimal("0.5"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, balanceOf(accountId, twoDigits).compareTo(BigDecimal("10")))
        assertEquals(0, balanceOf(accountId, zeroDigits).compareTo(BigDecimal.ZERO))
    }

    @Test
    @DisplayName("Convert of 0.005 between two-digit currencies is rejected")
    fun convertSubUnitBetweenTwoDigitCurrenciesIsRejected() {
        val from = createCurrency("C", 2)
        val to = createCurrency("D", 2)
        val accountId = createAccount("SubUnitConverter")
        economyManager.deposit(accountId, from, BigDecimal("1"))
        exchangeRateManager.setRate(from, to, BigDecimal("1"))

        val result = exchangeRateManager.convert(accountId, from, to, BigDecimal("0.005"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, balanceOf(accountId, from).compareTo(BigDecimal("1")))
    }

    @Test
    @DisplayName("Converted amount is truncated, never rounded up")
    fun convertTruncatesConvertedAmount() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("TruncConverter")
        economyManager.deposit(accountId, 1, BigDecimal("10"))
        exchangeRateManager.setRate(1, usdId, BigDecimal("0.6667"))

        // 1 * 0.6667 = 0.6667 → 2 桁で切り捨てて 0.66（四捨五入なら 0.67）
        val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("1"))
        assertEquals(0, result.getOrNull()!!.compareTo(BigDecimal("0.66")))
        assertEquals(0, balanceOf(accountId, usdId).compareTo(BigDecimal("0.66")))
        assertEquals(0, balanceOf(accountId, 1).compareTo(BigDecimal("9")))
    }

    @Test
    @DisplayName("Converting back and forth never increases the total balance")
    fun convertCycleDoesNotCreateMoney() {
        val a = createCurrency("E", 2)
        val b = createCurrency("F", 0)
        val accountId = createAccount("CycleConverter")
        economyManager.deposit(accountId, a, BigDecimal("10"))
        exchangeRateManager.setRate(a, b, BigDecimal("1"))
        exchangeRateManager.setRate(b, a, BigDecimal("1"))

        // 1.5 A → 1 B（端数は切り捨て）→ 1 A
        exchangeRateManager.convert(accountId, a, b, BigDecimal("1.5"))
        exchangeRateManager.convert(accountId, b, a, BigDecimal("1"))

        val total = balanceOf(accountId, a).add(balanceOf(accountId, b))
        assertTrue(total <= BigDecimal("10"))
    }

    @Test
    @DisplayName("Convert input below the DB scale is rejected")
    fun convertInputBelowDbScaleIsRejected() {
        val usdId = createSecondCurrency()
        val accountId = createAccount("TinyConverter")
        economyManager.deposit(accountId, 1, BigDecimal("10"))
        exchangeRateManager.setRate(1, usdId, BigDecimal("1000"))

        val result = exchangeRateManager.convert(accountId, 1, usdId, BigDecimal("0.00001"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, balanceOf(accountId, 1).compareTo(BigDecimal("10")))
    }

    @Test
    @DisplayName("Set rate rejects rates that round to zero at the DB scale")
    fun setRateTooSmallReturnsError() {
        val usdId = createSecondCurrency()
        val result = exchangeRateManager.setRate(1, usdId, BigDecimal("0.000000001"))
        assertTrue(result.leftOrNull() is KerriaError.InvalidAmount)
    }
}
