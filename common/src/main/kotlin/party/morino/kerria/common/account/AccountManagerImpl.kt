package party.morino.kerria.common.account

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import org.jetbrains.exposed.v1.jdbc.insertIgnoreAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.account.Account
import party.morino.kerria.api.account.AccountManager
import party.morino.kerria.api.account.AccountType
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.files.ConfigManager
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.common.database.repository.CurrencyRepository
import party.morino.kerria.common.database.table.AccountTable
import party.morino.kerria.common.economy.AmountScale
import java.math.BigDecimal
import java.util.UUID
import java.util.logging.Logger

/**
 * アカウント管理機能の実装クラス
 *
 * Repository を通じてDB操作を行い、API 層の data class を返す。
 * 全ての操作でDB例外をKerriaErrorに変換して返す。
 */
class AccountManagerImpl :
    AccountManager,
    KoinComponent {
    private val accountRepository: AccountRepository by inject()
    private val configManager: ConfigManager by inject()
    private val currencyRepository: CurrencyRepository by inject()
    private val logger: Logger = Logger.getLogger("Kerria")

    override fun getAccount(playerUniqueId: UUID): Either<KerriaError, Account> =
        runCatching {
            transaction {
                accountRepository.findByPlayerUniqueId(playerUniqueId)?.right()
                    ?: KerriaError.AccountNotFound(playerUniqueId.toString()).left()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get account: ${e.message}", e).left()
        }

    override fun getAccountByPlayerName(playerName: String): Either<KerriaError, Account> =
        runCatching {
            transaction {
                accountRepository.findPlayerByName(playerName)?.right()
                    ?: KerriaError.AccountNotFound(playerName).left()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get account: ${e.message}", e).left()
        }

    override fun getOrCreateAccount(
        playerUniqueId: UUID,
        playerName: String,
    ): Either<KerriaError, Account> =
        runCatching {
            transaction {
                // 既存アカウントがあれば、名前変更に追従して現在の名前を割り当ててから返す
                val existing = accountRepository.findByPlayerUniqueId(playerUniqueId)
                if (existing != null) {
                    return@transaction syncPlayerName(existing, playerName).right()
                }
                // player_unique_id の一意制約に対して INSERT IGNORE（ON CONFLICT DO NOTHING）で作成する。
                // 並行で作成済みなら null が返るので、例外を捕捉せずに既存行を再取得する。
                // 例外を握りつぶさないため、PostgreSQL でトランザクションが中断状態になることもない。
                val insertedId =
                    AccountTable.insertIgnoreAndGetId {
                        it[AccountTable.accountType] = AccountType.PLAYER.name
                        it[AccountTable.playerUniqueId] = playerUniqueId.toString()
                        it[AccountTable.name] = playerName
                    }
                if (insertedId == null) {
                    return@transaction accountRepository
                        .findByPlayerUniqueId(playerUniqueId)
                        ?.let { syncPlayerName(it, playerName) }
                        ?.right()
                        ?: KerriaError.AccountNotFound(playerUniqueId.toString()).left()
                }
                // 名前変更前の古い名前で同名の行が残っていれば、その名前を外す
                accountRepository.assignPlayerName(insertedId.value, playerName)
                val account =
                    Account(
                        accountId = insertedId.value,
                        accountType = AccountType.PLAYER,
                        playerUniqueId = playerUniqueId,
                        name = playerName,
                    )
                // 初期残高の付与は新規作成時のみ。失敗は外側の runCatching で本来の原因ごと返す
                grantInitialBalance(account.accountId)
                account.right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to create account: ${e.message}", e).left()
        }

    /**
     * 既存の PLAYER アカウントに現在のプレイヤー名を割り当てる
     *
     * 名前が変わっていなくても、他の PLAYER 行に同じ名前が残っていれば外すため毎回割り当てる。
     * トランザクション内から呼び出すこと。
     *
     * @return 名前を更新したアカウント
     */
    private fun syncPlayerName(
        account: Account,
        playerName: String,
    ): Account {
        accountRepository.assignPlayerName(account.accountId, playerName)
        return account.copy(name = playerName)
    }

    /**
     * 設定された初期残高をデフォルト通貨で付与する
     *
     * デフォルト通貨が DB に存在しない場合は外部キー違反でログインごと失敗させないよう、
     * 警告を出して付与をスキップする。トランザクション内から呼び出すこと。
     */
    private fun grantInitialBalance(accountId: UUID) {
        val config = configManager.getConfig()
        // 設定値も他の金額と同じく DB の小数桁数へ切り捨て、範囲外なら付与しない
        val initialBalance =
            AmountScale
                .normalizePositive(BigDecimal.valueOf(config.economy.initialBalance))
                .getOrNull() ?: return
        val currencyId = config.economy.defaultCurrencyId
        if (currencyRepository.findById(currencyId) == null) {
            logger.warning(
                "Skipped initial balance for account $accountId: default currency $currencyId does not exist",
            )
            return
        }
        // setBalance は内部で残高行を作成する
        accountRepository.setBalance(accountId, currencyId, initialBalance)
    }

    override fun getOrCreateServiceAccount(
        serviceName: String,
        accountType: AccountType,
    ): Either<KerriaError, Account> =
        runCatching {
            transaction {
                // 名前と種別の両方が一致する既存サービスアカウントがあればそのまま返す
                accountRepository.findByName(serviceName, accountType)?.let { return@transaction it.right() }
                // 同名で別種別のアカウント（プレイヤーや銀行など）がある場合は、
                // 他人の口座を返したり紛らわしい同名口座を作ったりしないようエラーにする
                val conflicting = accountRepository.findAnyByName(serviceName)
                if (conflicting != null) {
                    return@transaction KerriaError
                        .UnexpectedError(
                            "Account name '$serviceName' is already used by a ${conflicting.accountType} account",
                        ).left()
                }
                // name には一意制約がないため競合による制約例外は起きない。
                // それ以外の例外は外側の runCatching で本来の原因ごと返す
                accountRepository.createServiceAccount(serviceName, accountType).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to create service account: ${e.message}", e).left()
        }

    override fun getBalance(
        accountId: UUID,
        currencyId: Int,
    ): Either<KerriaError, BigDecimal> =
        runCatching {
            transaction {
                // アカウントが存在するか確認
                accountRepository.findById(accountId)
                    ?: return@transaction KerriaError.AccountNotFound(accountId.toString()).left()

                accountRepository.getBalance(accountId, currencyId).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get balance: ${e.message}", e).left()
        }

    override fun getTopBalances(
        currencyId: Int,
        limit: Int,
        offset: Int,
    ): Either<KerriaError, List<Pair<Account, BigDecimal>>> =
        runCatching {
            transaction {
                accountRepository.getTopBalances(currencyId, limit, offset).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get top balances: ${e.message}", e).left()
        }
}
