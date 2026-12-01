package party.morino.kerria.common.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.core.exposedLogger
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils
import party.morino.kerria.api.files.DatabaseConfig
import party.morino.kerria.common.database.table.AccountBalanceTable
import party.morino.kerria.common.database.table.AccountTable
import party.morino.kerria.common.database.table.BankMemberTable
import party.morino.kerria.common.database.table.CurrencyTable
import party.morino.kerria.common.database.table.ExchangeRateTable
import party.morino.kerria.common.database.table.TransactionLogTable
import java.io.File

/**
 * データベースの接続・スキーマ作成を行うプラットフォーム非依存のヘルパー
 *
 * Paper・Velocity の両プラグインが同じ共有データベースへ接続するために利用する。
 * ログ出力は呼び出し側から渡す関数に委譲することで、Bukkit/Velocity いずれのロガーにも対応する。
 */
object DatabaseInitializer {
    /** Kerria が管理する全テーブル */
    val ALL_TABLES =
        arrayOf(
            AccountTable,
            CurrencyTable,
            AccountBalanceTable,
            TransactionLogTable,
            ExchangeRateTable,
            BankMemberTable,
        )

    // SQLite の接続オプション（同時書き込み対策と外部キー制約の有効化）。
    // URL に指定したオプションは接続を開くたびに適用されるため、接続ごとの設定である foreign_keys も毎回有効になる
    private const val SQLITE_OPTIONS =
        "transaction_mode=IMMEDIATE&busy_timeout=10000&journal_mode=WAL&foreign_keys=true"

    /**
     * 接続結果
     *
     * @property success 接続に成功したか
     * @property dataSource PostgreSQL 使用時の接続プール（SQLite・失敗時は null）
     */
    data class ConnectResult(
        val success: Boolean,
        val dataSource: HikariDataSource?,
    )

    /**
     * データベースへ接続する
     *
     * SQLite は直接接続、PostgreSQL は HikariCP 接続プールを使用する。
     * モードは前後の空白を除き、大文字小文字を区別せずに判定する。
     *
     * @param config データベース設定
     * @param dataDir SQLite ファイルを配置するディレクトリ
     * @param log ログ出力関数
     * @throws IllegalArgumentException モードが sqlite・postgresql のいずれでもない場合
     *   （DB 無しで起動を続けないよう、呼び出し側で起動失敗として扱わせる）
     * @throws com.zaxxer.hikari.pool.HikariPool.PoolInitializationException PostgreSQL へ接続できない場合
     */
    fun connect(
        config: DatabaseConfig,
        dataDir: File,
        log: (String) -> Unit,
    ): ConnectResult =
        when (val mode = config.mode.trim().lowercase()) {
            "sqlite" -> {
                // コマンドは非同期に並行実行されるため、同時書き込みで SQLITE_BUSY にならないようにする
                // - transaction_mode=IMMEDIATE: 書き込みロックをトランザクション開始時に取り、読み取り→書き込みの昇格による競合を防ぐ
                // - busy_timeout: ロック中は即座に失敗せず、解放まで待つ
                // - journal_mode=WAL: 書き込み中も読み取りをブロックしない
                // - foreign_keys=true: PostgreSQL と同じく外部キー制約を強制する（SQLite の既定は無効）
                val path = dataDir.resolve("${config.database}.db").absolutePath
                Database.connect(
                    "jdbc:sqlite:$path?$SQLITE_OPTIONS",
                    "org.sqlite.JDBC",
                )
                log("SQLite database connected!")
                ConnectResult(true, null)
            }
            "postgresql" -> {
                val pool = config.pool
                val hikariConfig =
                    HikariConfig().apply {
                        jdbcUrl = "jdbc:postgresql://${config.host}:${config.port}/${config.database}"
                        driverClassName = "org.postgresql.Driver"
                        username = config.username
                        password = config.password
                        maximumPoolSize = pool.maximumPoolSize
                        minimumIdle = pool.minimumIdle
                        connectionTimeout = pool.connectionTimeout
                        idleTimeout = pool.idleTimeout
                        maxLifetime = pool.maxLifetime
                        poolName = "kerria-pool"
                    }
                val ds = HikariDataSource(hikariConfig)
                Database.connect(ds)
                log("PostgreSQL database connected with HikariCP! (pool: ${pool.maximumPoolSize} max, ${pool.minimumIdle} idle)")
                ConnectResult(true, ds)
            }
            else -> throw IllegalArgumentException(
                "Invalid database mode: '${config.mode}' (normalized: '$mode'). Expected 'sqlite' or 'postgresql'.",
            )
        }

    /**
     * 全テーブルを作成し、既存テーブルに不足しているカラム・インデックス等を追加する
     *
     * 起動時に実行するのは追加系の DDL（[isAdditiveStatement] が true を返すもの）だけに限定する。
     * Paper と Velocity は同じ共有 DB に対してそれぞれ起動時にこの処理を行うため、
     * バージョンの異なるバイナリが混在すると、古い側が新しい側のカラムを「未定義」とみなして
     * DROP COLUMN や型変更を実行し、データを失う恐れがある。
     * そのため DROP・型/NULL 制約/デフォルト値の変更などの破壊的な文は実行せず、警告としてログに残す。
     * これらが必要な場合は手動でマイグレーションを行うこと（バージョン管理されたマイグレーションは #87 で検討中）。
     *
     * @param warn スキップした文を通知する警告ログ出力関数（既定は Exposed のロガー）
     * @param database 対象データベース（null の場合は既定の接続）
     * @return 実行せずにスキップした DDL 文の一覧
     */
    fun createTables(
        warn: (String) -> Unit = { exposedLogger.warn(it) },
        database: Database? = null,
    ): List<String> =
        transaction(database) {
            // 存在しないテーブル（およびそのインデックス・シーケンス）を作成する。既存テーブルには触れない
            SchemaUtils.create(*ALL_TABLES)
            // MigrationUtils は追加・削除・変更の全差分を返すため、追加系の文だけを実行する
            val (candidates, destructive) =
                MigrationUtils
                    .statementsRequiredForDatabaseMigration(*ALL_TABLES, withLogs = true)
                    .partition(::isAdditiveStatement)
            // 制約の変更は「同名制約の DROP → ADD」の組で出力される。DROP を実行しない場合は
            // 同名の ADD も既存制約と衝突して失敗するため、組ごとスキップする
            val droppedConstraints =
                destructive
                    .mapNotNull {
                        DROP_CONSTRAINT
                            .find(it)
                            ?.groupValues
                            ?.get(1)
                            ?.trim('"', '`')
                    }.toSet()
            val (pairedAdds, additive) =
                candidates.partition { sql ->
                    ADD_CONSTRAINT
                        .find(sql)
                        ?.groupValues
                        ?.get(1)
                        ?.trim('"', '`') in droppedConstraints
                }
            val skipped = destructive + pairedAdds
            additive.forEach { exec(it) }
            skipped.forEach {
                warn(
                    "Skipped non-additive schema change: $it " +
                        "(apply it manually if needed; Kerria only runs additive DDL automatically, see issue #87)",
                )
            }
            skipped
        }

    // 許可する DDL の先頭パターン（CREATE TABLE / [UNIQUE] INDEX / SEQUENCE、ALTER TABLE ... ADD）
    private val ADDITIVE_PREFIX =
        Regex(
            """^\s*(CREATE\s+(TABLE|(UNIQUE\s+)?INDEX|SEQUENCE)\b|ALTER\s+TABLE\s+\S+\s+ADD\b)""",
            RegexOption.IGNORE_CASE,
        )

    // DROP される制約名（PostgreSQL: DROP CONSTRAINT / MySQL 系: DROP FOREIGN KEY）
    private val DROP_CONSTRAINT = Regex("""\bDROP\s+(?:CONSTRAINT|FOREIGN\s+KEY)\s+(\S+)""", RegexOption.IGNORE_CASE)

    // ADD される制約名
    private val ADD_CONSTRAINT = Regex("""\bADD\s+CONSTRAINT\s+(\S+)""", RegexOption.IGNORE_CASE)

    // 先頭が許可パターンでも、文中に破壊的・変更系のキーワードを含むものは除外する
    private val DESTRUCTIVE_KEYWORD =
        Regex(
            """\b(DROP|MODIFY|RENAME|TRUNCATE)\b|\bALTER\s+COLUMN\b""",
            RegexOption.IGNORE_CASE,
        )

    /**
     * 起動時に自動実行してよい追加系の DDL 文かを判定する
     *
     * 許可リスト方式で保守的に判定する。CREATE TABLE / CREATE [UNIQUE] INDEX / CREATE SEQUENCE、
     * および ALTER TABLE ... ADD（カラム・制約の追加）のみを許可し、それ以外（DROP、ALTER COLUMN、
     * MODIFY など）はすべて不許可とする。判定に迷う文は不許可側に倒す（誤って弾いても警告が出るだけで、
     * データは失われないため）。
     *
     * @param sql 判定する DDL 文
     * @return 追加系の文であれば true
     */
    fun isAdditiveStatement(sql: String): Boolean = ADDITIVE_PREFIX.containsMatchIn(sql) && !DESTRUCTIVE_KEYWORD.containsMatchIn(sql)

    /**
     * 通貨が1つも無ければ初期通貨（[DefaultCurrencySeed]）を作成する（通貨が1つでも存在すればスキップ）
     */
    fun seedDefaultCurrency(log: (String) -> Unit) {
        transaction {
            if (CurrencyTable.selectAll().count() > 0) return@transaction
            val generatedId =
                CurrencyTable.insertAndGetId {
                    it[name] = DefaultCurrencySeed.NAME
                    it[symbol] = DefaultCurrencySeed.SYMBOL
                    it[plural] = DefaultCurrencySeed.PLURAL
                    it[format] = DefaultCurrencySeed.FORMAT
                    it[fractionalDigits] = DefaultCurrencySeed.FRACTIONAL_DIGITS
                    it[thousandsSeparator] = DefaultCurrencySeed.THOUSANDS_SEPARATOR
                    it[decimalSeparator] = DefaultCurrencySeed.DECIMAL_SEPARATOR
                }
            log("Default currency '${DefaultCurrencySeed.NAME}' created with id=${generatedId.value}.")
        }
    }
}
