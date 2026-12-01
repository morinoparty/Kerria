package party.morino.kerria.addons.quickshop.listener

/**
 * ショップの取引メッセージを設定し、取引の終了後に元の値へ戻す処理
 *
 * 取引前イベントと取引後イベントにまたがってメッセージを設定するため、`withMessage` のようなブロックは使えない。
 * そこで、設定前に入っていた値（外側の `withMessage` などが設定した値）を覚えておき、解除するときはその値に戻す。
 *
 * 取引が途中で失敗すると取引後イベントが来ないため、次の取引の開始時、または次の tick に [endIfPending] で戻す。
 * 戻す時点で現在の値が自分の設定した値でなくなっている場合（外側の `withMessage` が既に終了した等）は、
 * 他の処理が設定した値を壊さないよう何もしない。
 *
 * 状態はスレッドごとに保持する（`TransactionContext` と同じ単位）。
 *
 * @param current 現在のスレッドのメッセージを取得する関数
 * @param set 現在のスレッドのメッセージを設定する関数
 * @param clear 現在のスレッドのメッセージを解除する関数
 */
internal class TradeMessageScope(
    private val current: () -> String?,
    private val set: (String) -> Unit,
    private val clear: () -> Unit,
) {
    // スレッドごとの、戻し待ちの取引メッセージ
    private val pending = ThreadLocal<PendingTradeMessage?>()

    /**
     * 取引のメッセージを設定する
     *
     * 前回の取引が失敗して戻し待ちのまま残っている場合は、先にそれを戻してから元の値を記録する。
     * 逆の順にすると、残っていた取引メッセージを「元の値」として記録してしまい、いつまでも解除されなくなる。
     *
     * @param message 取引に付けるメッセージ
     * @return 今回の設定を表すトークン（[endIfPending] に渡す）
     */
    fun begin(message: String): PendingTradeMessage {
        end()
        val token = PendingTradeMessage(message = message, previous = current())
        set(message)
        pending.set(token)
        return token
    }

    /**
     * 現在のスレッドで戻し待ちの取引メッセージがあれば、元の値に戻す
     */
    fun end() {
        pending.get()?.let { restore(it) }
    }

    /**
     * [token] がまだ戻し待ちのままなら、元の値に戻す
     *
     * 次の tick の後始末に使う。その間に新しい取引が始まっていれば、そちらの設定は変更しない。
     *
     * @param token [begin] が返したトークン
     */
    fun endIfPending(token: PendingTradeMessage) {
        if (pending.get() === token) restore(token)
    }

    /**
     * 取引メッセージを元の値に戻す
     *
     * 現在の値が自分の設定した値でなければ、他の処理が設定した値なので変更しない。
     */
    private fun restore(token: PendingTradeMessage) {
        pending.remove()
        if (current() !== token.message) return
        val previous = token.previous
        if (previous == null) clear() else set(previous)
    }
}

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
