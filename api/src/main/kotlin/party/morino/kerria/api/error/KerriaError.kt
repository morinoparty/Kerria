package party.morino.kerria.api.error

import java.math.BigDecimal

/**
 * Kerriaプラグインの全エラー型を定義する sealed hierarchy
 *
 * 各サブクラスはエラーの種類ごとに分類され、
 * Either<KerriaError, T> パターンで型安全なエラーハンドリングを実現します。
 */
sealed class KerriaError(
    message: String,
) : Exception(message) {
    // --- Account ---

    /** 指定されたIDのアカウントが見つからない */
    class AccountNotFound(
        val identifier: String,
    ) : KerriaError("Account not found: $identifier")

    /** 指定されたUUIDのプレイヤーが既に存在する */
    class PlayerAlreadyExists(
        val uuid: String,
    ) : KerriaError("Player already exists: $uuid")

    // --- Bank ---

    /** 指定された名前の銀行が見つからない */
    class BankNotFound(
        val name: String,
    ) : KerriaError("Bank not found: $name")

    /** 同名の銀行が既に存在する */
    class BankAlreadyExists(
        val name: String,
    ) : KerriaError("Bank already exists: $name")

    // --- Economy ---

    /** 残高不足 */
    class InsufficientBalance(
        val required: BigDecimal,
        val actual: BigDecimal,
    ) : KerriaError("Insufficient balance: required=$required, actual=$actual")

    /** 不正な金額 */
    class InvalidAmount(
        val amount: BigDecimal,
        val reason: String,
    ) : KerriaError("Invalid amount: $amount ($reason)")

    /** 自分自身への送金 */
    class TransferToSelf : KerriaError("Cannot transfer to self")

    // --- Currency ---

    /** 通貨が見つからない */
    class CurrencyNotFound(
        val currencyId: String,
    ) : KerriaError("Currency not found: $currencyId")

    /** 同名の通貨が既に存在する */
    class CurrencyAlreadyExists(
        val name: String,
    ) : KerriaError("Currency already exists: $name")

    // --- Database ---

    /** データベース操作エラー */
    class DatabaseError(
        override val message: String,
        override val cause: Throwable? = null,
    ) : KerriaError(message)

    // --- Config ---

    /** 設定ファイル読み込みエラー */
    class ConfigLoadError(
        override val message: String,
    ) : KerriaError(message)

    // --- General ---

    /** 予期しないエラー */
    class UnexpectedError(
        override val message: String,
        override val cause: Throwable? = null,
    ) : KerriaError(message)
}
