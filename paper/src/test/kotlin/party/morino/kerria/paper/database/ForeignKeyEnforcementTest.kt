package party.morino.kerria.paper.database

import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.koin.test.KoinTest
import org.koin.test.inject
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.paper.KerriaTest
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFails

/**
 * SQLite 接続で外部キー制約が強制されていることのテスト
 *
 * テスト用のプラグインは既定の SQLite モードで [party.morino.kerria.common.database.DatabaseInitializer] から接続する。
 */
@ExtendWith(KerriaTest::class)
class ForeignKeyEnforcementTest : KoinTest {
    private val accountManager: AccountManager by inject()
    private val accountRepository: AccountRepository by inject()

    @Test
    @DisplayName("SQLite connections enable foreign key enforcement")
    fun foreignKeysPragmaIsOn() {
        // 接続ごとの設定のため、複数のトランザクション（= 接続）で確認する
        repeat(3) {
            val enabled =
                transaction {
                    exec("PRAGMA foreign_keys", emptyList(), StatementType.SELECT) { rs ->
                        if (rs.next()) rs.getInt(1) else 0
                    }
                }
            assertEquals(1, enabled)
        }
    }

    @Test
    @DisplayName("Inserting a balance row for a missing currency fails like on PostgreSQL")
    fun orphanBalanceRowIsRejected() {
        val accountId = accountManager.getOrCreateAccount(UUID.randomUUID(), "FkPlayer").getOrNull()!!.accountId
        // INSERT OR IGNORE でも外部キー違反は無視されない
        assertFails {
            transaction { accountRepository.ensureBalanceRow(accountId, 999_999) }
        }
    }
}
