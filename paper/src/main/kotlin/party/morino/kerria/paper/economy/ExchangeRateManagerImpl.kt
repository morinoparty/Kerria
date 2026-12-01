package party.morino.kerria.paper.economy

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import org.bukkit.Bukkit
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.currency.CurrencyManager
import party.morino.kerria.api.economy.ExchangeRate
import party.morino.kerria.api.economy.ExchangeRateManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.log.LogManager
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.common.database.repository.ExchangeRateRepository
import party.morino.kerria.common.economy.AmountScale
import party.morino.kerria.paper.event.KerriaTransactionCompletedEvent
import party.morino.kerria.paper.event.KerriaTransactionEvent
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/**
 * 為替レート管理機能の実装クラス
 *
 * レートの取得・設定と通貨変換を行う。
 *
 * 通貨変換では、変換元の金額を DB の小数桁数（4 桁）に切り捨ててから、
 * 変換後の金額を変換先通貨の小数桁数（最大 4 桁）に切り捨てる。
 * 切り捨ては常に利用者に不利な向き（資金が増えない向き）で行い、変換による資金の生成を防ぐ。
 */
class ExchangeRateManagerImpl :
    ExchangeRateManager,
    KoinComponent {
    private val exchangeRateRepository: ExchangeRateRepository by inject()
    private val accountRepository: AccountRepository by inject()
    private val currencyManager: CurrencyManager by inject()
    private val logManager: LogManager by inject()

    override fun getRate(
        fromCurrencyId: Int,
        toCurrencyId: Int,
    ): Either<KerriaError, BigDecimal> =
        runCatching {
            transaction {
                exchangeRateRepository.findRate(fromCurrencyId, toCurrencyId)?.right()
                    ?: KerriaError.CurrencyNotFound("Exchange rate not found: $fromCurrencyId -> $toCurrencyId").left()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get exchange rate: ${e.message}", e).left()
        }

    override fun setRate(
        fromCurrencyId: Int,
        toCurrencyId: Int,
        rate: BigDecimal,
    ): Either<KerriaError, Unit> {
        // バリデーション。DB の桁数（小数点以下 8 桁）に切り捨てた値を保存し、
        // 保存されるレートと変換に使うレートを一致させる（0 に丸められるレートは拒否する）
        val storedRate = rate.setScale(RATE_SCALE, RoundingMode.DOWN)
        if (storedRate.signum() <= 0) {
            return KerriaError.InvalidAmount(rate, "Rate must be at least $MIN_RATE_TEXT").left()
        }
        if (storedRate >= RATE_UPPER_BOUND_EXCLUSIVE) {
            return KerriaError.InvalidAmount(rate, "Rate is too large").left()
        }
        if (fromCurrencyId == toCurrencyId) {
            return KerriaError.InvalidAmount(rate, "Cannot set rate for same currency").left()
        }
        // 通貨の存在確認
        currencyManager.getCurrency(fromCurrencyId).onLeft { return it.left() }
        currencyManager.getCurrency(toCurrencyId).onLeft { return it.left() }

        return runCatching {
            transaction {
                exchangeRateRepository.setRate(fromCurrencyId, toCurrencyId, storedRate)
                Unit.right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to set exchange rate: ${e.message}", e).left()
        }
    }

    override fun deleteRate(
        fromCurrencyId: Int,
        toCurrencyId: Int,
    ): Either<KerriaError, Unit> =
        runCatching {
            transaction {
                // 削除件数が 0 の場合は、存在しないレートとして getRate と同じエラーを返す
                val deleted = exchangeRateRepository.deleteRate(fromCurrencyId, toCurrencyId)
                if (deleted > 0) {
                    Unit.right()
                } else {
                    KerriaError.CurrencyNotFound("Exchange rate not found: $fromCurrencyId -> $toCurrencyId").left()
                }
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to delete exchange rate: ${e.message}", e).left()
        }

    override fun getAllRates(): Either<KerriaError, List<ExchangeRate>> =
        runCatching {
            transaction {
                // リポジトリの Triple 表現を API のデータクラスへ変換する
                exchangeRateRepository
                    .findAll()
                    .map { (from, to, rate) -> ExchangeRate(from, to, rate) }
                    .right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get exchange rates: ${e.message}", e).left()
        }

    override fun convert(
        accountId: UUID,
        fromCurrencyId: Int,
        toCurrencyId: Int,
        amount: BigDecimal,
    ): Either<KerriaError, BigDecimal> {
        // 変換元の金額を DB の桁数に切り捨てて検証する（0 以下・上限以上は拒否）
        val normalized = AmountScale.normalizePositive(amount).fold({ return it.left() }, { it })
        if (fromCurrencyId == toCurrencyId) {
            return KerriaError.InvalidAmount(amount, "Cannot convert to same currency").left()
        }

        // レートを取得。DatabaseError などの原因を失わないよう、エラーはそのまま返す
        val rate = getRate(fromCurrencyId, toCurrencyId).fold({ return it.left() }, { it })

        // 変換先通貨の小数桁数を取得（エラーはそのまま返す）
        val toCurrency = currencyManager.getCurrency(toCurrencyId).fold({ return it.left() }, { it })

        // 変換額を計算する。変換先通貨の小数桁数（最大 4 桁）で切り捨て、丸めで資金が増えないようにする
        val convertedAmount =
            normalized
                .multiply(rate)
                .setScale(AmountScale.clampFractionalDigits(toCurrency.fractionalDigits), RoundingMode.DOWN)
        // 変換後が 0 になる（出金だけ発生する）場合や、保存できない大きさになる場合は拒否する
        if (convertedAmount.signum() <= 0) {
            return KerriaError.InvalidAmount(normalized, "Converted amount rounds to zero").left()
        }
        if (!AmountScale.isWithinRange(convertedAmount)) {
            return KerriaError.InvalidAmount(normalized, "Converted amount is too large").left()
        }

        // イベント発火（キャンセル可能）。変換元通貨と金額を通知する。
        // トランザクション開始前に一度だけ発火することで、操作の途中でキャンセルされて
        // 出金だけが確定してしまう状態を防ぐ。
        val event =
            KerriaTransactionEvent(
                KerriaTransactionEvent.TransactionType.CONVERT,
                accountId,
                accountId,
                fromCurrencyId,
                normalized,
                "Kerria",
            )
        Bukkit.getPluginManager().callEvent(event)
        if (event.isCancelled) {
            return KerriaError.InvalidAmount(normalized, "Transaction cancelled by event").left()
        }

        // 出金・入金・ログを単一トランザクションで実行し、原子性を保証する。
        // いずれかが失敗すると throw してロールバックするため、出金だけが確定して
        // 資金が消失するバグ（旧実装の withdraw/deposit 二重トランザクション）を防ぐ。
        return runCatching {
            transaction {
                // アカウントの存在確認
                accountRepository.findById(accountId)
                    ?: throw KerriaError.AccountNotFound(accountId.toString())

                // 変換元通貨からアトミックに減算（残高チェック付き）
                val rows = accountRepository.subtractBalance(accountId, fromCurrencyId, normalized)
                if (rows == 0) {
                    val currentBalance = accountRepository.getBalance(accountId, fromCurrencyId)
                    throw KerriaError.InsufficientBalance(
                        required = normalized,
                        actual = currentBalance,
                    )
                }

                // 変換先通貨にアトミックに加算
                accountRepository.ensureBalanceRow(accountId, toCurrencyId)
                accountRepository.addBalance(accountId, toCurrencyId, convertedAmount)

                // 取引ログを記録（失敗時は throw してロールバック）。
                // 出金側（変換元・負値）と入金側（変換先・正値）の両方を残す。
                logManager
                    .logTransaction(
                        accountId,
                        accountId,
                        fromCurrencyId,
                        normalized.negate(),
                        "Currency conversion",
                        "Kerria",
                    ).onLeft { throw it }
                logManager
                    .logTransaction(
                        accountId,
                        accountId,
                        toCurrencyId,
                        convertedAmount,
                        "Currency conversion",
                        "Kerria",
                    ).onLeft { throw it }

                // 確定イベント用に、変換元・変換先それぞれの更新後残高を取得する
                Triple(
                    convertedAmount,
                    accountRepository.getBalance(accountId, fromCurrencyId),
                    accountRepository.getBalance(accountId, toCurrencyId),
                ).right()
            }
        }.getOrElse { e ->
            when (e) {
                is KerriaError -> e.left()
                else -> KerriaError.DatabaseError("Currency conversion failed: ${e.message}", e).left()
            }
        }.onRight { (_, fromBalance, toBalance) ->
            // コミット成功後に確定イベントを発火する。イベントは通貨を 1 つしか持てないため、
            // 変換元通貨（出金側）と変換先通貨（入金側）で 1 回ずつ発火する（いずれも from == to）。
            fireCompleted(accountId, fromCurrencyId, normalized, fromBalance)
            fireCompleted(accountId, toCurrencyId, convertedAmount, toBalance)
        }.map { (converted, _, _) -> converted }
    }

    /**
     * 通貨変換の確定イベントを発火する
     *
     * DB トランザクションの外側（コミット成功後）で呼び出すことで、
     * リスナーがコミット済みの変更をロールバックできないようにする。
     */
    private fun fireCompleted(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        balance: BigDecimal,
    ) {
        Bukkit.getPluginManager().callEvent(
            KerriaTransactionCompletedEvent(
                KerriaTransactionEvent.TransactionType.CONVERT,
                accountId,
                accountId,
                currencyId,
                amount,
                "Kerria",
                balance,
                balance,
            ),
        )
    }

    private companion object {
        // 為替レートカラム（decimal(20, 8)）の小数点以下の桁数
        const val RATE_SCALE = 8

        // 為替レートカラムの全体の桁数
        const val RATE_PRECISION = 20

        // 保存できるレートの上限（この値ちょうども含めて拒否する）
        val RATE_UPPER_BOUND_EXCLUSIVE: BigDecimal = BigDecimal.TEN.pow(RATE_PRECISION - RATE_SCALE)

        // 保存できる最小のレート（小数点以下 8 桁の 1）
        val MIN_RATE_TEXT: String = BigDecimal.ONE.movePointLeft(RATE_SCALE).toPlainString()
    }
}
