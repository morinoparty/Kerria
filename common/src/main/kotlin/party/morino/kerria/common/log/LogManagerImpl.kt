package party.morino.kerria.common.log

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.error.KerriaError
import party.morino.kerria.api.log.LogManager
import party.morino.kerria.api.log.TransactionLog
import party.morino.kerria.common.database.repository.TransactionLogRepository
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.UUID

/**
 * 取引ログ管理機能の実装クラス
 *
 * DB例外をKerriaErrorに変換して返す。
 *
 * メッセージとプラグイン名はカラムの長さを超えると DB への書き込みが失敗し、
 * 呼び出し元の残高操作までロールバックされてしまうため、記録前にここで一括して切り詰める。
 */
class LogManagerImpl :
    LogManager,
    KoinComponent {
    private val transactionLogRepository: TransactionLogRepository by inject()

    override fun logTransaction(
        fromAccountId: UUID,
        toAccountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
        message: String?,
        treatePluginName: String?,
        timestamp: LocalDateTime,
    ): Either<KerriaError, Unit> =
        runCatching {
            transaction {
                transactionLogRepository.create(
                    fromAccountId,
                    toAccountId,
                    currencyId,
                    amount,
                    message?.let(::truncateMessage),
                    treatePluginName?.let(::truncatePluginName),
                    timestamp,
                )
                Unit.right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to log transaction: ${e.message}", e).left()
        }

    override fun getTransactionHistory(
        accountId: UUID,
        limit: Int,
        offset: Int,
    ): Either<KerriaError, List<TransactionLog>> =
        runCatching {
            transaction {
                transactionLogRepository.findByAccountId(accountId, limit, offset).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to get transaction history: ${e.message}", e).left()
        }

    override fun countLogsOlderThan(cutoff: LocalDateTime): Either<KerriaError, Long> =
        runCatching {
            transaction {
                transactionLogRepository.countOlderThan(cutoff).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to count transaction logs: ${e.message}", e).left()
        }

    override fun deleteLogsOlderThan(cutoff: LocalDateTime): Either<KerriaError, Int> =
        runCatching {
            transaction {
                transactionLogRepository.deleteOlderThan(cutoff).right()
            }
        }.getOrElse { e ->
            KerriaError.DatabaseError("Failed to delete transaction logs: ${e.message}", e).left()
        }

    /** 取引ログに保存できる値の長さと、切り詰め処理 */
    companion object {
        /** message カラム（varchar(512)）に保存できる最大文字数 */
        const val MESSAGE_MAX_LENGTH = 512

        /** treate_plugin_name カラム（varchar(128)）に保存できる最大文字数 */
        const val PLUGIN_NAME_MAX_LENGTH = 128

        /** 切り詰めたメッセージの末尾に付ける省略記号 */
        const val ELLIPSIS = "…"

        // MiniMessage のエスケープ文字とタグの開始・終了文字
        private const val ESCAPE = '\\'
        private const val TAG_OPEN = '<'
        private const val TAG_CLOSE = '>'

        /**
         * 取引メッセージを message カラムに収まる長さに切り詰める
         *
         * メッセージは MiniMessage 形式で保存されるため、切り詰めた結果も同じ形式として読めるように、
         * 途中で切れたタグ（閉じていない `<`）と対になっていないエスケープ文字（末尾の `\`）を取り除き、
         * 末尾に [ELLIPSIS] を付ける。サロゲートペアの途中でも切らない。
         *
         * @param message 保存形式のメッセージ
         * @return 最大長以下のメッセージ（最大長以下ならそのまま返す）
         */
        fun truncateMessage(message: String): String {
            if (message.length <= MESSAGE_MAX_LENGTH) return message
            var cut = takeChars(message, MESSAGE_MAX_LENGTH - ELLIPSIS.length)
            // 閉じていないタグは途中で切れているため、タグの開始位置から後ろを取り除く
            val open = lastUnescapedIndexOf(cut, TAG_OPEN)
            if (open >= 0 && cut.indexOf(TAG_CLOSE, open) < 0) {
                cut = cut.substring(0, open)
            }
            // 末尾のエスケープ文字が対になっていない場合は、直後の文字が失われているため取り除く
            if (trailingEscapeCount(cut) % 2 == 1) {
                cut = cut.dropLast(1)
            }
            return cut + ELLIPSIS
        }

        /**
         * プラグイン名を treate_plugin_name カラムに収まる長さに切り詰める
         *
         * @param name プラグイン名
         * @return 最大長以下のプラグイン名
         */
        fun truncatePluginName(name: String): String = takeChars(name, PLUGIN_NAME_MAX_LENGTH)

        // 先頭から最大 length 文字を取り出す（サロゲートペアの上位だけが末尾に残らないようにする）
        private fun takeChars(
            value: String,
            length: Int,
        ): String {
            if (value.length <= length) return value
            val cut = value.take(length)
            return if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        }

        // エスケープされていない target の最後の位置を返す（見つからなければ -1）
        private fun lastUnescapedIndexOf(
            value: String,
            target: Char,
        ): Int {
            var index = value.lastIndexOf(target)
            while (index >= 0 && trailingEscapeCount(value.substring(0, index)) % 2 == 1) {
                index = if (index == 0) -1 else value.lastIndexOf(target, index - 1)
            }
            return index
        }

        // 文字列の末尾に連続するエスケープ文字の数を返す
        private fun trailingEscapeCount(value: String): Int = value.length - value.trimEnd(ESCAPE).length
    }
}
