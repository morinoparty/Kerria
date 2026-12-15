package party.morino.kerria.addons.quickshop.listener

/**
 * [TradeMessageScope.begin] で設定した取引メッセージ
 *
 * 同じ文字列の別メッセージと区別するため、参照の同一性で比較する。
 *
 * @property message 設定した取引メッセージ
 * @property previous 設定する前に入っていたメッセージ（未設定なら null）
 */
internal class PendingTradeMessage(
    val message: String,
    val previous: String?,
)
