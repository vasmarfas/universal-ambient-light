package io.github.muntashirakon.crypto.spake2

import org.bouncycastle.math.ec.rfc7748.X25519Field as Field
import org.bouncycastle.math.raw.Nat
import org.bouncycastle.util.Pack
import org.bouncycastle.util.encoders.Hex

internal class EdwardsPoint private constructor(
    private val x: IntArray,
    private val y: IntArray,
    private val z: IntArray,
    private val t: IntArray
) {
    // Полные формулы add-2008-hwcd-3 для расширенных координат с a = -1.
    operator fun plus(other: EdwardsPoint): EdwardsPoint {
        val a = product(difference(y, x), difference(other.y, other.x))
        val b = product(sum(y, x), sum(other.y, other.x))
        val c = product(twiceD, product(t, other.t))
        val d = product(z, other.z).also { Field.mul(it, 2, it) }
        val e = difference(b, a)
        val f = difference(d, c)
        val g = sum(d, c)
        val h = sum(b, a)
        return EdwardsPoint(product(e, f), product(g, h), product(f, g), product(e, h))
    }

    operator fun minus(other: EdwardsPoint): EdwardsPoint = this + EdwardsPoint(
        difference(zero, other.x), other.y, other.z, difference(zero, other.t)
    )

    operator fun times(scalar: IntArray): EdwardsPoint {
        var result = identity
        for (i in 255 downTo 0) {
            val doubled = result + result
            val added = doubled + this
            val mask = -((scalar[i ushr 5] ushr (i and 31)) and 1)
            Field.cmov(mask, added.x, 0, doubled.x, 0)
            Field.cmov(mask, added.y, 0, doubled.y, 0)
            Field.cmov(mask, added.z, 0, doubled.z, 0)
            Field.cmov(mask, added.t, 0, doubled.t, 0)
            result = doubled
        }
        return result
    }

    fun encode(): ByteArray {
        val inverse = Field.create().also { Field.inv(z, it) }
        val ax = product(x, inverse).also(Field::normalize)
        val ay = product(y, inverse).also(Field::normalize)
        val bytes = ByteArray(32)
        Field.encode(ay, bytes, 0)
        bytes[31] = (bytes[31].toInt() or (ax[0] shl 7)).toByte()
        return bytes
    }

    companion object {
        private val zero = Field.create()
        private val one = Field.create().apply { this[0] = 1 }
        private val identity = EdwardsPoint(zero, one, one, zero)
        private val d = Field.create().apply {
            this[0] = 121666
            Field.inv(this, this)
            Field.mul(this, 121665, this)
            Field.negate(this, this)
            Field.normalize(this)
        }
        private val twiceD = sum(d, d)
        private val order = IntArray(8).also {
            Pack.littleEndianToInt(Hex.decode("edd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010"), 0, it)
        }

        val base = decode(Hex.decode("58" + "66".repeat(31)))

        // Точки BoringSSL SPAKE25519 для ADB отличаются от набора RFC 9382.
        val m = decode(Hex.decode("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))
        val n = decode(Hex.decode("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))

        fun decode(bytes: ByteArray): EdwardsPoint {
            require(bytes.size == 32)
            val y = Field.create().also { Field.decode(bytes, 0, it) }
            val yy = product(y, y)
            val x = Field.create()
            require(Field.sqrtRatioVar(difference(yy, one), sum(product(d, yy), one), x))
            Field.normalize(x)
            val sign = (bytes[31].toInt() ushr 7) and 1
            Field.cnegate((x[0] and 1) xor sign, x)
            val point = EdwardsPoint(x, y, one, product(x, y))
            require(point.encode().contentEquals(bytes))
            return point
        }

        fun scalar(bytes: ByteArray, password: Boolean): IntArray {
            require(bytes.size == 64)
            val result = IntArray(8)
            val reduced = IntArray(8)
            for (i in 511 downTo 0) {
                val bit = bytes[i ushr 3].toInt() ushr (i and 7)
                Nat.shiftUpBit(8, result, bit shl 31)
                val borrow = Nat.sub(8, result, order, reduced)
                Nat.cmov(8, borrow.inv(), reduced, 0, result, 0)
            }
            if (password) {
                // Маска кратна 8 и сохраняет значение хеша по модулю порядка подгруппы.
                order.copyInto(reduced)
                repeat(3) { bit ->
                    Nat.cadd(8, result[0] ushr bit, result, reduced, result)
                    Nat.shiftUpBit(8, reduced, 0)
                }
            } else {
                Nat.shiftUpBits(8, result, 3, 0)
            }
            reduced.fill(0)
            return result
        }

        private fun product(a: IntArray, b: IntArray) = Field.create().also { Field.mul(a, b, it) }

        private fun sum(a: IntArray, b: IntArray) = Field.create().also {
            Field.add(a, b, it)
            Field.carry(it)
        }

        private fun difference(a: IntArray, b: IntArray) = Field.create().also {
            Field.sub(a, b, it)
            Field.carry(it)
        }
    }
}
