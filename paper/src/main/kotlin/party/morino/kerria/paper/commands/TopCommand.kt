package party.morino.kerria.paper.commands

import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.event.ClickEvent
import org.incendo.cloud.annotations.Command
import org.incendo.cloud.annotations.Default
import org.incendo.cloud.annotations.Permission
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import party.morino.kerria.api.KerriaAPI
import party.morino.kerria.api.files.MessageManager

/**
 * 残高ランキングコマンド
 *
 * /kerria top [currencyId] [page]
 */
@Command("kerria")
class TopCommand : KoinComponent {
    private val api: KerriaAPI by inject()
    private val messages: MessageManager by inject()

    @Command("top [currencyId] [page]")
    @Permission("kerria.top")
    @Suppress("UnstableApiUsage")
    fun top(
        stack: CommandSourceStack,
        currencyId: Int?,
        @Default("1") page: Int,
    ) {
        val sender = stack.sender

        // 通貨を取得（省略時はデフォルト通貨）
        val currency =
            api.getCurrencyManager().getCurrencyOrDefault(currencyId).getOrNull() ?: run {
                sender.sendMessage(messages.get("common.currency-not-found"))
                return
            }

        // ページバリデーション（オフセットが Int をオーバーフローしないよう上限も設ける）
        val safePage = clampPage(page)
        val offset = (safePage - 1) * PAGE_SIZE

        // 次ページの有無を判定するため、1件多く取得する
        val fetched =
            api.getAccountManager().getTopBalances(currency.id, PAGE_SIZE + 1, offset).getOrNull() ?: run {
                sender.sendMessage(messages.get("top.fetch-failed"))
                return
            }
        val hasNextPage = fetched.size > PAGE_SIZE
        val entries = fetched.take(PAGE_SIZE)

        if (entries.isEmpty()) {
            sender.sendMessage(messages.get("top.empty"))
            return
        }

        // ヘッダー表示
        sender.sendMessage(
            messages.get("top.header", "currency" to currency.name, "page" to safePage.toString()),
        )

        // ランキング表示
        entries.forEachIndexed { index, (account, balance) ->
            val rank = offset + index + 1
            val name = account.name ?: "Unknown"
            val formatted = currency.format(balance)
            sender.sendMessage(
                messages.get(
                    "top.entry",
                    "rank" to rank.toString(),
                    "name" to name,
                    "amount" to formatted,
                ),
            )
        }

        // フッター表示（次ページが存在する場合のみ）
        if (hasNextPage) {
            val nextPage = safePage + 1
            // クリックコマンドはコード側で組み立てる（テンプレート内のタグ引数は解決されないため）
            sender.sendMessage(
                messages
                    .get("top.next-page", "page" to nextPage.toString())
                    .clickEvent(ClickEvent.runCommand("/kerria top ${currency.id} $nextPage")),
            )
        }
    }

    internal companion object {
        // 1ページあたりの表示件数
        const val PAGE_SIZE = 10

        // オフセット（(page - 1) * PAGE_SIZE）が Int に収まる最大ページ
        const val MAX_PAGE = Int.MAX_VALUE / PAGE_SIZE + 1

        /**
         * 入力されたページ番号を 1..[MAX_PAGE] の範囲に収める
         *
         * 上限を超えるページはオフセットが負の値にオーバーフローし、DB によってはエラーや
         * 1ページ目の誤表示になるため、範囲外のページは空のページとして扱われる位置に丸める。
         */
        fun clampPage(page: Int): Int = page.coerceIn(1, MAX_PAGE)
    }
}
