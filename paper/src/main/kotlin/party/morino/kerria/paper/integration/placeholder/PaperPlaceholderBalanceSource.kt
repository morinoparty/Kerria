package party.morino.kerria.paper.integration.placeholder

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.currency.Currency
import party.morino.kerria.api.currency.CurrencyManager
import party.morino.kerria.common.database.repository.AccountRepository
import party.morino.kerria.common.placeholder.PlaceholderBalanceSource
import java.math.BigDecimal
import java.util.UUID

/**
 * Paper 用のプレースホルダーの残高取得元
 *
 * 通貨は [CurrencyManager] から取得し、[arrow.core.Either] の失敗は null に畳み込む。
 * 残高はアカウントの検索と残高の取得を 1 つのトランザクションで行う。
 */
class PaperPlaceholderBalanceSource :
    PlaceholderBalanceSource,
    KoinComponent {
    private val accountRepository: AccountRepository by inject()
    private val currencyManager: CurrencyManager by inject()

    override fun defaultCurrency(): Currency? = currencyManager.getDefaultCurrency().getOrNull()

    override fun currencyById(id: Int): Currency? = currencyManager.getCurrency(id).getOrNull()

    override fun currencyByName(name: String): Currency? = currencyManager.getCurrencyByName(name).getOrNull()

    // DB 接続の失敗などでプレースホルダーの描画を止めないよう、例外は null に畳み込む
    override fun balance(
        playerUniqueId: UUID,
        currencyId: Int,
    ): BigDecimal? =
        runCatching {
            transaction {
                // アカウントが無いプレイヤーは 0（失敗を表す null と区別する）
                accountRepository
                    .findByPlayerUniqueId(playerUniqueId)
                    ?.let { accountRepository.getBalance(it.accountId, currencyId) }
                    ?: BigDecimal.ZERO
            }
        }.getOrNull()
}
