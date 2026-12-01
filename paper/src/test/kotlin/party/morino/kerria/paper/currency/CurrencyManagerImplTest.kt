package party.morino.kerria.paper.currency

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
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
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.paper.KerriaTest
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@ExtendWith(KerriaTest::class)
class CurrencyManagerImplTest : KoinTest {
    private val currencyManager: CurrencyManager by inject()
    private val accountManager: AccountManager by inject()
    private val economyManager: EconomyManager by inject()
    private val exchangeRateManager: ExchangeRateManager by inject()
    private val accountRepository: AccountRepository by inject()

    // テスト間で名前が衝突しないよう一意な通貨を作成する
    private fun createUniqueCurrency(prefix: String): Int {
        val name = "$prefix${UUID.randomUUID().toString().take(8)}"
        return currencyManager.createCurrency(name, prefix, "%amount% $name", 2, name).getOrNull()!!.id
    }

    private fun createAccount(name: String): UUID = accountManager.getOrCreateAccount(UUID.randomUUID(), name).getOrNull()!!.accountId

    @Test
    @DisplayName("Default currency exists on startup")
    fun defaultCurrencyExists() {
        val result = currencyManager.getDefaultCurrency()
        assertTrue(result.isRight())
        assertEquals("JPY", result.getOrNull()!!.name)
    }

    @Test
    @DisplayName("Get currency by nonexistent ID returns error")
    fun getCurrencyNonexistentIdReturnsError() {
        val result = currencyManager.getCurrency(9999)
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.CurrencyNotFound)
    }

    @Test
    @DisplayName("Create and retrieve currency")
    fun createAndRetrieveCurrency() {
        val created =
            currencyManager.createCurrency(
                "EUR",
                "€",
                "%amount% EUR",
                2,
                "Euros",
            )
        assertTrue(created.isRight())
        val currency = created.getOrNull()!!
        assertEquals("EUR", currency.name)
        assertEquals("€", currency.symbol)

        val retrieved = currencyManager.getCurrency(currency.id)
        assertTrue(retrieved.isRight())
        assertEquals("EUR", retrieved.getOrNull()!!.name)
    }

    @Test
    @DisplayName("Get all currencies includes default")
    fun getAllCurrenciesIncludesDefault() {
        val result = currencyManager.getAllCurrencies()
        assertTrue(result.isRight())
        val currencies = result.getOrNull()!!
        assertTrue(currencies.any { it.name == "JPY" })
    }

    @Test
    @DisplayName("Get currency by name")
    fun getCurrencyByName() {
        val result = currencyManager.getCurrencyByName("JPY")
        assertTrue(result.isRight())
        assertEquals("JPY", result.getOrNull()!!.name)
    }

    @Test
    @DisplayName("Get currency by nonexistent name returns error")
    fun getCurrencyByNonexistentNameReturnsError() {
        val result = currencyManager.getCurrencyByName("NONEXISTENT")
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.CurrencyNotFound)
    }

    @Test
    @DisplayName("Delete default currency returns error")
    fun deleteDefaultCurrencyReturnsError() {
        val result = currencyManager.deleteCurrency(1)
        assertTrue(result.isLeft())
    }

    @Test
    @DisplayName("Delete nonexistent currency returns error")
    fun deleteNonexistentCurrencyReturnsError() {
        val result = currencyManager.deleteCurrency(9999)
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.CurrencyNotFound)
    }

    @Test
    @DisplayName("Created currency formats amount with grouping")
    fun createdCurrencyFormatsWithGrouping() {
        val created =
            currencyManager.createCurrency(
                "USD",
                "$",
                "%symbol%%amount%",
                2,
                "Dollars",
            )
        assertTrue(created.isRight())
        // 桁区切りが適用され、記号が接頭辞として表示されることを確認する
        assertEquals("$1,234.56", created.getOrNull()!!.format(java.math.BigDecimal("1234.56")))
    }

    @Test
    @DisplayName("Update currency persists new values")
    fun updateCurrencyPersistsNewValues() {
        val created =
            currencyManager
                .createCurrency(
                    "AUD",
                    "$",
                    "%amount% AUD",
                    2,
                    "Dollars",
                ).getOrNull()!!

        // 記号と小数桁数を変更して更新する
        val updated =
            currencyManager.updateCurrency(
                created.copy(symbol = "A$", fractionalDigits = 0),
            )
        assertTrue(updated.isRight())

        val retrieved = currencyManager.getCurrency(created.id).getOrNull()!!
        assertEquals("A$", retrieved.symbol)
        assertEquals(0, retrieved.fractionalDigits)
    }

    @Test
    @DisplayName("Update currency to existing name returns error")
    fun updateCurrencyDuplicateNameReturnsError() {
        val created =
            currencyManager
                .createCurrency(
                    "CHF",
                    "Fr",
                    "%amount% CHF",
                    2,
                    "Francs",
                ).getOrNull()!!

        // 既存のデフォルト通貨 JPY と同名に変更しようとすると失敗する
        val result = currencyManager.updateCurrency(created.copy(name = "JPY"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.CurrencyAlreadyExists)
    }

    @Test
    @DisplayName("Create and delete currency")
    fun createAndDeleteCurrency() {
        val created =
            currencyManager.createCurrency(
                "GBP",
                "£",
                "%amount% GBP",
                2,
                "Pounds",
            )
        assertTrue(created.isRight())
        val currencyId = created.getOrNull()!!.id

        val deleted = currencyManager.deleteCurrency(currencyId)
        assertTrue(deleted.isRight())

        val retrieved = currencyManager.getCurrency(currencyId)
        assertTrue(retrieved.isLeft())
    }

    @Test
    @DisplayName("Create currency rejects fractional digits outside 0..4")
    fun createCurrencyRejectsOutOfRangeDigits() {
        for (digits in listOf(-1, 5, 8)) {
            val result =
                currencyManager.createCurrency(
                    "BadDigits$digits",
                    "B",
                    "%amount% B",
                    digits,
                    "Bads",
                )
            assertTrue(result.leftOrNull() is KerriaError.InvalidAmount, "digits=$digits")
        }
        // 上限の 4 桁は作成できる
        assertTrue(currencyManager.createCurrency("FourDigits", "F", "%amount% F", 4, "Fours").isRight())
    }

    @Test
    @DisplayName("Update currency rejects fractional digits outside 0..4")
    fun updateCurrencyRejectsOutOfRangeDigits() {
        val created =
            currencyManager
                .createCurrency(
                    "NZD",
                    "$",
                    "%amount% NZD",
                    2,
                    "Dollars",
                ).getOrNull()!!

        for (digits in listOf(5, -1)) {
            val result = currencyManager.updateCurrency(created.copy(fractionalDigits = digits))
            assertTrue(result.leftOrNull() is KerriaError.InvalidAmount, "digits=$digits")
        }
        // 変更は保存されていない
        assertEquals(2, currencyManager.getCurrency(created.id).getOrNull()!!.fractionalDigits)
    }

    @Test
    @DisplayName("Create currency rejects a name that differs only in case")
    fun createCurrencyRejectsCaseInsensitiveDuplicate() {
        assertTrue(currencyManager.createCurrency("Gold", "G", "%amount% Gold", 0, "Golds").isRight())

        val lower = currencyManager.createCurrency("gold", "g", "%amount% gold", 0, "golds")
        assertTrue(lower.leftOrNull() is KerriaError.CurrencyAlreadyExists, lower.toString())
        // 起動時に作成されるデフォルト通貨 JPY とも衝突する
        val jpy = currencyManager.createCurrency("jpy", "Y", "%amount% jpy", 0, "jpy")
        assertTrue(jpy.leftOrNull() is KerriaError.CurrencyAlreadyExists, jpy.toString())
    }

    @Test
    @DisplayName("Update currency rejects another currency's name in different case but allows renaming its own case")
    fun updateCurrencyCaseInsensitiveDuplicate() {
        val created = currencyManager.createCurrency("Silver", "S", "%amount% Silver", 0, "Silvers").getOrNull()!!

        val clash = currencyManager.updateCurrency(created.copy(name = "Jpy"))
        assertTrue(clash.leftOrNull() is KerriaError.CurrencyAlreadyExists, clash.toString())
        // 自分自身の名前の大文字小文字だけを変えるのは許可する
        assertTrue(currencyManager.updateCurrency(created.copy(name = "SILVER")).isRight())
        assertEquals("SILVER", currencyManager.getCurrency(created.id).getOrNull()!!.name)
    }

    @Test
    @DisplayName("Delete currency is refused while an account holds a balance and keeps its exchange rates")
    fun deleteCurrencyWithBalanceIsRefused() {
        val currencyId = createUniqueCurrency("Held")
        assertTrue(exchangeRateManager.setRate(1, currencyId, BigDecimal("2")).isRight())
        val accountId = createAccount("CurrencyHolder")
        assertTrue(economyManager.deposit(accountId, currencyId, BigDecimal("10")).isRight())

        val result = currencyManager.deleteCurrency(currencyId)
        assertTrue(result.leftOrNull() is KerriaError.UnexpectedError, result.toString())

        // 何も削除されていない
        assertTrue(currencyManager.getCurrency(currencyId).isRight())
        assertTrue(exchangeRateManager.getRate(1, currencyId).isRight())
        assertEquals(0, accountManager.getBalance(accountId, currencyId).getOrNull()!!.compareTo(BigDecimal("10")))
    }

    @Test
    @DisplayName("Delete currency is refused while transaction logs reference it even if every balance is zero")
    fun deleteCurrencyWithLogsIsRefused() {
        val currencyId = createUniqueCurrency("Logged")
        val accountId = createAccount("CurrencyLogger")
        assertTrue(economyManager.deposit(accountId, currencyId, BigDecimal("5")).isRight())
        assertTrue(economyManager.withdraw(accountId, currencyId, BigDecimal("5")).isRight())

        val result = currencyManager.deleteCurrency(currencyId)
        assertTrue(result.leftOrNull() is KerriaError.UnexpectedError, result.toString())
        assertTrue(currencyManager.getCurrency(currencyId).isRight())
    }

    @Test
    @DisplayName("Delete currency removes its exchange rates and zero balance rows")
    fun deleteCurrencyCascadesRatesAndZeroBalances() {
        val currencyId = createUniqueCurrency("Unused")
        assertTrue(exchangeRateManager.setRate(1, currencyId, BigDecimal("3")).isRight())
        assertTrue(exchangeRateManager.setRate(currencyId, 1, BigDecimal("0.5")).isRight())
        val accountId = createAccount("ZeroHolder")
        // 取引ログを伴わない残高 0 の残高行を用意する
        transaction { accountRepository.ensureBalanceRow(accountId, currencyId) }

        val result = currencyManager.deleteCurrency(currencyId)
        assertTrue(result.isRight(), result.toString())

        assertTrue(currencyManager.getCurrency(currencyId).leftOrNull() is KerriaError.CurrencyNotFound)
        val rates = exchangeRateManager.getAllRates().getOrNull()!!
        assertTrue(rates.none { it.fromCurrencyId == currencyId || it.toCurrencyId == currencyId })
    }
}
