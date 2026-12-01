package party.morino.kerria.paper.database

import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import party.morino.kerria.api.files.DatabaseConfig
import party.morino.kerria.common.database.DatabaseInitializer
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * DatabaseInitializer の接続モード判定・スキーマ作成のテスト
 */
class DatabaseInitializerTest {
    @Test
    @DisplayName("Unknown database mode throws instead of silently continuing without a database")
    fun unknownModeThrows(
        @TempDir dir: File,
    ) {
        // 不正なモードでは DB に接続せず例外になる（呼び出し側が起動失敗として扱える）
        assertFailsWith<IllegalArgumentException> {
            DatabaseInitializer.connect(DatabaseConfig(mode = "mysql"), dir) {}
        }
    }

    @Test
    @DisplayName("Additive DDL statements are allowed")
    fun additiveStatementsAreAllowed() {
        listOf(
            "CREATE TABLE IF NOT EXISTS currencies (id SERIAL PRIMARY KEY)",
            "CREATE INDEX transaction_logs_created_at ON transaction_logs (created_at)",
            "CREATE UNIQUE INDEX account_balances_unique ON account_balances (account_id, currency_id)",
            "CREATE SEQUENCE IF NOT EXISTS some_seq START WITH 1",
            "ALTER TABLE currencies ADD thousands_separator VARCHAR(8) DEFAULT ',' NOT NULL",
            "ALTER TABLE \"transaction_logs\" ADD COLUMN category TEXT NULL",
            "alter table bank_members add constraint fk_bank_members_account_id__id " +
                "foreign key (account_id) references accounts(id)",
        ).forEach { assertTrue(DatabaseInitializer.isAdditiveStatement(it), it) }
    }

    @Test
    @DisplayName("Destructive or modifying DDL statements are rejected")
    fun destructiveStatementsAreRejected() {
        listOf(
            "ALTER TABLE transaction_logs DROP COLUMN category",
            "ALTER TABLE currencies ALTER COLUMN name TYPE VARCHAR(100)",
            "ALTER TABLE currencies ALTER COLUMN name SET NOT NULL",
            "ALTER TABLE currencies MODIFY COLUMN name VARCHAR(100) NOT NULL",
            "ALTER TABLE currencies DROP CONSTRAINT fk_old",
            "DROP INDEX transaction_logs_created_at",
            "DROP TABLE currencies",
            "DROP SEQUENCE some_seq",
            "ALTER TABLE currencies RENAME COLUMN name TO title",
            "ALTER SEQUENCE some_seq RESTART WITH 1",
        ).forEach { assertFalse(DatabaseInitializer.isAdditiveStatement(it), it) }
    }

    @Test
    @DisplayName("Initialisation keeps unmapped columns, their data and unmapped indices while adding missing columns")
    fun createTablesKeepsUnmappedColumn(
        @TempDir dir: File,
    ) {
        val db = Database.connect("jdbc:sqlite:${dir.resolve("schema.db").absolutePath}", "org.sqlite.JDBC")
        try {
            // 新しいバージョンが追加したカラム（legacy_note）を持ち、現行定義のカラム（区切り文字）が欠けている旧スキーマを再現する
            transaction(db) {
                exec(
                    "CREATE TABLE currencies (id INTEGER PRIMARY KEY AUTOINCREMENT, name VARCHAR(50) NOT NULL, " +
                        "plural VARCHAR(50) NOT NULL, sign VARCHAR(10) NOT NULL, format VARCHAR(100) NOT NULL, " +
                        "fractional_digits INT NOT NULL, legacy_note TEXT)",
                )
                exec(
                    "INSERT INTO currencies (name, plural, sign, format, fractional_digits, legacy_note) " +
                        "VALUES ('Yen', 'Yen', 'Y', '%s', 0, 'keep me')",
                )
                // 定義に無いインデックス（他バージョンが追加したもの）も残ることを確認する
                exec("CREATE INDEX legacy_idx ON currencies (sign)")
            }

            val warnings = mutableListOf<String>()
            DatabaseInitializer.createTables(warn = { warnings += it }, database = db)

            transaction(db) {
                val columns = columnNames("currencies")
                // 未定義のカラムは削除されない
                assertTrue("legacy_note" in columns, "columns: $columns")
                // 不足カラムは追加される
                assertTrue("thousands_separator" in columns, "columns: $columns")
                assertTrue("decimal_separator" in columns, "columns: $columns")
                val note =
                    exec("SELECT legacy_note FROM currencies", emptyList(), StatementType.SELECT) { rs ->
                        if (rs.next()) rs.getString(1) else null
                    }
                assertEquals("keep me", note)
                // 未定義のインデックスは削除されない
                val indexCount =
                    exec(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'legacy_idx'",
                        emptyList(),
                        StatementType.SELECT,
                    ) { rs -> if (rs.next()) rs.getInt(1) else 0 }
                assertEquals(1, indexCount)
                // 他のテーブルも作成されている
                assertTrue(columnNames("transaction_logs").isNotEmpty())
            }
            // スキップされた文はすべて警告として通知される
            warnings.forEach { assertTrue(it.startsWith("Skipped non-additive schema change"), it) }
        } finally {
            TransactionManager.closeAndUnregister(db)
        }
    }

    @Test
    @DisplayName("Initialising an up-to-date schema again skips nothing and warns nothing")
    fun createTablesOnCurrentSchemaIsQuiet(
        @TempDir dir: File,
    ) {
        val db = Database.connect("jdbc:sqlite:${dir.resolve("current.db").absolutePath}", "org.sqlite.JDBC")
        try {
            DatabaseInitializer.createTables(warn = {}, database = db)
            // 2 回目の起動で差分が出ると、毎回の起動で手動マイグレーションを促す警告が出てしまう
            val warnings = mutableListOf<String>()
            val skipped = DatabaseInitializer.createTables(warn = { warnings += it }, database = db)
            assertEquals(emptyList(), skipped)
            assertEquals(emptyList(), warnings)
        } finally {
            TransactionManager.closeAndUnregister(db)
        }
    }

    // SQLite のテーブルのカラム名一覧を取得する
    private fun JdbcTransaction.columnNames(table: String): List<String> =
        exec("PRAGMA table_info($table)", emptyList(), StatementType.SELECT) { rs ->
            buildList { while (rs.next()) add(rs.getString("name")) }
        } ?: emptyList()
}
