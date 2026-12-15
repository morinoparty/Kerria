package party.morino.kerria.common.economy

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import party.morino.kerria.api.error.KerriaError
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 金額の桁数に関する共通ルール
 *
 * 残高・取引ログの金額カラムは `decimal(PRECISION, SCALE)` で定義されている。
 * DB へ書き込む前に金額をこの桁数へ切り捨てておくことで、残高の変化・取引ログ・イベントの
 * 金額が常に一致するようにする（DB 側の丸めで「出金したのに残高が減らない」状態を防ぐ）。
 *
 * 通貨の小数桁数（fractionalDigits）は表示用の設定であり、金額の丸めには使わない。
 */
object AmountScale {
    /** 金額カラムの全体の桁数 */
    const val PRECISION = 20

    /** 金額カラムの小数点以下の桁数 */
    const val SCALE = 4

    /** 通貨の小数桁数として設定できる最大値（金額カラムの小数点以下の桁数と同じ） */
    const val MAX_FRACTIONAL_DIGITS = SCALE

    /** 扱える金額の絶対値の上限（この値ちょうども含めて拒否する） */
    val UPPER_BOUND_EXCLUSIVE: BigDecimal = BigDecimal.TEN.pow(PRECISION - SCALE)

    /**
     * 金額を DB の小数桁数に切り捨てる
     *
     * @param amount 元の金額
     * @return 小数点以下 [SCALE] 桁に切り捨てた金額
     */
    fun normalize(amount: BigDecimal): BigDecimal = amount.setScale(SCALE, RoundingMode.DOWN)

    /**
     * 金額の絶対値が DB に保存できる範囲内か判定する
     *
     * @param amount 判定する金額
     * @return 範囲内なら true
     */
    fun isWithinRange(amount: BigDecimal): Boolean = amount.abs() < UPPER_BOUND_EXCLUSIVE

    /**
     * 正の金額として切り捨て・検証する（入金・出金・送金・変換用）
     *
     * @param amount 元の金額
     * @return 切り捨て後の金額。0 以下になる場合や上限以上の場合は [KerriaError.InvalidAmount]
     */
    fun normalizePositive(amount: BigDecimal): Either<KerriaError, BigDecimal> {
        val normalized = normalize(amount)
        return when {
            normalized.signum() <= 0 ->
                KerriaError.InvalidAmount(amount, "Amount must be at least $MIN_POSITIVE_TEXT").left()
            !isWithinRange(normalized) -> KerriaError.InvalidAmount(amount, TOO_LARGE_REASON).left()
            else -> normalized.right()
        }
    }

    /**
     * 0 以上の金額として切り捨て・検証する（残高設定用）
     *
     * @param amount 元の金額
     * @return 切り捨て後の金額。負の場合や上限以上の場合は [KerriaError.InvalidAmount]
     */
    fun normalizeNonNegative(amount: BigDecimal): Either<KerriaError, BigDecimal> {
        val normalized = normalize(amount)
        return when {
            normalized.signum() < 0 -> KerriaError.InvalidAmount(amount, "Amount cannot be negative").left()
            !isWithinRange(normalized) -> KerriaError.InvalidAmount(amount, TOO_LARGE_REASON).left()
            else -> normalized.right()
        }
    }

    /**
     * 通貨の小数桁数として有効な値か判定する
     *
     * @param digits 小数桁数
     * @return 0 以上 [MAX_FRACTIONAL_DIGITS] 以下なら true
     */
    fun isValidFractionalDigits(digits: Int): Boolean = digits in 0..MAX_FRACTIONAL_DIGITS

    /**
     * 通貨の小数桁数を、金額の切り捨てに使える範囲（0〜[SCALE]）に収める
     *
     * 既存データに範囲外の小数桁数が残っている場合でも安全に扱うために使う。
     *
     * @param digits 通貨の小数桁数
     * @return 0〜[SCALE] に収めた桁数
     */
    fun clampFractionalDigits(digits: Int): Int = digits.coerceIn(0, SCALE)

    // 最小の正の金額（小数点以下 SCALE 桁の 1）
    private val MIN_POSITIVE_TEXT: String = BigDecimal.ONE.movePointLeft(SCALE).toPlainString()

    // 上限以上の金額を拒否するときの理由
    private val TOO_LARGE_REASON: String = "Amount must be less than ${UPPER_BOUND_EXCLUSIVE.toPlainString()}"
}
