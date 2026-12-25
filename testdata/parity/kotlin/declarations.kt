package sample.billing

import java.util.UUID

/**
 * An amount of money in minor units.
 *
 * Amounts of different currencies are never added implicitly.
 *
 * @param minor amount in cents
 * @property currency ISO 4217 code,
 *   always upper case
 */
@Serializable
@Suppress("MagicNumber", "TooManyFunctions")
data class Money(
    val minor: Long, // may be negative
    val currency: String = "EUR",
) : Comparable<Money> {

    init {
        require(currency.length == 3) { "Not a currency: $currency" }
    }

    constructor(amount: String) : this(
        amount.substringBefore(' ').toLong(),
        amount.substringAfter(' '),
    ) {
        println("Parsed $amount")
    }

    /**
     * Adds [other] to this amount, keeping its [Money.currency].
     *
     * Only valid if <i>both</i> satisfy <code>minor &lt; Long.MAX_VALUE</code>.
     *
     * @param other summand in the same currency
     * @return the sum
     * @throws IllegalArgumentException if the
     *   currencies differ
     */
    @Throws(IllegalArgumentException::class) operator fun plus(other: Money): Money {
        require(currency == other.currency)
        return copy(minor = minor + other.minor)
    }

    /** One-liners stay as they are, however long their documentation. */
    override fun compareTo(other: Money): Int = minor.compareTo(other.minor)

    /** Well-known amounts. */
    companion object {
        val ZERO = Money(0)
    }
}

// Converts between currencies.
// Rates are refreshed daily.
fun interface Converter {
    fun convert(money: Money, target: String): Money
}

sealed interface Payment {
    val id: UUID

    data object Free : Payment {
        override val id: UUID = UUID(0, 0)
    }

    class Card(
        override val id: UUID,
        val number: String,
    ) : Payment
}

enum class Operation(val symbol: String) {
    /** Adds both operands. */
    PLUS("+") {
        override fun apply(a: Int, b: Int) = a + b
    },
    MINUS("-") {
        override fun apply(a: Int, b: Int) = a - b
    },
    ;

    abstract fun apply(a: Int, b: Int): Int
}

@Target(AnnotationTarget.FUNCTION)
annotation class Audited(
    val reason: String,
)

@JvmInline
value class Percent(val value: Int) {
    init {
        check(value in 0..100)
    }
}

object Registry {
    private val converters = mutableListOf<Converter>()
}

typealias Rates =
    Map<Pair<String, String>, Double>
