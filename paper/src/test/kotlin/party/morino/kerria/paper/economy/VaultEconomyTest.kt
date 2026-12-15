package party.morino.kerria.paper.economy

import net.milkbowl.vault.economy.EconomyResponse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.OfflinePlayerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.paper.KerriaTest
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(KerriaTest::class)
class VaultEconomyTest : KoinTest {
    private val server: ServerMock by inject()
    private val accountManager: AccountManager by inject()

    private lateinit var economy: VaultEconomy
    private lateinit var player: PlayerMock

    @BeforeEach
    fun setup() {
        economy = VaultEconomy()
        player = server.addPlayer("VaultTestPlayer")
        // アカウントを作成
        accountManager.getOrCreateAccount(player.uniqueId, player.name)
    }

    @Test
    @DisplayName("getBalance returns 0 for new account")
    fun getBalanceReturnsZero() {
        val balance = economy.getBalance(player)
        assertEquals(0.0, balance)
    }

    @Test
    @DisplayName("depositPlayer increases balance")
    fun depositIncreasesBalance() {
        val response = economy.depositPlayer(player, 1000.0)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type)
        assertEquals(1000.0, economy.getBalance(player))
    }

    @Test
    @DisplayName("withdrawPlayer fails on insufficient funds")
    fun withdrawFailsOnInsufficientFunds() {
        val response = economy.withdrawPlayer(player, 100.0)
        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type)
    }

    @Test
    @DisplayName("Bank support is enabled and bank operations work")
    fun bankOperationsWork() {
        assertTrue(economy.hasBankSupport())

        // プレイヤーを所有者に銀行を作成する
        val create = economy.createBank("VaultBank", player.name)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, create.type)

        // 入金して残高を確認する
        val deposit = economy.bankDeposit("VaultBank", 500.0)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, deposit.type)
        assertEquals(500.0, economy.bankBalance("VaultBank").balance)

        // 所有者判定と一覧を確認する
        assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.isBankOwner("VaultBank", player.name).type)
        assertTrue(economy.getBanks().contains("VaultBank"))
    }

    @Test
    @DisplayName("Deposit then withdraw succeeds with sufficient funds")
    fun depositThenWithdrawSucceeds() {
        economy.depositPlayer(player, 500.0)
        val response = economy.withdrawPlayer(player, 200.0)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type)
        assertEquals(300.0, economy.getBalance(player))
    }

    @Test
    @DisplayName("OfflinePlayer overloads of has and hasAccount resolve by UUID")
    fun offlinePlayerOverloadsResolveByUuid() {
        // サーバーに登録されていない（キャッシュにない）オフラインプレイヤーを用意する
        val offline = OfflinePlayerMock(UUID.randomUUID(), "UncachedVaultPlayer")
        accountManager.getOrCreateAccount(offline.uniqueId, offline.name!!)
        economy.depositPlayer(offline, 100.0)

        assertTrue(economy.hasAccount(offline))
        assertTrue(economy.hasAccount(offline, "world"))
        assertTrue(economy.has(offline, 50.0))
        assertTrue(economy.has(offline, "world", 100.0))
        assertFalse(economy.has(offline, 150.0))
    }

    @Test
    @DisplayName("OfflinePlayer overloads of bank methods resolve by UUID")
    fun bankOfflinePlayerOverloadsResolveByUuid() {
        val offline = OfflinePlayerMock(UUID.randomUUID(), "UncachedBankOwner")
        accountManager.getOrCreateAccount(offline.uniqueId, offline.name!!)

        assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.createBank("OfflineBank", offline).type)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.isBankOwner("OfflineBank", offline).type)
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.isBankOwner("OfflineBank", player).type)
    }

    @Test
    @DisplayName("Non-finite amounts return FAILURE instead of throwing")
    fun nonFiniteAmountsFail() {
        economy.createBank("NonFiniteBank", player.name)
        for (amount in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.depositPlayer(player, amount).type)
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.withdrawPlayer(player, amount).type)
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.depositPlayer(player.name, amount).type)
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.withdrawPlayer(player.name, amount).type)
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankDeposit("NonFiniteBank", amount).type)
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankWithdraw("NonFiniteBank", amount).type)
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("NonFiniteBank", amount).type)
            assertEquals(amount.toString(), economy.format(amount))
        }
        assertEquals(0.0, economy.getBalance(player))
    }

    @Test
    @DisplayName("Balances are truncated, so has() never promises more than withdraw can take")
    fun balancesAreTruncatedForHas() {
        // デフォルト通貨（JPY）は小数 2 桁。9.995 は表示上 9.99 になる（四捨五入の 10.00 にはならない）
        val deposit = economy.depositPlayer(player, 9.995)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, deposit.type)
        assertEquals(9.99, deposit.balance)
        assertEquals(9.99, economy.getBalance(player))

        assertFalse(economy.has(player, 10.0))
        assertTrue(economy.has(player, 9.995))
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.withdrawPlayer(player, 10.0).type)
    }

    @Test
    @DisplayName("Double dust from Vault amounts is truncated to the DB scale")
    fun doubleDustIsTruncated() {
        // 0.1 + 0.2 = 0.30000000000000004 は 0.3 として入金される
        val response = economy.depositPlayer(player, 0.1 + 0.2)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type)
        assertEquals(0.3, response.amount)
        assertEquals(0.3, economy.getBalance(player))
    }

    @Test
    @DisplayName("Amounts below the DB scale fail through Vault")
    fun tinyAmountsFail() {
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.depositPlayer(player, 0.00001).type)
        assertEquals(0.0, economy.getBalance(player))
    }

    @Test
    @DisplayName("bankHas compares against the actual bank balance")
    fun bankHasComparesActualBalance() {
        economy.createBank("TruncBank", player.name)
        economy.bankDeposit("TruncBank", 9.995)

        assertEquals(9.99, economy.bankBalance("TruncBank").balance)
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("TruncBank", 10.0).type)
        assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.bankHas("TruncBank", 9.995).type)
    }
}
