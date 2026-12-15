package party.morino.kerria.paper.integration.placeholder

import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import org.mockbukkit.mockbukkit.ServerMock
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.currency.Currency
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.common.placeholder.BalancePlaceholderFormatter
import party.morino.kerria.common.placeholder.CachingPlaceholderBalanceSource
import party.morino.kerria.common.placeholder.KerriaPlaceholders
import party.morino.kerria.common.placeholder.PlaceholderBalanceSource
import party.morino.kerria.paper.KerriaTest
import java.math.BigDecimal
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals

/**
 * MiniPlaceholders のプレースホルダー（<kerria_xxx>）のテスト
 */
@ExtendWith(KerriaTest::class)
class KerriaPlaceholdersTest : KoinTest {
    private val server: ServerMock by inject()
    private val accountManager: AccountManager by inject()
    private val economyManager: EconomyManager by inject()

    // MiniPlaceholders へ登録せず、エクスパンションのリゾルバーを直接使って描画する
    private val expansion = KerriaPlaceholders.create(PaperPlaceholderBalanceSource(), "test")

    /** プレイヤーを対象にプレースホルダーを描画し、プレーンテキストで返す */
    private fun render(
        input: String,
        target: net.kyori.adventure.audience.Audience,
        expansion: io.github.miniplaceholders.api.Expansion = this.expansion,
    ): String {
        val resolvers =
            net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(
                expansion.audiencePlaceholders(),
                expansion.globalPlaceholders(),
            )
        return PlainTextComponentSerializer.plainText().serialize(MiniMessage.miniMessage().deserialize(input, target, resolvers))
    }

    @Test
    @DisplayName("Balance placeholders format, strip decimals and accept currency arguments")
    fun balancePlaceholders() {
        val player = server.addPlayer("PlaceholderPlayer")
        val account = accountManager.getOrCreateAccount(player.uniqueId, player.name).getOrNull()!!
        economyManager.deposit(account.accountId, 1, BigDecimal("1234.56"))

        // 通貨フォーマット付き（デフォルト通貨 JPY: "%amount% %plural%"）
        assertEquals("1,234.56 円", render("<kerria_balance>", player))
        // 桁数 0 を指定すると小数点以下を切り捨てて表示する
        assertEquals("1,234 円", render("<kerria_balance:default:0>", player))
        // 通貨は ID・名前でも指定できる
        assertEquals("1234.56", render("<kerria_balance_raw:1>", player))
        assertEquals("1234", render("<kerria_balance_raw:JPY:0>", player))
        // デフォルト通貨の名前
        assertEquals("JPY", render("<kerria_currency_default>", player))
    }

    @Test
    @DisplayName("Players without an account show zero and unknown currencies show nothing")
    fun fallbacks() {
        val player = server.addPlayer("NoAccountPlaceholderPlayer")
        assertEquals("0", render("<kerria_balance_raw:default:0>", player))
        assertEquals("", render("<kerria_balance:UNKNOWN>", player))
    }

    @Test
    @DisplayName("Default display truncates to the currency digits instead of rounding up")
    fun defaultDisplayTruncates() {
        val balance = BigDecimal("9.9999")
        assertEquals("9.99 円", BalancePlaceholderFormatter.formatted(TEST_CURRENCY, balance, null))
        assertEquals("9.99", BalancePlaceholderFormatter.raw(TEST_CURRENCY, balance, null))
        assertEquals("9.9", BalancePlaceholderFormatter.raw(TEST_CURRENCY, balance, 1))
    }

    @Test
    @DisplayName("Balance lookup failures render nothing instead of zero")
    fun failureRendersNothing() {
        val player = server.addPlayer("FailingPlaceholderPlayer")
        val source = FakeSource(balance = null)
        val failing = KerriaPlaceholders.create(source, "test")
        assertEquals("", render("<kerria_balance>", player, failing))
        assertEquals("", render("<kerria_balance_raw>", player, failing))
    }

    @Test
    @DisplayName("Balances and currencies are cached for a short time and the last value survives a failure")
    fun cachesLookups() {
        val player = server.addPlayer("CachedPlaceholderPlayer")
        val source = FakeSource(balance = BigDecimal("100"))
        var now = 0L
        val cached =
            CachingPlaceholderBalanceSource(
                delegate = source,
                balanceTtl = Duration.ofSeconds(1),
                currencyTtl = Duration.ofSeconds(10),
                nanoTime = { now },
            )
        val cachedExpansion = KerriaPlaceholders.create(cached, "test")

        assertEquals("100.00", render("<kerria_balance_raw>", player, cachedExpansion))
        // 期限内の再描画では取得元を呼ばない
        source.balance = BigDecimal("200")
        assertEquals("100.00", render("<kerria_balance_raw>", player, cachedExpansion))
        assertEquals(1, source.balanceCalls)
        assertEquals(1, source.currencyCalls)

        // 残高の期限が切れると再取得する（通貨はまだ期限内）
        now += Duration.ofSeconds(1).toNanos()
        assertEquals("200.00", render("<kerria_balance_raw>", player, cachedExpansion))
        assertEquals(2, source.balanceCalls)
        assertEquals(1, source.currencyCalls)

        // 再取得に失敗した場合は直前の値を表示する
        now += Duration.ofSeconds(1).toNanos()
        source.balance = null
        assertEquals("200.00", render("<kerria_balance_raw>", player, cachedExpansion))
        assertEquals(3, source.balanceCalls)
    }

    /** 呼び出し回数を数える取得元 */
    private class FakeSource(
        var balance: BigDecimal?,
    ) : PlaceholderBalanceSource {
        var balanceCalls = 0
        var currencyCalls = 0

        override fun defaultCurrency(): Currency {
            currencyCalls++
            return TEST_CURRENCY
        }

        override fun currencyById(id: Int): Currency? = defaultCurrency().takeIf { it.id == id }

        override fun currencyByName(name: String): Currency? = defaultCurrency().takeIf { it.name == name }

        override fun balance(
            playerUniqueId: UUID,
            currencyId: Int,
        ): BigDecimal? {
            balanceCalls++
            return balance
        }
    }

    private companion object {
        val TEST_CURRENCY =
            Currency(
                id = 1,
                name = "JPY",
                plural = "円",
                symbol = "¥",
                format = "%amount% %plural%",
                fractionalDigits = 2,
            )
    }
}
