package party.morino.kerria.api.account

import arrow.core.Either
import party.morino.kerria.api.error.KerriaError
import java.math.BigDecimal
import java.util.UUID

/**
 * アカウント管理機能を提供するインターフェース
 *
 * プレイヤーおよびサービスのアカウント情報を管理し、
 * 残高の取得機能を提供します。
 * すべての操作は[Either]を返し、エラーハンドリングを型安全に行います。
 */
interface AccountManager {
    /**
     * プレイヤーのUUIDからアカウントを取得します
     *
     * @param playerUniqueId プレイヤーのUUID
     * @return アカウントの取得結果。成功時は[Account]、失敗時は[KerriaError]を返します
     */
    fun getAccount(playerUniqueId: UUID): Either<KerriaError, Account>

    /**
     * プレイヤー名からアカウントを取得します（大文字小文字を区別しません）
     *
     * Bukkit のプロファイルキャッシュに依存せずに解決するため、
     * サーバーにキャッシュされていないオフラインプレイヤーでも取得できます。
     *
     * @param playerName プレイヤー名
     * @return アカウントの取得結果。成功時は[Account]、失敗時は[KerriaError]を返します
     */
    fun getAccountByPlayerName(playerName: String): Either<KerriaError, Account>

    /**
     * プレイヤーのUUIDからアカウントを取得し、存在しない場合は作成します
     *
     * @param playerUniqueId プレイヤーのUUID
     * 既存アカウントの名前が [playerName] と異なる場合は名前を更新し、同じ名前（大文字小文字を区別しない）を
     * 持っていた他のプレイヤーアカウントの名前は解除します。そのため、[playerName] には現在の正しい名前
     * （参加時のプレイヤー名など）を渡してください。キャッシュ由来の古い名前を渡すと、別のプレイヤーから名前を奪います。
     *
     * @param playerName プレイヤーの現在の名前（新規作成時と名前の更新に使用）
     * @return アカウントの取得または作成結果
     */
    fun getOrCreateAccount(
        playerUniqueId: UUID,
        playerName: String,
    ): Either<KerriaError, Account>

    /**
     * サービス名からサービスアカウントを取得し、存在しない場合は作成します
     *
     * プラグインやシステムが通貨の発行・回収を行う際に使用するアカウントです。
     *
     * @param serviceName サービス名（例: "shop_plugin", "lottery"）
     * 同名のアカウントが別の種別（プレイヤー、銀行、別種別のサービス）で既に存在する場合は、
     * そのアカウントを返さずにエラーになります。
     *
     * @param accountType アカウント種別（SERVER, PLUGIN, SYSTEMのいずれか）
     * @return サービスアカウントの取得または作成結果
     */
    fun getOrCreateServiceAccount(
        serviceName: String,
        accountType: AccountType = AccountType.PLUGIN,
    ): Either<KerriaError, Account>

    /**
     * アカウントIDと通貨IDから残高を取得します
     *
     * @param accountId アカウントのUUID
     * @param currencyId 通貨のID
     * @return 残高の取得結果
     */
    fun getBalance(
        accountId: UUID,
        currencyId: Int,
    ): Either<KerriaError, BigDecimal>

    /**
     * 指定通貨の残高ランキングを取得します
     *
     * @param currencyId 通貨のID
     * @param limit 取得する最大件数
     * @param offset 取得開始位置
     * @return アカウントと残高のペアのリスト（残高降順）
     */
    fun getTopBalances(
        currencyId: Int,
        limit: Int = 10,
        offset: Int = 0,
    ): Either<KerriaError, List<Pair<Account, BigDecimal>>>
}
