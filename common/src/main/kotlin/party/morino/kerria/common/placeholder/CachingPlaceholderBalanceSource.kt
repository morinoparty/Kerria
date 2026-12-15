package party.morino.kerria.common.placeholder

import party.morino.kerria.api.currency.Currency
import java.math.BigDecimal
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 取得結果を短時間キャッシュする [PlaceholderBalanceSource] のデコレーター
 *
 * スコアボードやタブリストは同じプレースホルダーを短い間隔で何度も描画するため、
 * 描画のたびにデータベースへ問い合わせないよう、残高を (プレイヤー, 通貨) ごとに、通貨を ID・名前ごとに保持する。
 * 残高の取得に失敗した（null が返った）場合はキャッシュせず、期限切れでも直前に取得できた値があればそれを返す。
 * 通貨の検索で null が返った場合は「存在しない」とみなし、保持していた値も破棄する。
 *
 * @param delegate 実際の取得元
 * @param balanceTtl 残高を保持する時間
 * @param currencyTtl 通貨を保持する時間
 * @param nanoTime 現在時刻（ナノ秒）を返す関数。テストで差し替えるためのもの
 */
class CachingPlaceholderBalanceSource(
    private val delegate: PlaceholderBalanceSource,
    private val balanceTtl: Duration = DEFAULT_BALANCE_TTL,
    private val currencyTtl: Duration = DEFAULT_CURRENCY_TTL,
    private val nanoTime: () -> Long = System::nanoTime,
) : PlaceholderBalanceSource {
    // 期限付きの値
    private data class Entry<T : Any>(
        val value: T,
        val loadedAt: Long,
    )

    // 残高のキャッシュキー
    private data class BalanceKey(
        val playerUniqueId: UUID,
        val currencyId: Int,
    )

    private val balances = ConcurrentHashMap<BalanceKey, Entry<BigDecimal>>()
    private val currenciesById = ConcurrentHashMap<Int, Entry<Currency>>()
    private val currenciesByName = ConcurrentHashMap<String, Entry<Currency>>()

    // デフォルト通貨は ID が実装ごとに異なるため、専用のキャッシュを持つ
    private val defaultCurrencyCache = ConcurrentHashMap<Unit, Entry<Currency>>()

    override fun defaultCurrency(): Currency? =
        cached(defaultCurrencyCache, Unit, currencyTtl) {
            delegate.defaultCurrency()
        }

    override fun currencyById(id: Int): Currency? =
        cached(currenciesById, id, currencyTtl) {
            delegate.currencyById(id)
        }

    override fun currencyByName(name: String): Currency? =
        cached(currenciesByName, name, currencyTtl) {
            delegate.currencyByName(name)
        }

    override fun balance(
        playerUniqueId: UUID,
        currencyId: Int,
    ): BigDecimal? =
        cached(balances, BalanceKey(playerUniqueId, currencyId), balanceTtl, staleOnNull = true) {
            delegate.balance(playerUniqueId, currencyId)
        }

    /** 保持しているすべての値を破棄する */
    fun invalidateAll() {
        balances.clear()
        currenciesById.clear()
        currenciesByName.clear()
        defaultCurrencyCache.clear()
    }

    /**
     * 期限内の値があればそれを返し、無ければ [load] で取得して保持する
     *
     * [staleOnNull] が true のときは、[load] が null を返した（取得に失敗した）場合に期限切れの値があればそれを返す。
     * 通貨の検索では null が「存在しない」も意味するため、削除・改名後に古い通貨を返し続けないよう false にする。
     */
    private fun <K : Any, V : Any> cached(
        cache: ConcurrentHashMap<K, Entry<V>>,
        key: K,
        ttl: Duration,
        staleOnNull: Boolean = false,
        load: () -> V?,
    ): V? {
        val now = nanoTime()
        val current = cache[key]
        if (current != null && now - current.loadedAt < ttl.toNanos()) return current.value
        val loaded = load()
        when {
            loaded != null -> cache[key] = Entry(loaded, now)
            // 取得に失敗した場合は直前の値をもう 1 期間使い、DB 障害中に描画のたびに再取得（タイムアウト待ち）しないようにする
            staleOnNull && current != null -> cache[key] = current.copy(loadedAt = now)
            else -> cache.remove(key)
        }
        evictExpired(cache, now, ttl)
        return loaded ?: current?.value?.takeIf { staleOnNull }
    }

    // 退出したプレイヤーの残高などが溜まり続けないよう、件数が多いときだけ期限切れの値を捨てる
    private fun <K : Any, V : Any> evictExpired(
        cache: ConcurrentHashMap<K, Entry<V>>,
        now: Long,
        ttl: Duration,
    ) {
        if (cache.size <= EVICTION_THRESHOLD) return
        cache.values.removeIf { now - it.loadedAt >= ttl.toNanos() }
    }

    /** 既定値 */
    companion object {
        /** 残高を保持する既定の時間 */
        val DEFAULT_BALANCE_TTL: Duration = Duration.ofSeconds(1)

        /** 通貨を保持する既定の時間 */
        val DEFAULT_CURRENCY_TTL: Duration = Duration.ofSeconds(10)

        // 期限切れの値を掃除し始める件数
        private const val EVICTION_THRESHOLD = 4096
    }
}
