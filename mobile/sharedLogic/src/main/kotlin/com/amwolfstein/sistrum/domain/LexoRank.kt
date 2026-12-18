package com.amwolfstein.sistrum.domain

/**
 * LexoRank ported from the pinned desktop `Domain/Playlists/LexoRank.swift`,
 * itself from `github.com/misa198/lexorank-go` v1.0.2. The pinned source uses
 * base 36; the D-DOM-17 row says base-62, but the source and its vectors are
 * base-36, and the source wins. Rank strings are byte-compatible positions.
 */
class LexoRank private constructor(
    val bucket: Int,
    private val decimal: LexoDecimal,
) : Comparable<LexoRank> {
    fun next(): LexoRank {
        if (decimal == MIN_DECIMAL) return LexoRank(bucket, INITIAL_MIN)
        var value = LexoDecimal.of(decimal.ceil().adding(EIGHT_INTEGER))
        if (value.compare(MAX_DECIMAL) >= 0) value = LexoDecimal.between(decimal, MAX_DECIMAL)
        return LexoRank(bucket, value)
    }

    fun previous(): LexoRank {
        if (decimal == MAX_DECIMAL) return LexoRank(bucket, INITIAL_MAX)
        var value = LexoDecimal.of(decimal.floor().subtracting(EIGHT_INTEGER))
        if (value.compare(MIN_DECIMAL) <= 0) value = LexoDecimal.between(MIN_DECIMAL, decimal)
        return LexoRank(bucket, value)
    }

    fun between(other: LexoRank): LexoRank {
        if (bucket != other.bucket) throw InvalidRankException()
        return when (decimal.compare(other.decimal)) {
            0 -> throw InvalidRankException()
            1 -> LexoRank(bucket, LexoDecimal.between(other.decimal, decimal))
            else -> LexoRank(bucket, LexoDecimal.between(decimal, other.decimal))
        }
    }

    fun inNextBucket(): LexoRank = LexoRank((bucket + 1) % 3, decimal)

    override fun toString(): String {
        var value = decimal.formatted
        if (!value.contains(':')) value += ":"
        val radix = value.indexOf(':')
        if (radix < DECIMAL_DIGITS) value = "0".repeat(DECIMAL_DIGITS - radix) + value
        while (value.endsWith('0')) value = value.dropLast(1)
        return "${LexoInteger.DIGITS[bucket]}|$value"
    }

    override fun compareTo(other: LexoRank): Int {
        val bucketCompare = bucket.compareTo(other.bucket)
        return if (bucketCompare != 0) bucketCompare else decimal.compare(other.decimal)
    }

    override fun equals(other: Any?): Boolean = other is LexoRank && bucket == other.bucket && decimal == other.decimal

    override fun hashCode(): Int = 31 * bucket + decimal.hashCode()

    companion object {
        private const val DECIMAL_DIGITS = 6
        private val ZERO = LexoDecimal.parse("0")!!
        private val EIGHT_INTEGER = LexoInteger.of(1, listOf(8))
        private val MIN_DECIMAL = ZERO
        private val MAX_DECIMAL = LexoDecimal.parse("1000000")!!.subtracting(LexoDecimal.parse("1")!!)
        private val INITIAL_MIN = LexoDecimal.parse("100000")!!
        private val INITIAL_MAX = LexoDecimal.parse("y00000")!!

        val min = LexoRank(0, MIN_DECIMAL)
        val max = LexoRank(0, MAX_DECIMAL)
        val middle: LexoRank = min.between(max)

        fun parse(text: String): LexoRank? {
            val parts = text.split("|", limit = 2)
            if (parts.size != 2) return null
            val bucket = parts[0].toIntOrNull() ?: return null
            if (bucket !in 0..2) return null
            val decimal = LexoDecimal.parse(parts[1]) ?: return null
            return LexoRank(bucket, decimal)
        }
    }
}

class InvalidRankException : IllegalArgumentException("invalid rank")

private class LexoInteger private constructor(
    val sign: Int,
    val magnitude: List<Int>,
) {
    fun digit(index: Int): Int = magnitude.getOrElse(index) { 0 }

    val isZero: Boolean get() = sign == 0 && magnitude == listOf(0)

    fun negated(): LexoInteger = if (isZero) this else of(-sign, magnitude)

    fun adding(other: LexoInteger): LexoInteger {
        if (isZero) return other
        if (other.isZero) return this
        if (sign != other.sign) {
            return if (sign == -1) negated().subtracting(other).negated() else subtracting(other.negated())
        }
        return of(sign, add(magnitude, other.magnitude))
    }

    fun subtracting(other: LexoInteger): LexoInteger {
        if (isZero) return other.negated()
        if (other.isZero) return this
        if (sign != other.sign) {
            return if (sign == -1) negated().adding(other).negated() else adding(other.negated())
        }
        return when (compareMagnitude(magnitude, other.magnitude)) {
            0 -> ZERO
            -1 -> of(if (sign == -1) 1 else -1, subtract(other.magnitude, magnitude))
            else -> of(if (sign == -1) -1 else 1, subtract(magnitude, other.magnitude))
        }
    }

    fun multiplied(other: LexoInteger): LexoInteger {
        if (isZero) return this
        if (other.isZero) return other
        val resultSign = if (sign == other.sign) 1 else -1
        if (magnitude == listOf(1)) return of(resultSign, other.magnitude)
        if (other.magnitude == listOf(1)) return of(resultSign, magnitude)
        val result = MutableList(magnitude.size + other.magnitude.size) { 0 }
        for ((left, leftDigit) in magnitude.withIndex()) {
            for ((right, rightDigit) in other.magnitude.withIndex()) {
                result[left + right] += leftDigit * rightDigit
                while (result[left + right] >= BASE) {
                    result[left + right] -= BASE
                    result[left + right + 1] += 1
                }
            }
        }
        for (index in 0 until result.lastIndex) {
            while (result[index] >= BASE) {
                result[index] -= BASE
                result[index + 1] += 1
            }
        }
        return of(resultSign, result)
    }

    fun shiftedLeft(times: Int): LexoInteger {
        if (times == 0) return this
        if (times < 0) return shiftedRight(-times)
        return of(sign, List(times) { 0 } + magnitude)
    }

    fun shiftedRight(times: Int): LexoInteger {
        if (magnitude.size - times <= 0) return ZERO
        return of(sign, magnitude.drop(times))
    }

    fun compare(other: LexoInteger): Int =
        when {
            sign == -1 && other.sign == -1 -> {
                -compareMagnitude(magnitude, other.magnitude)
            }

            sign == -1 -> {
                -1
            }

            sign == 1 && other.sign == 1 -> {
                compareMagnitude(magnitude, other.magnitude)
            }

            sign == 1 -> {
                1
            }

            else -> {
                when (other.sign) {
                    -1 -> 1
                    1 -> -1
                    else -> 0
                }
            }
        }

    val formatted: String
        get() {
            if (isZero) return "0"
            val text = magnitude.asReversed().joinToString("") { DIGITS[it].toString() }
            return if (sign == -1) "-$text" else text
        }

    override fun equals(other: Any?): Boolean = other is LexoInteger && sign == other.sign && magnitude == other.magnitude

    override fun hashCode(): Int = 31 * sign + magnitude.hashCode()

    companion object {
        const val BASE = 36
        const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"
        val ZERO = of(0, listOf(0))
        val ONE = of(1, listOf(1))

        fun of(
            sign: Int,
            magnitude: List<Int>,
        ): LexoInteger {
            var count = magnitude.size
            while (count > 0 && magnitude[count - 1] == 0) count--
            return if (count == 0) LexoInteger(0, listOf(0)) else LexoInteger(sign, magnitude.take(count))
        }

        fun parse(text: String): LexoInteger? {
            if (text.isEmpty()) return ZERO
            var start = 0
            var sign = 1
            if (text[0] == '+') {
                start = 1
            } else if (text[0] == '-') {
                start = 1
                sign = -1
            }
            val magnitude = mutableListOf<Int>()
            for (index in text.lastIndex downTo start) {
                val digit = DIGITS.indexOf(text[index])
                if (digit < 0) return null
                magnitude.add(digit)
            }
            return of(sign, magnitude)
        }

        private fun add(
            left: List<Int>,
            right: List<Int>,
        ): List<Int> {
            val size = maxOf(left.size, right.size)
            val result = MutableList(size) { 0 }
            var carry = 0
            for (index in 0 until size) {
                var sum = left.getOrElse(index) { 0 } + right.getOrElse(index) { 0 } + carry
                carry = 0
                while (sum >= BASE) {
                    sum -= BASE
                    carry++
                }
                result[index] = sum
            }
            if (carry > 0) result.add(carry)
            return result
        }

        private fun subtract(
            left: List<Int>,
            right: List<Int>,
        ): List<Int> {
            val sum = add(left, complement(right, left.size)).toMutableList()
            sum[sum.lastIndex] = 0
            return add(sum, listOf(1))
        }

        private fun complement(
            magnitude: List<Int>,
            digits: Int,
        ): List<Int> {
            val result = MutableList(digits) { BASE - 1 }
            for (index in 0 until minOf(magnitude.size, digits)) result[index] = BASE - 1 - magnitude[index]
            return result
        }

        private fun compareMagnitude(
            left: List<Int>,
            right: List<Int>,
        ): Int {
            if (left.size != right.size) return if (left.size < right.size) -1 else 1
            for (index in left.lastIndex downTo 0) {
                if (left[index] != right[index]) return if (left[index] < right[index]) -1 else 1
            }
            return 0
        }
    }
}

private class LexoDecimal private constructor(
    val magnitude: LexoInteger,
    val scale: Int,
) {
    fun adding(other: LexoDecimal): LexoDecimal {
        val (left, right, scale) = aligned(this, other)
        return of(left.adding(right), scale)
    }

    fun subtracting(other: LexoDecimal): LexoDecimal {
        val (left, right, scale) = aligned(this, other)
        return of(left.subtracting(right), scale)
    }

    fun multiplied(other: LexoDecimal): LexoDecimal = of(magnitude.multiplied(other.magnitude), scale + other.scale)

    fun floor(): LexoInteger = magnitude.shiftedRight(scale)

    fun ceil(): LexoInteger {
        val exact = (0 until scale).all { magnitude.digit(it) == 0 }
        return if (exact) floor() else floor().adding(LexoInteger.ONE)
    }

    fun setScale(
        newScale: Int,
        ceiling: Boolean,
    ): LexoDecimal {
        if (newScale >= scale) return this
        val target = maxOf(0, newScale)
        var value = magnitude.shiftedRight(scale - target)
        if (ceiling) value = value.adding(LexoInteger.ONE)
        return of(value, target)
    }

    fun compare(other: LexoDecimal): Int {
        val (left, right, _) = aligned(this, other)
        return left.compare(right)
    }

    val formatted: String
        get() {
            var text = magnitude.formatted
            if (scale == 0) return text
            var head = ""
            if (text.firstOrNull() == '-' || text.firstOrNull() == '+') {
                head = text.first().toString()
                text = text.drop(1)
            }
            if (text.length < scale + 1) text = "0".repeat(scale + 1 - text.length) + text
            text = text.dropLast(scale) + ":" + text.takeLast(scale)
            return head + text
        }

    override fun equals(other: Any?): Boolean = other is LexoDecimal && magnitude == other.magnitude && scale == other.scale

    override fun hashCode(): Int = 31 * magnitude.hashCode() + scale

    companion object {
        val HALF = of(LexoInteger.of(1, listOf(LexoInteger.BASE / 2)), 1)

        fun of(
            integer: LexoInteger,
            scale: Int = 0,
        ): LexoDecimal {
            if (integer.isZero) return LexoDecimal(integer, 0)
            var zeros = 0
            while (zeros < scale && integer.digit(zeros) == 0) zeros++
            return LexoDecimal(integer.shiftedRight(zeros), scale - zeros)
        }

        fun parse(text: String): LexoDecimal? {
            val radixes = text.indices.filter { text[it] == ':' }
            if (radixes.size > 1) return null
            val radix = radixes.firstOrNull()
            if (radix == null) {
                val integer = LexoInteger.parse(text) ?: return null
                return of(integer)
            }
            val digits = text.removeRange(radix, radix + 1)
            val integer = LexoInteger.parse(digits) ?: return null
            return of(integer, text.length - radix - 1)
        }

        fun between(
            originalLeft: LexoDecimal,
            originalRight: LexoDecimal,
        ): LexoDecimal {
            var left = originalLeft
            var right = originalRight
            if (originalLeft.scale < originalRight.scale) {
                val truncated = originalRight.setScale(originalLeft.scale, ceiling = false)
                if (originalLeft.compare(truncated) >= 0) return mid(originalLeft, originalRight)
                right = truncated
            }
            if (originalLeft.scale > right.scale) {
                val truncated = originalLeft.setScale(right.scale, ceiling = true)
                if (truncated.compare(right) >= 0) return mid(originalLeft, originalRight)
                left = truncated
            }
            var scale = left.scale
            while (scale > 0) {
                val nextScale = scale - 1
                val nextLeft = left.setScale(nextScale, ceiling = true)
                val nextRight = right.setScale(nextScale, ceiling = false)
                val order = nextLeft.compare(nextRight)
                if (order == 0) return check(originalLeft, originalRight, nextLeft)
                if (order > 0) break
                scale = nextScale
                left = nextLeft
                right = nextRight
            }
            var result = check(originalLeft, originalRight, mid(left, right))
            var resultScale = result.scale
            while (resultScale > 0) {
                val nextScale = resultScale - 1
                val candidate = result.setScale(nextScale, ceiling = false)
                if (originalLeft.compare(candidate) >= 0 || candidate.compare(originalRight) >= 0) break
                result = candidate
                resultScale = nextScale
            }
            return result
        }

        private fun aligned(
            left: LexoDecimal,
            right: LexoDecimal,
        ): Triple<LexoInteger, LexoInteger, Int> {
            val scale = maxOf(left.scale, right.scale)
            return Triple(
                left.magnitude.shiftedLeft(scale - left.scale),
                right.magnitude.shiftedLeft(scale - right.scale),
                scale,
            )
        }

        private fun mid(
            left: LexoDecimal,
            right: LexoDecimal,
        ): LexoDecimal {
            val value = left.adding(right).multiplied(HALF)
            val scale = maxOf(left.scale, right.scale)
            if (value.scale > scale) {
                val down = value.setScale(scale, ceiling = false)
                if (down.compare(left) > 0) return down
                val up = value.setScale(scale, ceiling = true)
                if (up.compare(right) < 0) return up
            }
            return value
        }

        private fun check(
            lower: LexoDecimal,
            upper: LexoDecimal,
            value: LexoDecimal,
        ): LexoDecimal = if (lower.compare(value) >= 0 || value.compare(upper) >= 0) mid(lower, upper) else value
    }
}
