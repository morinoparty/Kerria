package party.morino.kerria.paper.account

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.account.BankManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.log.LogManager
import party.morino.kerria.common.database.repository.AccountRepository
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(party.morino.kerria.paper.KerriaTest::class)
class BankManagerImplTest : KoinTest {
    private val bankManager: BankManager by inject()
    private val accountManager: AccountManager by inject()
    private val logManager: LogManager by inject()
    private val accountRepository: AccountRepository by inject()

    // テスト間の衝突を避けるため一意な銀行名を生成する
    private fun uniqueName(prefix: String): String = "$prefix-${UUID.randomUUID()}"

    @Test
    @DisplayName("Create, get and delete a bank")
    fun createGetDelete() {
        val name = uniqueName("guild")
        val owner = UUID.randomUUID()

        val created = bankManager.createBank(name, owner)
        assertTrue(created.isRight())
        assertEquals(owner, created.getOrNull()!!.ownerUuid)

        assertTrue(bankManager.getBank(name).isRight())

        assertTrue(bankManager.deleteBank(name).isRight())
        val afterDelete = bankManager.getBank(name)
        assertTrue(afterDelete.isLeft())
        assertTrue(afterDelete.leftOrNull() is KerriaError.BankNotFound)
    }

    @Test
    @DisplayName("Creating a bank with a duplicate name fails")
    fun duplicateNameFails() {
        val name = uniqueName("town")
        bankManager.createBank(name, UUID.randomUUID())

        val second = bankManager.createBank(name, UUID.randomUUID())
        assertTrue(second.isLeft())
        assertTrue(second.leftOrNull() is KerriaError.BankAlreadyExists)
    }

    @Test
    @DisplayName("Deposit and withdraw adjust the bank balance")
    fun depositWithdraw() {
        val name = uniqueName("vault")
        bankManager.createBank(name, UUID.randomUUID())

        bankManager.deposit(name, 1, BigDecimal("1000"))
        bankManager.withdraw(name, 1, BigDecimal("400"))

        val balance = bankManager.bankBalance(name, 1).getOrNull()!!
        assertEquals(0, balance.compareTo(BigDecimal("600")))
    }

    @Test
    @DisplayName("Withdraw beyond balance returns insufficient funds")
    fun withdrawInsufficient() {
        val name = uniqueName("poor")
        bankManager.createBank(name, UUID.randomUUID())

        val result = bankManager.withdraw(name, 1, BigDecimal("100"))
        assertTrue(result.isLeft())
        assertTrue(result.leftOrNull() is KerriaError.InsufficientBalance)
    }

    @Test
    @DisplayName("Owner and member checks reflect membership")
    fun ownerAndMember() {
        val name = uniqueName("club")
        val owner = UUID.randomUUID()
        val member = UUID.randomUUID()
        val stranger = UUID.randomUUID()
        bankManager.createBank(name, owner)

        assertTrue(bankManager.isOwner(name, owner).getOrNull()!!)
        assertTrue(bankManager.isMember(name, owner).getOrNull()!!)

        bankManager.addMember(name, member)
        assertTrue(bankManager.isMember(name, member).getOrNull()!!)
        assertFalse(bankManager.isOwner(name, member).getOrNull()!!)

        assertFalse(bankManager.isMember(name, stranger).getOrNull()!!)
    }

    @Test
    @DisplayName("Operations on an unknown bank return BankNotFound")
    fun unknownBank() {
        val missing = uniqueName("ghost")
        assertTrue(bankManager.bankBalance(missing, 1).leftOrNull() is KerriaError.BankNotFound)
        assertTrue(bankManager.deposit(missing, 1, BigDecimal("10")).leftOrNull() is KerriaError.BankNotFound)
        assertTrue(bankManager.isOwner(missing, UUID.randomUUID()).leftOrNull() is KerriaError.BankNotFound)
    }

    @Test
    @DisplayName("Bank deposit truncates to the DB scale and rejects amounts that become zero")
    fun bankDepositTruncatesToDbScale() {
        val name = uniqueName("scale")
        bankManager.createBank(name, UUID.randomUUID())

        assertTrue(bankManager.deposit(name, 1, BigDecimal("0.00001")).leftOrNull() is KerriaError.InvalidAmount)
        val deposited = bankManager.deposit(name, 1, BigDecimal("1.23456")).getOrNull()!!
        assertEquals(0, deposited.compareTo(BigDecimal("1.2345")))
        assertTrue(bankManager.withdraw(name, 1, BigDecimal("0.00009")).leftOrNull() is KerriaError.InvalidAmount)
        assertEquals(0, bankManager.bankBalance(name, 1).getOrNull()!!.compareTo(BigDecimal("1.2345")))
    }

    @Test
    @DisplayName("Deleting a bank with transaction history keeps the history and frees the name")
    fun deleteBankWithHistory() {
        val name = uniqueName("history")
        val oldId = bankManager.createBank(name, UUID.randomUUID()).getOrNull()!!.accountId
        assertTrue(bankManager.deposit(name, 1, BigDecimal("100")).isRight())

        // 取引ログが参照していても（外部キー有効でも）削除できる
        val deleted = bankManager.deleteBank(name)
        assertTrue(deleted.isRight(), deleted.toString())
        assertTrue(bankManager.getBank(name).leftOrNull() is KerriaError.BankNotFound)
        assertTrue(bankManager.listBanks().getOrNull()!!.none { it.accountId == oldId })

        // 取引履歴は残り、アカウント行は名前を消した墓標として残る
        assertTrue(logManager.getTransactionHistory(oldId).getOrNull()!!.isNotEmpty())
        val tombstone = transaction { accountRepository.findById(oldId) }
        assertNotNull(tombstone)
        assertNull(tombstone.name)
        assertEquals(0, accountManager.getBalance(oldId, 1).getOrNull()!!.compareTo(BigDecimal.ZERO))

        // 同じ名前で新しい銀行を作り直せる
        val recreated = bankManager.createBank(name, UUID.randomUUID())
        assertTrue(recreated.isRight(), recreated.toString())
        assertNotEquals(oldId, recreated.getOrNull()!!.accountId)
        assertEquals(0, bankManager.bankBalance(name, 1).getOrNull()!!.compareTo(BigDecimal.ZERO))
    }

    @Test
    @DisplayName("Deleting a bank without transaction history removes its account row")
    fun deleteBankWithoutHistory() {
        val name = uniqueName("empty")
        val bank = bankManager.createBank(name, UUID.randomUUID()).getOrNull()!!
        bankManager.addMember(name, UUID.randomUUID())

        assertTrue(bankManager.deleteBank(name).isRight())
        assertNull(transaction { accountRepository.findById(bank.accountId) })
        assertTrue(bankManager.deleteBank(name).leftOrNull() is KerriaError.BankNotFound)
    }

    @Test
    @DisplayName("Removing a member succeeds only for an existing non-owner member")
    fun removeMemberResults() {
        val name = uniqueName("members")
        val owner = UUID.randomUUID()
        val member = UUID.randomUUID()
        bankManager.createBank(name, owner)
        bankManager.addMember(name, member)

        assertTrue(bankManager.removeMember(name, member).isRight())
        assertFalse(bankManager.isMember(name, member).getOrNull()!!)

        // 既に削除済み・メンバーでないプレイヤーはエラーになる
        assertTrue(bankManager.removeMember(name, member).isLeft())
        assertTrue(bankManager.removeMember(name, UUID.randomUUID()).isLeft())

        // 所有者は削除できず、所有者のまま残る
        assertTrue(bankManager.removeMember(name, owner).isLeft())
        assertTrue(bankManager.isOwner(name, owner).getOrNull()!!)

        assertTrue(bankManager.removeMember(uniqueName("missing"), member).leftOrNull() is KerriaError.BankNotFound)
    }
}
