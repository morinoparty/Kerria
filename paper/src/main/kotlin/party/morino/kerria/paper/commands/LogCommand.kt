package party.morino.kerria.paper.commands

import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.entity.Player
import org.incendo.cloud.annotations.Command
import org.incendo.cloud.annotations.Default
import org.incendo.cloud.annotations.Flag
import org.incendo.cloud.annotations.Permission
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.KerriaAPI
import party.morino.kerria.api.files.MessageManager
import party.morino.kerria.api.log.TransactionLog
import party.morino.kerria.paper.commands.target.TargetAccountResolver
import party.morino.kerria.paper.message.TransactionMessageFormatter
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * 取引履歴コマンド
 *
 * /kerria log [page]         - 自分の取引履歴
 * /kerria log player <player> [page] - 他人の取引履歴（管理者権限が必要）
 * /kerria log clear <days> [--confirm] - 指定日数より前の取引ログを削除（管理者権限が必要）
 */
@Command("kerria")
class LogCommand : KoinComponent {
    private val api: KerriaAPI by inject()
    private val messages: MessageManager by inject()

    // 日時フォーマット
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")

    @Command("log [page]")
    @Permission("kerria.log")
    @Suppress("UnstableApiUsage")
    fun logSelf(
        stack: CommandSourceStack,
        @Default("1") page: Int,
    ) {
        val sender = stack.sender
        if (sender !is Player) {
            sender.sendMessage(messages.get("common.player-only"))
            return
        }

        // 自分のアカウントを取得
        val account =
            api.getAccountManager().getAccount(sender.uniqueId).getOrNull() ?: run {
                sender.sendMessage(messages.get("common.account-not-found"))
                return
            }

        showLogs(sender, account.name ?: sender.name, account.accountId, page) { "/kerria log $it" }
    }

    @Command("log player <player> [page]")
    @Permission("kerria.admin.log")
    @Suppress("UnstableApiUsage")
    fun logOther(
        stack: CommandSourceStack,
        player: String,
        @Default("1") page: Int,
    ) {
        val sender = stack.sender

        // 対象アカウントを解決（キャッシュ非依存でオフラインプレイヤーも解決可能）
        val account =
            TargetAccountResolver.resolve(api, player) ?: run {
                sender.sendMessage(messages.get("common.player-not-found", "player" to player))
                return
            }

        // 次ページのリンクは入力された名前で組み立て、同じ対象を同じ方法で再解決させる
        showLogs(sender, account.name ?: player, account.accountId, page) { "/kerria log player $player $it" }
    }

    @Command("log clear <days>")
    // ログの削除は取り消せないため、他プレイヤーの履歴の閲覧（kerria.admin.log）とは別の権限にする
    @Permission("kerria.admin.log.clear")
    @Suppress("UnstableApiUsage")
    fun clear(
        stack: CommandSourceStack,
        days: Int,
        @Flag("confirm") confirm: Boolean,
    ) {
        val sender = stack.sender

        // 日数は 1 以上のみ受け付ける（0 以下だとすべてのログが対象になりうるため）
        if (days < 1) {
            sender.sendMessage(messages.get("log.clear.invalid-days"))
            return
        }
        // 指定日数より前（基準日時より古い）のログが削除対象
        val cutoff = LocalDateTime.now().minusDays(days.toLong())
        val logManager = api.getLogManager()

        // 確認前は対象件数を表示し、クリックで確認付きのコマンドを実行できるようにする
        if (!confirm) {
            val count =
                logManager.countLogsOlderThan(cutoff).getOrNull() ?: run {
                    sender.sendMessage(messages.get("log.clear.failed", "error" to "count failed"))
                    return
                }
            if (count == 0L) {
                sender.sendMessage(messages.get("log.clear.nothing", "days" to days.toString()))
                return
            }
            // クリックコマンドはコード側で組み立てる（テンプレート内のタグ引数は解決されないため）
            sender.sendMessage(
                messages
                    .get("log.clear.confirm", "count" to count.toString(), "days" to days.toString())
                    .clickEvent(ClickEvent.runCommand("/kerria log clear $days --confirm")),
            )
            return
        }

        // 確認済みのため削除を実行する
        logManager.deleteLogsOlderThan(cutoff).fold(
            ifLeft = { error ->
                sender.sendMessage(messages.get("log.clear.failed", "error" to (error.message ?: "")))
            },
            ifRight = { deleted ->
                sender.sendMessage(
                    messages.get("log.clear.success", "count" to deleted.toString(), "days" to days.toString()),
                )
            },
        )
    }

    /**
     * 取引ログの表示処理
     *
     * @param nextPageCommand 次ページのページ番号から、クリック時に実行するコマンドを組み立てる関数
     */
    private fun showLogs(
        sender: org.bukkit.command.CommandSender,
        playerName: String,
        accountId: java.util.UUID,
        page: Int,
        nextPageCommand: (Int) -> String,
    ) {
        // ページバリデーション（オフセットが Int をオーバーフローしないよう上限も設ける）
        val safePage = clampPage(page)
        val offset = (safePage - 1) * PAGE_SIZE

        // 次ページの有無を判定するため、1件多く取得する
        val fetched =
            api.getLogManager().getTransactionHistory(accountId, PAGE_SIZE + 1, offset).getOrNull() ?: run {
                sender.sendMessage(messages.get("log.fetch-failed"))
                return
            }
        val hasNextPage = fetched.size > PAGE_SIZE
        val logs = fetched.take(PAGE_SIZE)

        if (logs.isEmpty()) {
            sender.sendMessage(messages.get("log.empty"))
            return
        }

        // ヘッダー表示
        sender.sendMessage(
            messages.get("log.header", "player" to playerName, "page" to safePage.toString()),
        )

        // 各ログを表示
        logs.forEach { log ->
            val time = log.timestamp.format(dateFormatter)
            val currency = api.getCurrencyManager().getCurrency(log.currencyId).getOrNull()
            // 送金方向で色分けするテンプレートと、符号を除いた表示用の金額を選ぶ（出金=赤マイナス、入金=緑プラス）
            val (key, displayAmount) = resolveEntry(log, accountId)
            val amountStr = currency?.format(displayAmount) ?: displayAmount.toPlainString()

            // プラグイン名は色をテンプレート側に持たせ、値はプレーンで渡す
            val pluginText = log.treatePluginName?.let { "[$it]" } ?: ""
            // メッセージは MiniMessage 形式で保存されているため、装飾系タグのみ解釈して表示する
            val messageComponent =
                log.message?.let { TransactionMessageFormatter.renderStyleOnly(it) }
                    ?: Component.empty()

            sender.sendMessage(
                messages.get(
                    key,
                    mapOf("message" to messageComponent),
                    "time" to time,
                    "amount" to amountStr,
                    "plugin" to pluginText,
                ),
            )
        }

        // フッター表示（次ページが存在する場合のみ）
        if (hasNextPage) {
            val nextPage = safePage + 1
            // クリックコマンドはコード側で組み立てる（テンプレート内のタグ引数は解決されないため）
            sender.sendMessage(
                messages
                    .get("log.next-page", "page" to nextPage.toString())
                    .clickEvent(ClickEvent.runCommand(nextPageCommand(nextPage))),
            )
        }
    }

    companion object {
        // 1ページあたりの表示件数
        internal const val PAGE_SIZE = 10

        // オフセット（(page - 1) * PAGE_SIZE）が Int に収まる最大ページ
        internal const val MAX_PAGE = Int.MAX_VALUE / PAGE_SIZE + 1

        /**
         * 入力されたページ番号を 1..[MAX_PAGE] の範囲に収める
         *
         * 上限を超えるページはオフセットが負の値にオーバーフローし、取得に失敗するため、
         * 範囲外のページは空のページとして扱われる位置に丸める。
         */
        internal fun clampPage(page: Int): Int = page.coerceIn(1, MAX_PAGE)

        /**
         * 取引ログ 1 件の表示に使うテンプレートのキーと、表示用の金額を決める
         *
         * 入金・出金・残高設定・通貨変換は送金元と送金先が同じアカウントで記録され、
         * 出金側は負の金額で保存されるため、方向ではなく金額の符号でテンプレートを選ぶ。
         * テンプレート側で +/- を付けるため、金額は絶対値で返す。
         *
         * @param log 表示する取引ログ
         * @param accountId 履歴を表示しているアカウントの UUID
         * @return テンプレートのキーと表示用の金額の組
         */
        internal fun resolveEntry(
            log: TransactionLog,
            accountId: UUID,
        ): Pair<String, BigDecimal> {
            val outgoing =
                if (log.fromAccountId == log.toAccountId) {
                    log.amount.signum() < 0
                } else {
                    log.fromAccountId == accountId
                }
            val key = if (outgoing) "log.entry.outgoing" else "log.entry.incoming"
            return key to log.amount.abs()
        }
    }
}
