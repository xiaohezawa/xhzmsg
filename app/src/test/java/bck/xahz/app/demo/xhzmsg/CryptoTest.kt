package bck.xahz.app.demo.xhzmsg

import bck.xahz.app.demo.xhzmsg.crypto.Base64Codec
import bck.xahz.app.demo.xhzmsg.crypto.Hex
import bck.xahz.app.demo.xhzmsg.crypto.MessageCipher
import bck.xahz.app.demo.xhzmsg.crypto.Secp256k1
import bck.xahz.app.demo.xhzmsg.nostr.NostrEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {

    /**
     * 官方向量：BIP-340 test vector 0
     * sk=0000..0003, aux=00*32, msg=00*32
     */
    @Test
    fun bip340OfficialVector0() {
        val sk = Hex.decode("0000000000000000000000000000000000000000000000000000000000000003")
        val msg = ByteArray(32)
        val pub = Hex.encode(Secp256k1.xOnlyPubKey(sk))
        assertEquals("f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9", pub)
        val sig = Hex.encode(Secp256k1.sign(msg, sk, ByteArray(32)))
        assertEquals(
            "e907831f80848d1069a5371b402410364bdf1c5f8307b0084c55f1ce2dca8215" +
                "25f66a4a85ea8b71e482a74f382d2ce5ebeee8fdb2172f477df4900d310536c0",
            sig
        )
        assertTrue(Secp256k1.verify(msg, Hex.decode(pub), Hex.decode(sig)))
    }

    @Test
    fun bip340MoreVectors() {
        val cases = listOf(
            Triple(
                "b7e151628aed2a6abf7158809cf4f3c762e7160f38b4da56a784d9045190cfef",
                "0000000000000000000000000000000000000000000000000000000000000001",
                "fcc2b026f0da1285ec415eaccc77353774980f595a196347157e0984c6344d3a" +
                    "999a222029d3299e9ceccb1bf8a3e15edda8fba26b12c50ff3e0357060058328"
            ),
            Triple(
                "0f2a1c3b4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8",
                "1111111111111111111111111111111111111111111111111111111111111111",
                "fb8210dd4eedded61730013443ea8e1425c2162f8a9dbdbcae0a17d26eb919a2" +
                    "ea7440b2077d064f7c0fa96ea79c0e1bc188072fefcb9ab42cb79eeeb4f26d94"
            )
        )
        for ((skHex, msgHex, expectedSig) in cases) {
            val sk = Hex.decode(skHex)
            val msg = Hex.decode(msgHex)
            val sig = Hex.encode(Secp256k1.sign(msg, sk, ByteArray(32)))
            assertEquals(expectedSig, sig)
            assertTrue(Secp256k1.verify(msg, Secp256k1.xOnlyPubKey(sk), Hex.decode(sig)))
        }
    }

    @Test
    fun verifyRejectsTamperedMessage() {
        val sk = Hex.decode("0000000000000000000000000000000000000000000000000000000000000003")
        val msg = ByteArray(32)
        val sig = Secp256k1.sign(msg, sk, ByteArray(32))
        val tampered = ByteArray(32).also { it[31] = 1 }
        assertFalse(Secp256k1.verify(tampered, Secp256k1.xOnlyPubKey(sk), sig))
    }

    @Test
    fun eventIdMatchesReferenceClient() {
        val tags = listOf(listOf("t", "xhzmsg_lobby"))
        val content = "你好 relay / hi \"quote\" \\ end"
        val id = NostrEvent.computeId(
            "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9",
            1700000000L,
            1,
            tags,
            content
        )
        assertEquals("5c275ae9cfc6e6f477ef77ef5a2350d56d4e2b65483852430a990c9f8d01dec7", id)
    }

    @Test
    fun eventSignsAndVerifies() {
        val sk = Secp256k1.newSecretKey()
        val event = NostrEvent.create(
            secretKey = sk,
            kind = NostrEvent.KIND_TEXT_NOTE,
            tags = listOf(listOf("t", "xhzmsg_lobby")),
            content = MessageCipher.encrypt("""{"v":1,"n":"小赫","t":"第一条消息"}"""),
            createdAt = 1700000000L
        )
        assertTrue(event.verify())
        assertTrue(event.toJson().startsWith("{\"id\":\""))
        assertTrue(Secp256k1.verify(Hex.decode(event.id), Hex.decode(event.pubkey), Hex.decode(event.sig)))
    }

    @Test
    fun cipherRoundTrip() {
        val plain = """{"v":1,"n":"小赫","t":"emoji 😀 与符号 / \\ \" 换行\n结束"}"""
        val encrypted = MessageCipher.encrypt(plain)
        assertTrue(encrypted.startsWith("xhz1:"))
        assertEquals(plain, MessageCipher.decrypt(encrypted))
        // 同一明文两次加密结果不同（IV 随机）
        assertTrue(encrypted != MessageCipher.encrypt(plain))
        // 明文事件不会被误当成密文
        assertEquals(null, MessageCipher.decrypt("hello world"))
    }

    @Test
    fun base64RoundTrip() {
        val rnd = java.security.SecureRandom()
        for (size in listOf(0, 1, 2, 3, 4, 17, 64, 255)) {
            val data = ByteArray(size).also { rnd.nextBytes(it) }
            val encoded = Base64Codec.encode(data)
            assertTrue(encoded == java.util.Base64.getEncoder().encodeToString(data))
            assertTrue(data.contentEquals(Base64Codec.decode(encoded)))
        }
    }
}
