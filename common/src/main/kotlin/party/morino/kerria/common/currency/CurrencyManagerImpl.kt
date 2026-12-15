package party.morino.kerria.common.currency

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.currency.Currency
import party.morino.kerria.api.currency.CurrencyManager
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.files.ConfigManager
import party.morino.kerria.common.database.repository.CurrencyRepository
import party.morino.kerria.common.economy.AmountScale
import java.math.BigDecimal

/**
 * 通貨管理機能の実装クラス
 *
 * DB例外をKerriaErrorに変換して返す。
 */
class CurrencyManagerImpl :
    CurrencyManager,
    KoinComponent {
    private val currencyRepository: CurrencyRepository by inject()
    private val configManager: ConfigManager by inject()

    override fun getCurrency(id: Int): Either<KerriaError, Currency> =
        runCatching {
            transaction {
                currencyRepository.findById(id)?.right()
                    ?: KerriaError.CurrencyNotFound(id.toString()).left()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get currency: ${e.message}", e).left()
        }

    override fun getDefaultCurrency(): Either<KerriaError, Currency> {
        val defaultId = configManager.getConfig().economy.defaultCurrencyId
        return getCurrency(defaultId)
    }

    override fun createCurrency(
        name: String,
        symbol: String,
        format: String,
        decimals: Int,
        plural: String,
        thousandsSeparator: String,
        decimalSeparator: String,
    ): Either<KerriaError, Currency> {
        // 小数桁数は金額カラムの桁数（0〜4）に収まる値のみ許可する
        validateFractionalDigits(decimals)?.let { return it.left() }
        return runCatching {
            transaction {
                // 同名（大文字小文字を区別しない）の通貨があれば作成しない。
                // DB に一意制約は無いため、同時に作成された場合の競合までは防げない
                if (findSameName(name, excludeId = null) != null) {
                    return@transaction KerriaError.CurrencyAlreadyExists(name).left()
                }
                currencyRepository
                    .create(
                        name,
                        symbol,
                        format,
                        decimals,
                        plural,
                        thousandsSeparator,
                        decimalSeparator,
                    ).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to create currency: ${e.message}", e).left()
        }
    }

    override fun updateCurrency(currency: Currency): Either<KerriaError, Currency> {
        // 小数桁数は金額カラムの桁数（0〜4）に収まる値のみ許可する
        validateFractionalDigits(currency.fractionalDigits)?.let { return it.left() }
        return updateCurrencyInDb(currency)
    }

    /**
     * 小数桁数が有効か検証する
     *
     * @param digits 小数桁数
     * @return 不正な場合は [KerriaError.InvalidAmount]、有効な場合は null
     */
    private fun validateFractionalDigits(digits: Int): KerriaError? =
        if (AmountScale.isValidFractionalDigits(digits)) {
            null
        } else {
            KerriaError.InvalidAmount(
                BigDecimal.valueOf(digits.toLong()),
                "Fractional digits must be between 0 and ${AmountScale.MAX_FRACTIONAL_DIGITS}",
            )
        }

    /** 通貨を DB 上で更新する（同名チェック・存在チェック付き） */
    private fun updateCurrencyInDb(currency: Currency): Either<KerriaError, Currency> =
        runCatching {
            transaction {
                // 別の通貨が同名（大文字小文字を区別しない）を使っていないか確認する（自分自身は除外）
                if (findSameName(currency.name, excludeId = currency.id) != null) {
                    return@transaction KerriaError.CurrencyAlreadyExists(currency.name).left()
                }

                // 対象が存在しなければ更新行数は 0 になる
                val updated = currencyRepository.update(currency)
                if (updated == 0) {
                    KerriaError.CurrencyNotFound(currency.id.toString()).left()
                } else {
                    currency.right()
                }
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to update currency: ${e.message}", e).left()
        }

    override fun getAllCurrencies(): Either<KerriaError, List<Currency>> =
        runCatching {
            transaction {
                currencyRepository.findAll().right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get currencies: ${e.message}", e).left()
        }

    override fun getCurrencyByName(name: String): Either<KerriaError, Currency> =
        runCatching {
            transaction {
                currencyRepository.findByName(name)?.right()
                    ?: KerriaError.CurrencyNotFound(name).left()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get currency: ${e.message}", e).left()
        }

    // 大文字小文字を区別せずに同名の通貨を探す（excludeId の通貨は除外する）。
    // SQL の LOWER は SQLite では ASCII のみ対象で PostgreSQL と結果が異なるため、Kotlin 側で比較する
    private fun findSameName(
        name: String,
        excludeId: Int?,
    ): Currency? =
        currencyRepository.findAll().firstOrNull {
            it.id != excludeId && it.name.equals(name, ignoreCase = true)
        }

    override fun deleteCurrency(id: Int): Either<KerriaError, Unit> =
        runCatching {
            transaction {
                // 削除を拒否する条件はすべて削除の前に確認する（途中で Left を返しても書き込みが残らないように）
                val currency =
                    currencyRepository.findById(id)
                        ?: return@transaction KerriaError.CurrencyNotFound(id.toString()).left()
                deletionBlocker(currency)?.let { return@transaction it.left() }

                // 為替レートと残高 0 の残高行は通貨と一緒に削除する
                currencyRepository.deleteWithDependents(id)
                Unit.right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to delete currency: ${e.message}", e).left()
        }

    // 通貨を削除できない理由を返す（削除できる場合は null）。
    // 残高や取引ログを黙って消さないよう、0 以外の残高か取引ログが 1 件でもあれば拒否する
    private fun deletionBlocker(currency: Currency): KerriaError? {
        val defaultId = configManager.getConfig().economy.defaultCurrencyId
        val nonZeroBalances = currencyRepository.countNonZeroBalances(currency.id)
        val logs = currencyRepository.countTransactionLogs(currency.id)
        return when {
            currency.id == defaultId ->
                KerriaError.UnexpectedError("Cannot delete the default currency '${currency.name}'")
            nonZeroBalances > 0 ->
                KerriaError.UnexpectedError(
                    "Cannot delete currency '${currency.name}': " +
                        "$nonZeroBalances account(s) still hold a non-zero balance",
                )
            logs > 0 ->
                KerriaError.UnexpectedError(
                    "Cannot delete currency '${currency.name}': $logs transaction log(s) reference it",
                )
            else -> null
        }
    }
}
