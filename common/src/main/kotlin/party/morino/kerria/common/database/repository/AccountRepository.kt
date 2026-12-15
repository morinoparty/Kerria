package party.morino.kerria.common.database.repository

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.lowerCase
import org.jetbrains.exposed.v1.core.minus
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import party.morino.kerria.api.account.Account
import party.morino.kerria.api.account.AccountType
import party.morino.kerria.common.database.table.AccountBalanceTable
import party.morino.kerria.common.database.table.AccountTable
import java.math.BigDecimal
import java.util.UUID

/**
 * アカウントのDB操作を集約するリポジトリ
 */
class AccountRepository {
    /**
     * プレイヤーUUIDからアカウントを検索する
     */
    fun findByPlayerUniqueId(uuid: UUID): Account? =
        AccountTable
            .selectAll()
            .where { AccountTable.playerUniqueId eq uuid.toString() }
            .map { it.toAccount() }
            .firstOrNull()

    /**
     * アカウント名と種別からアカウントを検索する
     *
     * name には一意制約がないため、同名・同種別の行が複数ある場合は最も古い行（UUID v7 の昇順）を返す。
     */
    fun findByName(
        name: String,
        accountType: AccountType,
    ): Account? =
        AccountTable
            .selectAll()
            .where { (AccountTable.name eq name) and (AccountTable.accountType eq accountType.name) }
            .orderBy(AccountTable.id, SortOrder.ASC)
            .limit(1)
            .map { it.toAccount() }
            .firstOrNull()

    /**
     * アカウント名に一致するアカウントを種別を問わず検索する
     *
     * 同名で別種別のアカウントがあるかの確認に使う。最も古い行（UUID v7 の昇順）を返す。
     */
    fun findAnyByName(name: String): Account? =
        AccountTable
            .selectAll()
            .where { AccountTable.name eq name }
            .orderBy(AccountTable.id, SortOrder.ASC)
            .limit(1)
            .map { it.toAccount() }
            .firstOrNull()

    /**
     * プレイヤー名からPLAYERアカウントを検索する（大文字小文字を区別しない）
     *
     * Bukkit のプロファイルキャッシュに依存せず、Kerria が保持するアカウント名から
     * オフラインプレイヤーを解決するために使用する。
     * 同じ名前の PLAYER 行が複数ある場合はどれが目的のプレイヤーか判断できないため、
     * 誤送金を防ぐために null（見つからない）を返す。
     */
    fun findPlayerByName(name: String): Account? {
        val matches =
            AccountTable
                .selectAll()
                .where { playerNameMatches(name) }
                .limit(2)
                .map { it.toAccount() }
        return matches.singleOrNull()
    }

    /**
     * PLAYER アカウントに現在のプレイヤー名を割り当てる
     *
     * 名前変更後に古い名前が残ると、同じ名前を取得した別プレイヤーと名前検索で衝突する。
     * そのため、同じ名前（大文字小文字を区別しない）を持つ PLAYER 行の名前を NULL にしてから、
     * 対象アカウントに名前を設定する。トランザクション内から呼び出すこと。
     *
     * @param accountId 名前を設定する PLAYER アカウントのID
     * @param playerName 現在のプレイヤー名
     */
    fun assignPlayerName(
        accountId: UUID,
        playerName: String,
    ) {
        AccountTable.update(where = { playerNameMatches(playerName) }) {
            it[AccountTable.name] = null
        }
        AccountTable.update(where = { AccountTable.id eq accountId }) {
            it[AccountTable.name] = playerName
        }
    }

    /**
     * PLAYER 行のうち名前が一致するもの（大文字小文字を区別しない）を表す条件
     */
    private fun playerNameMatches(name: String): Op<Boolean> =
        (AccountTable.accountType eq AccountType.PLAYER.name) and
            (AccountTable.name.lowerCase() eq name.lowercase())

    /**
     * アカウントIDからアカウントを検索する
     */
    fun findById(accountId: UUID): Account? =
        AccountTable
            .selectAll()
            .where { AccountTable.id eq accountId }
            .map { it.toAccount() }
            .firstOrNull()

    /**
     * 新しいプレイヤーアカウントを作成する
     */
    fun create(
        playerUniqueId: UUID,
        playerName: String,
    ): Account {
        val id =
            AccountTable.insertAndGetId {
                it[AccountTable.accountType] = AccountType.PLAYER.name
                it[AccountTable.playerUniqueId] = playerUniqueId.toString()
                it[AccountTable.name] = playerName
            }
        return Account(
            accountId = id.value,
            accountType = AccountType.PLAYER,
            playerUniqueId = playerUniqueId,
            name = playerName,
        )
    }

    /**
     * 新しいサービスアカウントを作成する
     */
    fun createServiceAccount(
        serviceName: String,
        accountType: AccountType,
    ): Account {
        val id =
            AccountTable.insertAndGetId {
                it[AccountTable.accountType] = accountType.name
                it[AccountTable.name] = serviceName
            }
        return Account(
            accountId = id.value,
            accountType = accountType,
            playerUniqueId = null,
            name = serviceName,
        )
    }

    /**
     * 残高行を確保し、行ロックを取ったうえで残高を取得する
     *
     * 読み取りと書き込みの間に他のトランザクションが残高を変更しないようにする。
     * SELECT ... FOR UPDATE に対応しない DB（SQLite）では通常の SELECT になるが、
     * SQLite は書き込みトランザクションを直列化するため同じ保証が得られる。
     */
    fun getBalanceForUpdate(
        accountId: UUID,
        currencyId: Int,
    ): BigDecimal {
        ensureBalanceRow(accountId, currencyId)
        val target = (AccountBalanceTable.accountId eq accountId) and (AccountBalanceTable.currencyId eq currencyId)
        return AccountBalanceTable
            .selectAll()
            .where(target)
            .forUpdate()
            .map { it[AccountBalanceTable.balance] }
            .firstOrNull()
            ?: BigDecimal.ZERO
    }

    /**
     * 指定アカウント・通貨の残高を取得する（未登録なら0）
     */
    fun getBalance(
        accountId: UUID,
        currencyId: Int,
    ): BigDecimal =
        AccountBalanceTable
            .selectAll()
            .where {
                (AccountBalanceTable.accountId eq accountId) and
                    (AccountBalanceTable.currencyId eq currencyId)
            }.map { it[AccountBalanceTable.balance] }
            .firstOrNull() ?: BigDecimal.ZERO

    /**
     * 残高行が存在しなければ初期値0で作成する（既にあれば何もしない）
     */
    fun ensureBalanceRow(
        accountId: UUID,
        currencyId: Int,
    ) {
        AccountBalanceTable.insertIgnore {
            it[AccountBalanceTable.accountId] = accountId
            it[AccountBalanceTable.currencyId] = currencyId
            it[AccountBalanceTable.balance] = BigDecimal.ZERO
        }
    }

    /**
     * 残高をアトミックに加算する（balance = balance + delta）
     *
     * @return 更新された行数（0の場合は行が存在しない）
     */
    fun addBalance(
        accountId: UUID,
        currencyId: Int,
        delta: BigDecimal,
    ): Int =
        AccountBalanceTable.update(
            where = {
                (AccountBalanceTable.accountId eq accountId) and
                    (AccountBalanceTable.currencyId eq currencyId)
            },
        ) {
            it.update(AccountBalanceTable.balance, AccountBalanceTable.balance plus delta)
        }

    /**
     * 残高をアトミックに減算する（残高チェック付き）
     *
     * balance >= amount の場合のみ balance = balance - amount を実行する。
     * @return 更新された行数（0の場合は残高不足または行が存在しない）
     */
    fun subtractBalance(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
    ): Int =
        AccountBalanceTable.update(
            where = {
                (AccountBalanceTable.accountId eq accountId) and
                    (AccountBalanceTable.currencyId eq currencyId) and
                    (AccountBalanceTable.balance greaterEq amount)
            },
        ) {
            it.update(AccountBalanceTable.balance, AccountBalanceTable.balance minus amount)
        }

    /**
     * 残高を直接設定する
     *
     * @return 更新された行数
     */
    fun setBalance(
        accountId: UUID,
        currencyId: Int,
        amount: BigDecimal,
    ): Int {
        ensureBalanceRow(accountId, currencyId)
        return AccountBalanceTable.update(
            where = {
                (AccountBalanceTable.accountId eq accountId) and
                    (AccountBalanceTable.currencyId eq currencyId)
            },
        ) {
            it[AccountBalanceTable.balance] = amount
        }
    }

    /**
     * 指定通貨の残高ランキングを取得する（残高降順）
     */
    fun getTopBalances(
        currencyId: Int,
        limit: Int,
        offset: Int,
    ): List<Pair<Account, BigDecimal>> =
        AccountBalanceTable
            .innerJoin(AccountTable)
            .selectAll()
            .where { AccountBalanceTable.currencyId eq currencyId }
            .orderBy(AccountBalanceTable.balance, SortOrder.DESC)
            .limit(limit)
            .offset(offset.toLong())
            .map { Pair(it.toAccount(), it[AccountBalanceTable.balance]) }

    /**
     * ResultRow を Account data class に変換する
     */
    private fun ResultRow.toAccount(): Account {
        val type = AccountType.valueOf(this[AccountTable.accountType])
        val playerUidStr = this[AccountTable.playerUniqueId]
        return Account(
            accountId = this[AccountTable.id].value,
            accountType = type,
            playerUniqueId = playerUidStr?.let { UUID.fromString(it) },
            name = this[AccountTable.name],
        )
    }
}
