package bck.xahz.app.demo.xhzmsg.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 纯 Kotlin 的 secp256k1 实现，只包含 x-only 公钥推导和 BIP-340 Schnorr 签名/验签。
 *
 * 为什么自己写：Nostr 的 NIP-01 要求事件用 secp256k1 + Schnorr 签名，
 * 而多数现成库要么带 JNI（体积、ABI 问题），要么依赖 cryptoxide 之类的不常见构件。
 * 这里用 BigInteger 做仿射坐标运算，实现短、依赖为零；一次签名/验签在手机上是个位数毫秒级，
 * 对聊天场景足够（所有运算都在后台线程进行）。
 */
object Secp256k1 {

    val P: BigInteger = BigInteger("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f", 16)
    val N: BigInteger = BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)
    private val GX = BigInteger("79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798", 16)
    private val GY = BigInteger("483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8", 16)
    private val G = Point(GX, GY)
    private val TWO = BigInteger.valueOf(2)
    private val THREE = BigInteger.valueOf(3)

    /** 曲线上的点；null 表示无穷远点。 */
    data class Point(val x: BigInteger, val y: BigInteger)

    private fun ByteArray.toBigInt(): BigInteger = BigInteger(1, this)

    fun bytes32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(32)
        val len = if (raw.size > 32) raw.size - 1 else raw.size
        if (raw.size == 33 && raw[0].toInt() == 0) {
            System.arraycopy(raw, 1, out, 32 - (raw.size - 1), raw.size - 1)
            return out
        }
        System.arraycopy(raw, 0, out, 32 - len, len)
        return out
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun taggedHash(tag: String, message: ByteArray): ByteArray {
        val tagHash = sha256(tag.toByteArray(Charsets.UTF_8))
        val md = MessageDigest.getInstance("SHA-256")
        md.update(tagHash)
        md.update(tagHash)
        md.update(message)
        return md.digest()
    }

    /** 点加。 */
    fun add(a: Point?, b: Point?): Point? {
        if (a == null) return b
        if (b == null) return a
        if (a.x == b.x) {
            if (a.y != b.y || a.y.signum() == 0) return null
            return dbl(a)
        }
        val l = b.y.subtract(a.y).mod(P)
                .multiply(b.x.subtract(a.x).mod(P).modInverse(P)).mod(P)
        val x3 = l.multiply(l).subtract(a.x).subtract(b.x).mod(P)
        val y3 = l.multiply(a.x.subtract(x3)).subtract(a.y).mod(P)
        return Point(x3, y3)
    }

    /** 倍点。 */
    fun dbl(a: Point): Point {
        val l = THREE.multiply(a.x).multiply(a.x).mod(P)
                .multiply(TWO.multiply(a.y).mod(P).modInverse(P)).mod(P)
        val x3 = l.multiply(l).subtract(TWO.multiply(a.x)).mod(P)
        val y3 = l.multiply(a.x.subtract(x3)).subtract(a.y).mod(P)
        return Point(x3, y3)
    }

    /** 标量乘法（标量按 n 取模）。 */
    fun mul(k: BigInteger, point: Point?): Point? {
        if (point == null) return null
        val scalar = k.mod(N)
        if (scalar.signum() == 0) return null
        var result: Point? = null
        var current: Point? = point
        for (i in 0 until scalar.bitLength()) {
            if (scalar.testBit(i)) result = add(result, current)
            current = current?.let { dbl(it) }
        }
        return result
    }

    /** 取模平方根：p % 4 == 3，所以 a^((p+1)/4) 就是平方根（若存在）。 */
    private fun sqrtModP(a: BigInteger): BigInteger {
        val exponent = P.add(BigInteger.ONE).shiftRight(2)
        return a.modPow(exponent, P)
    }

    /** BIP-340 的 lift_x：给定 x 还原出偶数 y 的点。 */
    fun liftX(x: BigInteger): Point? {
        if (x.signum() < 0 || x >= P) return null
        val c = x.multiply(x).multiply(x).add(BigInteger.valueOf(7)).mod(P)
        var y = sqrtModP(c)
        if (y.multiply(y).mod(P) != c) return null
        if (y.testBit(0)) y = P.subtract(y)
        return Point(x, y)
    }

    /** 从私钥推导 x-only 公钥（32 字节）。 */
    fun xOnlyPubKey(seckey: ByteArray): ByteArray {
        val d = seckey.toBigInt()
        require(d.signum() > 0 && d < N) { "私钥超出范围" }
        val p = mul(d, G) ?: throw IllegalArgumentException("私钥无效")
        return bytes32(p.x)
    }

    /**
     * BIP-340 签名。额外随机数 aux 用来防止侧信道；传 32 个 0 字节是标准做法。
     */
    fun sign(message32: ByteArray, seckey: ByteArray, aux: ByteArray = ByteArray(32)): ByteArray {
        require(message32.size == 32) { "message must be 32 bytes" }
        require(seckey.size == 32) { "seckey must be 32 bytes" }
        require(aux.size == 32) { "aux must be 32 bytes" }
        val d0 = seckey.toBigInt()
        require(d0.signum() > 0 && d0 < N) { "私钥超出范围" }
        val pubPoint = mul(d0, G) ?: throw IllegalArgumentException("私钥无效")
        val px = bytes32(pubPoint.x)
        val d = if (pubPoint.y.testBit(0)) N.subtract(d0) else d0

        // BIP-340：t = bytes(d) xor hash_tag("BIP0340/aux", aux)
        val auxHash = taggedHash("BIP0340/aux", aux)
        val dBytes = bytes32(d)
        val t = ByteArray(32) { i -> (dBytes[i].toInt() xor auxHash[i].toInt()).toByte() }
        val randInput = t + px + message32
        val rand = taggedHash("BIP0340/nonce", randInput)
        val k0 = rand.toBigInt().mod(N)
        require(k0.signum() != 0) { "随机数生成失败，请重试" }
        val rPoint = mul(k0, G) ?: throw IllegalStateException("R 计算失败")
        val k = if (rPoint.y.testBit(0)) N.subtract(k0) else k0
        val rx = bytes32(rPoint.x)
        val e = taggedHash("BIP0340/challenge", rx + px + message32).toBigInt().mod(N)
        val s = k.add(e.multiply(d)).mod(N)
        return rx + bytes32(s)
    }

    /** BIP-340 验签。 */
    fun verify(message32: ByteArray, pubkey32: ByteArray, signature: ByteArray): Boolean {
        if (message32.size != 32 || pubkey32.size != 32 || signature.size != 64) return false
        val pubPoint = liftX(pubkey32.toBigInt()) ?: return false
        val r = signature.copyOfRange(0, 32).toBigInt()
        val s = signature.copyOfRange(32, 64).toBigInt()
        if (r >= P || s >= N) return false
        val e = taggedHash("BIP0340/challenge", signature.copyOfRange(0, 32) + pubkey32 + message32)
                .toBigInt().mod(N)
        val eNeg = if (e.signum() == 0) BigInteger.ZERO else N.subtract(e)
        val rPoint = add(mul(s, G), mul(eNeg, pubPoint)) ?: return false
        if (rPoint.y.testBit(0)) return false
        return rPoint.x == r
    }

    /** 生成一对新的密钥。 */
    fun newSecretKey(random: SecureRandom = SecureRandom()): ByteArray {
        while (true) {
            val bytes = ByteArray(32)
            random.nextBytes(bytes)
            val value = bytes.toBigInt()
            if (value.signum() > 0 && value < N) return bytes
        }
    }
}
