package party.morino.kerria.paper.account

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.account.AccountType
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.files.ConfigManager
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.paper.KerriaTest
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(KerriaTest::class)
class AccountManagerImplTest : KoinTest {
    private val accountManager: AccountManager by inject()
    private val economyManager: EconomyManager by inject()
    private val configManager: ConfigManager by inject()
    private val accountRepository: AccountRepository by inject()

    @Test
    @DisplayName("Create and retrieve player account")
    fun createAndRetrieveAccount() {
        val uuid = UUID.randomUUID()
        val result = accountManager.getOrCreateAccount(uuid, "TestPlayer")
        assertTrue(result.isRight())
        val account = result.getOrNull()!!
        assertEquals("TestPlayer", account.name)
    }

    @Test
    @DisplayName("Get balance returns zero for new account")
    fun getBalanceReturnsZero() {
        val uuid = UUID.randomUUID()
        val account = accountManager.getOrCreateAccount(uuid, "ZeroBalancePlayer").getOrNull()!!
        val balance = accountManager.getBalance(account.accountId, 1)
        assertTrue(balance.isRight())
        assertEquals(BigDecimal.ZERO, balance.getOrNull())
    }

    @Test
    @DisplayName("Deposit increases balance correctly")
    fun depositIncreasesBalance() {
        val uuid = UUID.randomUUID()
        val account = accountManager.getOrCreateAccount(uuid, "DepositPlayer").getOrNull()!!
        economyManager.deposit(account.accountId, 1, BigDecimal("500.00"))
        val balance = accountManager.getBalance(account.accountId, 1).getOrNull()!!
        assertEquals(BigDecimal("500.0000"), balance)
    }

    @Test
    @DisplayName("Withdraw fails on insufficient balance")
    fun withdrawFailsOnInsufficientBalance() {
        val uuid = UUID.randomUUID()
        val account = accountManager.getOrCreateAccount(uuid, "PoorPlayer").getOrNull()!!
        val result = economyManager.withdraw(account.accountId, 1, BigDecimal("100.00"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InsufficientBalance)
    }

    @Test
    @DisplayName("Account not found returns error")
    fun accountNotFoundReturnsError() {
        val result = accountManager.getAccount(UUID.randomUUID())
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.AccountNotFound)
    }

    @Test
    @DisplayName("Resolve account by player name is case-insensitive")
    fun getAccountByPlayerNameCaseInsensitive() {
        val uuid = UUID.randomUUID()
        val created = accountManager.getOrCreateAccount(uuid, "OfflineNamer").getOrNull()!!

        // Bukkit のキャッシュに依存せず、名前（大文字小文字を無視）で解決できる
        val result = accountManager.getAccountByPlayerName("offlinenamer")
        assertTrue(result.isRight())
        assertEquals(created.accountId, result.getOrNull()!!.accountId)
    }

    @Test
    @DisplayName("Resolve account by unknown player name returns error")
    fun getAccountByPlayerNameUnknownReturnsError() {
        val result = accountManager.getAccountByPlayerName("NoSuchPlayer")
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.AccountNotFound)
    }

    @Test
    @DisplayName("Concurrent getOrCreateAccount for the same player returns a single account")
    fun concurrentGetOrCreateReturnsSameAccount() {
        val uuid = UUID.randomUUID()
        val executor = Executors.newFixedThreadPool(8)
        val futures =
            (1..16).map {
                executor.submit<UUID?> {
                    accountManager.getOrCreateAccount(uuid, "RacePlayer").getOrNull()?.accountId
                }
            }
        executor.shutdown()
        executor.awaitTermination(60, TimeUnit.SECONDS)
        val ids = futures.map { it.get() }
        // 全ての呼び出しが成功し、同じアカウントを返す
        assertTrue(ids.all { it != null }, ids.toString())
        assertEquals(1, ids.toSet().size)
    }

    @Test
    @DisplayName("Initial balance is granted once in the default currency")
    fun initialBalanceGrantedOnce() {
        val original = configManager.getConfig()
        try {
            val changed =
                original.copy(
                    economy = original.economy.copy(initialBalance = 100.0, defaultCurrencyId = 1),
                )
            assertTrue(configManager.updateConfig(changed).isRight())
            val uuid = UUID.randomUUID()
            val account = accountManager.getOrCreateAccount(uuid, "InitialPlayer").getOrNull()!!
            assertEquals(0, BigDecimal("100").compareTo(accountManager.getBalance(account.accountId, 1).getOrNull()!!))

            // 既存アカウントの再取得では再付与しない
            economyManager.withdraw(account.accountId, 1, BigDecimal("40"))
            accountManager.getOrCreateAccount(uuid, "InitialPlayer").getOrNull()!!
            assertEquals(0, BigDecimal("60").compareTo(accountManager.getBalance(account.accountId, 1).getOrNull()!!))
        } finally {
            configManager.updateConfig(original)
        }
    }

    @Test
    @DisplayName("Unknown default currency skips initial balance without failing account creation")
    fun unknownDefaultCurrencySkipsInitialBalance() {
        val original = configManager.getConfig()
        try {
            val changed =
                original.copy(
                    economy = original.economy.copy(initialBalance = 100.0, defaultCurrencyId = 999_999),
                )
            assertTrue(configManager.updateConfig(changed).isRight())
            val uuid = UUID.randomUUID()
            val result = accountManager.getOrCreateAccount(uuid, "NoCurrencyPlayer")
            assertTrue(result.isRight(), result.toString())
            val account = result.getOrNull()!!
            assertEquals(account.accountId, accountManager.getAccount(uuid).getOrNull()!!.accountId)
            assertEquals(BigDecimal.ZERO, accountManager.getBalance(account.accountId, 999_999).getOrNull())
        } finally {
            configManager.updateConfig(original)
        }
    }

    @Test
    @DisplayName("Rejoining with a new name updates the stored player name")
    fun rejoinUpdatesStoredName() {
        val uuid = UUID.randomUUID()
        val created = accountManager.getOrCreateAccount(uuid, "BeforeRename").getOrNull()!!

        val rejoined = accountManager.getOrCreateAccount(uuid, "AfterRename").getOrNull()!!
        assertEquals(created.accountId, rejoined.accountId)
        assertEquals("AfterRename", rejoined.name)

        // 新しい名前で解決でき、古い名前では解決できない
        assertEquals(created.accountId, accountManager.getAccountByPlayerName("afterrename").getOrNull()?.accountId)
        assertTrue(accountManager.getAccountByPlayerName("BeforeRename").leftOrNull() is KerriaError.AccountNotFound)
    }

    @Test
    @DisplayName("A new player taking a stale name clears the old holder's name")
    fun newPlayerTakingStaleNameClearsOldHolder() {
        val oldUuid = UUID.randomUUID()
        val oldAccount = accountManager.getOrCreateAccount(oldUuid, "StaleHolder").getOrNull()!!

        // 旧所有者が改名して再参加していない状態で、別プレイヤーが同じ名前（大文字小文字違い）で参加する
        val newAccount = accountManager.getOrCreateAccount(UUID.randomUUID(), "staleholder").getOrNull()!!

        assertEquals(newAccount.accountId, accountManager.getAccountByPlayerName("StaleHolder").getOrNull()?.accountId)
        assertNull(accountManager.getAccount(oldUuid).getOrNull()!!.name)
        assertEquals(oldAccount.accountId, accountManager.getAccount(oldUuid).getOrNull()!!.accountId)
    }

    @Test
    @DisplayName("Ambiguous player name lookup is treated as not found")
    fun ambiguousPlayerNameIsNotFound() {
        // 名前の付け替えを経由せずに同名の PLAYER 行を2つ作る（移行前のデータを想定）
        transaction {
            accountRepository.create(UUID.randomUUID(), "DuplicateName")
            accountRepository.create(UUID.randomUUID(), "duplicatename")
        }

        val result = accountManager.getAccountByPlayerName("DuplicateName")
        assertTrue(result.leftOrNull() is KerriaError.AccountNotFound, result.toString())
    }

    @Test
    @DisplayName("Service account lookup does not return a player account with the same name")
    fun serviceAccountDoesNotReturnPlayerAccount() {
        val player = accountManager.getOrCreateAccount(UUID.randomUUID(), "SvcClash").getOrNull()!!

        val result = accountManager.getOrCreateServiceAccount("SvcClash", AccountType.PLUGIN)
        assertTrue(result.leftOrNull() is KerriaError.UnexpectedError, result.toString())
        assertEquals(AccountType.PLAYER, accountManager.getAccount(player.playerUniqueId!!).getOrNull()!!.accountType)
    }

    @Test
    @DisplayName("Service account lookup filters by account type")
    fun serviceAccountFiltersByType() {
        val plugin = accountManager.getOrCreateServiceAccount("TypedService", AccountType.PLUGIN).getOrNull()!!
        assertEquals(AccountType.PLUGIN, plugin.accountType)

        // 同じ種別なら同じアカウントを返す
        val again = accountManager.getOrCreateServiceAccount("TypedService", AccountType.PLUGIN).getOrNull()!!
        assertEquals(plugin.accountId, again.accountId)

        // 別種別で同名のアカウントは返さずエラーにする
        val other = accountManager.getOrCreateServiceAccount("TypedService", AccountType.SYSTEM)
        assertTrue(other.leftOrNull() is KerriaError.UnexpectedError, other.toString())
    }
}
