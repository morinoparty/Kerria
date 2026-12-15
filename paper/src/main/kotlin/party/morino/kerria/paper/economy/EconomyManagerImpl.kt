package party.morino.kerria.paper.economy

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import org.bukkit.Bukkit
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.account.Account
import party.morino.kerria.api.account.AccountType
import party.morino.kerria.api.currency.CurrencyManager
import party.morino.kerria.api.economy.EconomyManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.log.LogManager
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.common.economy.AmountScale
import party.morino.kerria.paper.event.KerriaTransactionCompletedEvent
import party.morino.kerria.paper.event.KerriaTransactionEvent
import java.math.BigDecimal
import java.util.UUID

/**
 * 経済操作のビジネスロジックを実装するクラス
 *
 * アトミックなDB操作で入金・出金・送金を行い、ログ記録の結果も確認する。
 * ログ失敗時はトランザクション全体をロールバックする。
 *
 * 金額はイベント発火前に [AmountScale.normalize] で DB の小数桁数（4 桁）に切り捨て、
 * 以降の残高更新・取引ログ・イベント・戻り値にはすべて切り捨て後の金額を使う。
 *
 * 残高設定（[setBalance]）では、イベントの金額は設定後の残高だが、取引ログには
 * 設定前との差分（変化量）を記録し、変化がない場合はログを残さない。
 */
class EconomyManagerImpl :
    EconomyManager,
    KoinComponent {
    private val accountRepository: AccountRepository by inject()
    private val logManager: LogManager by inject()
    private val currencyManager: CurrencyManager by inject()

    /**
     * 取引確定後のイベントを発火する
     *
     * DB トランザクションの外側（コミット成功後）で呼び出すことで、
     * リスナーがコミット済みの変更をロールバックできないようにする。
     */
    private fun fireCompleted(
        type: KerriaTransactionEvent.TransactionType,
        fromAccountId: UUID,
        toAccountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        callerPluginName: String?,
        fromBalance: BigDecimal,
        toBalance: BigDecimal,
    ) {
        Bukkit.getPluginManager().callEvent(
            KerriaTransactionCompletedEvent(
                type,
                fromAccountId,
                toAccountId,
                currencyId,
                amount,
                callerPluginName,
                fromBalance,
                toBalance,
            ),
        )
    }

    /**
     * 取引に使えるアカウントを取得する
     *
     * 取引履歴を残すために名前だけを消して残している削除済みの銀行アカウントは、存在しないものとして扱う。
     * そうしないと、削除済み銀行の ID への入金が誰も参照できない残高として消えてしまう。
     */
    private fun findActiveAccount(accountId: UUID): Account? =
        accountRepository.findById(accountId)?.takeUnless { it.accountType == AccountType.BANK && it.name == null }

    override fun deposit(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String?,
        treatePluginName: String?,
    ): Either<KerriaError, BigDecimal> {
        // 金額を DB の桁数に切り捨てて検証する（0 以下・上限以上は拒否）
        val normalized = AmountScale.normalizePositive(amount).fold({ return it.left() }, { it })
        // 通貨が存在するか確認
        currencyManager.getCurrency(currencyId).onLeft { return it.left() }

        // イベント発火（キャンセル可能）
        val event =
            KerriaTransactionEvent(
                KerriaTransactionEvent.TransactionType.DEPOSIT,
                accountId,
                accountId,
                currencyId,
                normalized,
                treatePluginName,
            )
        Bukkit.getPluginManager().callEvent(event)
        if (event.isCancelled) {
            return KerriaError.InvalidAmount(normalized, "Transaction cancelled by event").left()
        }

        return runCatching {
            transaction {
                // アカウントの存在確認
                findActiveAccount(accountId)
                    ?: throw KerriaError.AccountNotFound(accountId.toString())

                // 残高行を確保し、アトミックに加算
                accountRepository.ensureBalanceRow(accountId, currencyId)
                accountRepository.addBalance(accountId, currencyId, normalized)

                // 取引ログを記録（失敗時は throw してロールバック）
                logManager
                    .logTransaction(accountId, accountId, currencyId, normalized, message, treatePluginName)
                    .onLeft { throw it }

                // 更新後の残高を返す
                accountRepository.getBalance(accountId, currencyId).right()
            }
        }.getOrElse { e ->
            when (e) {
                is KerriaError -> e.left()
                else -> KerriaError.DatabaseError("Deposit failed: ${e.message}", e).left()
            }
        }.onRight { newBalance ->
            // コミット成功後に確定イベントを発火する（入金は from == to）
            fireCompleted(
                KerriaTransactionEvent.TransactionType.DEPOSIT,
                accountId,
                accountId,
                currencyId,
                normalized,
                treatePluginName,
                newBalance,
                newBalance,
            )
        }
    }

    override fun withdraw(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String?,
        treatePluginName: String?,
    ): Either<KerriaError, BigDecimal> {
        // 金額を DB の桁数に切り捨てて検証する（0 以下・上限以上は拒否）
        val normalized = AmountScale.normalizePositive(amount).fold({ return it.left() }, { it })
        // 通貨が存在するか確認
        currencyManager.getCurrency(currencyId).onLeft { return it.left() }

        // イベント発火（キャンセル可能）
        val event =
            KerriaTransactionEvent(
                KerriaTransactionEvent.TransactionType.WITHDRAW,
                accountId,
                accountId,
                currencyId,
                normalized,
                treatePluginName,
            )
        Bukkit.getPluginManager().callEvent(event)
        if (event.isCancelled) {
            return KerriaError.InvalidAmount(normalized, "Transaction cancelled by event").left()
        }

        return runCatching {
            transaction {
                // アカウントの存在確認
                findActiveAccount(accountId)
                    ?: throw KerriaError.AccountNotFound(accountId.toString())

                // アトミックに減算（残高チェック付き）
                val rows = accountRepository.subtractBalance(accountId, currencyId, normalized)
                if (rows == 0) {
                    val currentBalance = accountRepository.getBalance(accountId, currencyId)
                    throw KerriaError.InsufficientBalance(
                        required = normalized,
                        actual = currentBalance,
                    )
                }

                // 取引ログを記録（失敗時は throw してロールバック）
                logManager
                    .logTransaction(
                        accountId,
                        accountId,
                        currencyId,
                        normalized.negate(),
                        message,
                        treatePluginName,
                    ).onLeft { throw it }

                // 更新後の残高を返す
                accountRepository.getBalance(accountId, currencyId).right()
            }
        }.getOrElse { e ->
            when (e) {
                is KerriaError -> e.left()
                else -> KerriaError.DatabaseError("Withdraw failed: ${e.message}", e).left()
            }
        }.onRight { newBalance ->
            // コミット成功後に確定イベントを発火する（出金は from == to）
            fireCompleted(
                KerriaTransactionEvent.TransactionType.WITHDRAW,
                accountId,
                accountId,
                currencyId,
                normalized,
                treatePluginName,
                newBalance,
                newBalance,
            )
        }
    }

    override fun setBalance(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String?,
        treatePluginName: String?,
    ): Either<KerriaError, BigDecimal> {
        // 金額を DB の桁数に切り捨てて検証する（負・上限以上は拒否）
        val normalized = AmountScale.normalizeNonNegative(amount).fold({ return it.left() }, { it })
        // 通貨が存在するか確認
        currencyManager.getCurrency(currencyId).onLeft { return it.left() }

        // イベント発火（キャンセル可能）
        val event =
            KerriaTransactionEvent(
                KerriaTransactionEvent.TransactionType.SET_BALANCE,
                accountId,
                accountId,
                currencyId,
                normalized,
                treatePluginName,
            )
        Bukkit.getPluginManager().callEvent(event)
        if (event.isCancelled) {
            return KerriaError.InvalidAmount(normalized, "Transaction cancelled by event").left()
        }

        return runCatching {
            transaction {
                // アカウントの存在確認
                findActiveAccount(accountId)
                    ?: throw KerriaError.AccountNotFound(accountId.toString())

                // 設定前の残高を行ロック付きで読み、変化量を求める（読み取り後の同時更新でログの合計がずれないようにする）
                val previousBalance = accountRepository.getBalanceForUpdate(accountId, currencyId)
                val delta = normalized.subtract(previousBalance)

                // 残高を直接設定
                accountRepository.setBalance(accountId, currencyId, normalized)

                // 取引ログには設定後の残高ではなく変化量を記録する（入金・出金のログと同じく合計で残高を再現できる）
                // 残高が変わらない場合はログを残さない（失敗時は throw してロールバック）
                if (delta.signum() != 0) {
                    logManager
                        .logTransaction(accountId, accountId, currencyId, delta, message, treatePluginName)
                        .onLeft { throw it }
                }

                // 設定後の残高を返す
                accountRepository.getBalance(accountId, currencyId).right()
            }
        }.getOrElse { e ->
            when (e) {
                is KerriaError -> e.left()
                else -> KerriaError.DatabaseError("Set balance failed: ${e.message}", e).left()
            }
        }.onRight { newBalance ->
            // コミット成功後に確定イベントを発火する（残高設定は from == to）
            fireCompleted(
                KerriaTransactionEvent.TransactionType.SET_BALANCE,
                accountId,
                accountId,
                currencyId,
                normalized,
                treatePluginName,
                newBalance,
                newBalance,
            )
        }
    }

    override fun transfer(
        fromAccountId: UUID,
        toAccountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String?,
        treatePluginName: String?,
    ): Either<KerriaError, Unit> {
        // 自分自身への送金チェック
        if (fromAccountId == toAccountId) {
            return KerriaError.TransferToSelf().left()
        }
        // 金額を DB の桁数に切り捨てて検証する（0 以下・上限以上は拒否）
        val normalized = AmountScale.normalizePositive(amount).fold({ return it.left() }, { it })
        // 通貨が存在するか確認
        currencyManager.getCurrency(currencyId).onLeft { return it.left() }

        // イベント発火（キャンセル可能）
        val event =
            KerriaTransactionEvent(
                KerriaTransactionEvent.TransactionType.TRANSFER,
                fromAccountId,
                toAccountId,
                currencyId,
                normalized,
                treatePluginName,
            )
        Bukkit.getPluginManager().callEvent(event)
        if (event.isCancelled) {
            return KerriaError.InvalidAmount(normalized, "Transaction cancelled by event").left()
        }

        return runCatching {
            transaction {
                // 送金元の存在確認
                findActiveAccount(fromAccountId)
                    ?: throw KerriaError.AccountNotFound(fromAccountId.toString())
                // 送金先の存在確認
                findActiveAccount(toAccountId)
                    ?: throw KerriaError.AccountNotFound(toAccountId.toString())

                // 送金元からアトミックに減算（残高チェック付き）
                val rows = accountRepository.subtractBalance(fromAccountId, currencyId, normalized)
                if (rows == 0) {
                    val currentBalance = accountRepository.getBalance(fromAccountId, currencyId)
                    throw KerriaError.InsufficientBalance(
                        required = normalized,
                        actual = currentBalance,
                    )
                }

                // 送金先に加算
                accountRepository.ensureBalanceRow(toAccountId, currencyId)
                accountRepository.addBalance(toAccountId, currencyId, normalized)

                // 取引ログを記録（失敗時は throw してロールバック）
                logManager
                    .logTransaction(fromAccountId, toAccountId, currencyId, normalized, message, treatePluginName)
                    .onLeft { throw it }

                // 確定後の両アカウントの残高を取得してイベントに載せる
                val fromBalance = accountRepository.getBalance(fromAccountId, currencyId)
                val toBalance = accountRepository.getBalance(toAccountId, currencyId)
                Pair(fromBalance, toBalance).right()
            }
        }.getOrElse { e ->
            when (e) {
                is KerriaError -> e.left()
                else -> KerriaError.DatabaseError("Transfer failed: ${e.message}", e).left()
            }
        }.onRight { (fromBalance, toBalance) ->
            // コミット成功後に確定イベントを発火する
            fireCompleted(
                KerriaTransactionEvent.TransactionType.TRANSFER,
                fromAccountId,
                toAccountId,
                currencyId,
                normalized,
                treatePluginName,
                fromBalance,
                toBalance,
            )
        }.map { }
    }
}
