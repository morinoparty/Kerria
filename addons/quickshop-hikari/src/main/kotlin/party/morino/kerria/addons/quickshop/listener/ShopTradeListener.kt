package party.morino.kerria.addons.quickshop.listener

import com.ghostchu.quickshop.api.event.economy.ShopPurchaseEvent
import com.ghostchu.quickshop.api.event.economy.ShopSuccessPurchaseEvent
import com.ghostchu.quickshop.api.shop.Shop
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import party.morino.kerria.addons.quickshop.message.ShopTrade
import party.morino.kerria.addons.quickshop.message.ShopTradeMessageFactory
import party.morino.kerria.addons.quickshop.message.ShopTradeType
import party.morino.kerria.api.economy.TransactionContext

/**
 * QuickShop の取引イベントを購読し、取引内容を Kerria の取引ログに付けるリスナー
 *
 * QuickShop-Hikari は 1 回の取引を同じスレッドで次の順に処理する。
 * 1. [ShopPurchaseEvent]（取引前、キャンセル可能）
 * 2. Vault 経由の引き落とし・入金（ここで Kerria が取引ログを記録する）
 * 3. [ShopSuccessPurchaseEvent]（取引成功後）
 *
 * そのため 1 でメッセージを設定し、3 で解除する。
 * 解除では、1 の前に入っていた値（外側の `TransactionContext.withMessage` などが設定した値）に戻す。
 * 3 の時点で取引の送金は完了しているため、他のプラグインが 3 の中で行う Vault 取引にメッセージが付かないよう、
 * 3 では最も早い優先度（LOWEST）で解除する。
 *
 * 取引が途中で失敗すると 3 が呼ばれないため、次の取引の 1 の開始時と、次の tick のどちらか早いほうで解除する。
 * ただし、失敗した取引と同じ tick のうちに同じスレッドで行われた他の Vault 取引には、解除までの間メッセージが付いてしまう。
 * QuickShop は取引の失敗をイベントで通知しないため、アドオン側だけではこの間を無くせない。
 *
 * @property plugin 解除処理のスケジュールに使うアドオンのプラグイン
 */
class ShopTradeListener(
    private val plugin: Plugin,
) : Listener {
    // 取引メッセージの設定と、元の値への復元を行う
    private val messageScope =
        TradeMessageScope(
            current = { TransactionContext.currentMessage() },
            set = { TransactionContext.setMessage(it) },
            clear = { TransactionContext.clear() },
        )

    /**
     * 取引前に、これから行われる Vault 取引のメッセージを設定する
     *
     * 他のプラグインによるキャンセルや金額の変更が確定した後に動くよう、MONITOR で受け取る。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPurchase(event: ShopPurchaseEvent) {
        val trade =
            ShopTrade(
                purchaserName = event.purchaser.display,
                ownerName = event.shop.owner.display,
                itemName = itemName(event.shop.item),
                amount = tradedItemCount(event.amount, event.shop.shopStackingAmount),
                type = tradeType(event.shop),
            )
        // 前回の取引が失敗して残っていたメッセージは、ここで先に元の値へ戻される
        val token = messageScope.begin(ShopTradeMessageFactory.create(trade))
        // 取引が失敗して成功イベントが来なかった場合でも、次の tick には元の値へ戻す
        plugin.server.scheduler.runTask(plugin, Runnable { messageScope.endIfPending(token) })
    }

    /**
     * 取引成功後に、設定したメッセージを解除して元の値へ戻す
     *
     * このイベントは送金の完了後に呼ばれるため、他のリスナーより先に解除する。
     */
    @EventHandler(priority = EventPriority.LOWEST)
    fun onSuccess(
        @Suppress("UNUSED_PARAMETER") event: ShopSuccessPurchaseEvent,
    ) {
        messageScope.end()
    }

    /**
     * プレイヤーから見た取引の種類を判定する
     *
     * 買取ショップ（isBuying）ではプレイヤーがアイテムを売り、それ以外（販売ショップ）では購入する。
     */
    private fun tradeType(shop: Shop<*, *>): ShopTradeType = if (shop.isBuying) ShopTradeType.SALE else ShopTradeType.PURCHASE

    /**
     * アイテムの表示名を取得する
     *
     * custom_name、item_name の順に使い、どちらも無ければアイテムの ID を使う。
     */
    private fun itemName(item: ItemStack): String {
        val meta = item.itemMeta
        return resolveItemName(
            customName = meta?.customName(),
            itemName = meta?.takeIf { it.hasItemName() }?.itemName(),
            typeKey = item.type.key.value(),
        )
    }
}

/**
 * 取引されたアイテムの個数を求める
 *
 * QuickShop のイベントの数量はショップの単位（スタックショップではまとまりの数）なので、
 * 1 単位あたりのアイテム数を掛けてアイテムの個数にする。
 *
 * @param tradeAmount イベントの取引数量（ショップの単位）
 * @param stackingAmount 1 単位あたりのアイテム数（スタックショップでなければ 1）
 * @return 取引されたアイテムの個数
 */
internal fun tradedItemCount(
    tradeAmount: Int,
    stackingAmount: Int,
): Int = tradeAmount * stackingAmount

/**
 * ログに使うアイテム名を決める
 *
 * custom_name、item_name の順に使い、どちらも無ければアイテムの ID を使う。
 * 翻訳キーになってしまうため、バニラの名前（effectiveName など）は使わない。
 *
 * @param customName custom_name コンポーネント
 * @param itemName item_name コンポーネント
 * @param typeKey アイテムの ID
 * @return ログに使うアイテム名
 */
internal fun resolveItemName(
    customName: Component?,
    itemName: Component?,
    typeKey: String,
): String {
    val name = customName ?: itemName ?: return typeKey
    return PlainTextComponentSerializer.plainText().serialize(name)
}
