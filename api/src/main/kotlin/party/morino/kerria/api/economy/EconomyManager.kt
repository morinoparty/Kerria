package party.morino.kerria.api.economy

import arrow.core.Either
import party.morino.kerria.api.error.KerriaError
import java.math.BigDecimal
import java.util.UUID

/**
 * 経済操作の中心となるインターフェース
 *
 * 入金・出金・送金のビジネスロジックを提供します。
 * バリデーション、残高チェック、取引ログ記録を一元管理します。
 *
 * 各メソッドの `message` と `treatePluginName` は取引ログに記録されます（[party.morino.kerria.api.log.LogManager.logTransaction] を参照）。
 * - `message` は MiniMessage 形式の文字列として保存され、取引履歴では色や装飾などのタグのみが解釈されます。
 *   プレイヤーの入力などをそのまま渡す場合は、呼び出し側でタグをエスケープしてください。
 * - `message` は 512 文字、`treatePluginName` は 128 文字を超えると切り詰めて記録されます。
 *   長さが原因で取引が失敗することはありません。
 */
interface EconomyManager {
    /**
     * 指定アカウントに入金する
     *
     * @param accountId 入金先アカウントのUUID
     * @param currencyId 通貨のID
     * @param amount 入金額
     * @param message 取引メモ（任意、MiniMessage 形式。512 文字を超える部分は切り詰める）
     * @param treatePluginName 取引を実行したプラグイン名（任意、128 文字を超える部分は切り詰める）
     * @return 入金後の残高、もしくはエラー
     */
    fun deposit(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String? = null,
        treatePluginName: String? = null,
    ): Either<KerriaError, BigDecimal>

    /**
     * 指定アカウントから出金する
     *
     * @param accountId 出金元アカウントのUUID
     * @param currencyId 通貨のID
     * @param amount 出金額
     * @param message 取引メモ（任意、MiniMessage 形式。512 文字を超える部分は切り詰める）
     * @param treatePluginName 取引を実行したプラグイン名（任意、128 文字を超える部分は切り詰める）
     * @return 出金後の残高、もしくはエラー
     */
    fun withdraw(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String? = null,
        treatePluginName: String? = null,
    ): Either<KerriaError, BigDecimal>

    /**
     * アカウント間で送金する
     *
     * @param fromAccountId 送金元アカウントのUUID
     * @param toAccountId 送金先アカウントのUUID
     * @param currencyId 通貨のID
     * @param amount 送金額
     * @param message 取引メモ（任意、MiniMessage 形式。512 文字を超える部分は切り詰める）
     * @param treatePluginName 取引を実行したプラグイン名（任意、128 文字を超える部分は切り詰める）
     * @return 成功時はUnit、失敗時はエラー
     */
    fun transfer(
        fromAccountId: UUID,
        toAccountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String? = null,
        treatePluginName: String? = null,
    ): Either<KerriaError, Unit>

    /**
     * 指定アカウントの残高を直接設定する（管理者用）
     *
     * 取引ログには設定後の残高ではなく、設定前の残高からの変化量（設定後 - 設定前）を記録します。
     * 入金は正、出金は負の金額で記録されるため、取引ログの金額を合計すると残高の変化と一致します。
     * 残高が変わらない場合、取引ログは記録しません。
     *
     * 一方、`KerriaTransactionEvent` / `KerriaTransactionCompletedEvent`（`SET_BALANCE`）の `amount` は
     * 変化量ではなく設定後の残高（目標の残高）です。
     *
     * @param accountId 対象アカウントのUUID
     * @param currencyId 通貨のID
     * @param amount 設定する残高
     * @param message 取引メモ（任意、MiniMessage 形式。512 文字を超える部分は切り詰める）
     * @param treatePluginName 取引を実行したプラグイン名（任意、128 文字を超える部分は切り詰める）
     * @return 設定後の残高、もしくはエラー
     */
    fun setBalance(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String? = null,
        treatePluginName: String? = null,
    ): Either<KerriaError, BigDecimal>
}
