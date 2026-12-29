package com.control.bt7.adb

import android.content.Context
import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

class AdbCrypto(context: Context) {

    private val keyPair: KeyPair

    init {
        val privFile = File(context.filesDir, "adb_rsa_priv.pk8")
        val pubFile = File(context.filesDir, "adb_rsa_pub.x509")
        keyPair = if (privFile.exists() && pubFile.exists()) {
            try {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                KeyPair(pub, priv)
            } catch (_: Exception) {
                generateAndStore(privFile, pubFile)
            }
        } else {
            generateAndStore(privFile, pubFile)
        }
    }

    private fun generateAndStore(privFile: File, pubFile: File): KeyPair {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        privFile.writeBytes(kp.private.encoded)
        pubFile.writeBytes(kp.public.encoded)
        return kp
    }

    /**
     * Signs the 20-byte ADB AUTH token using exact PKCS#1 v1.5 Type-1 SHA-1 DigestInfo padding
     * via raw BigInteger.modPow — 100% immune to OEM JCA/Conscrypt provider quirks.
     */
    fun signAdbToken(token: ByteArray): ByteArray {
        val priv = keyPair.private as RSAPrivateKey
        val sha1Prefix = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E,
            0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14
        )
        val digestInfo = sha1Prefix + token
        val keyBytes = 256
        val psLen = keyBytes - 3 - digestInfo.size
        val padded = ByteArray(keyBytes)
        padded[0] = 0x00
        padded[1] = 0x01
        for (i in 0 until psLen) {
            padded[2 + i] = 0xFF.toByte()
        }
        padded[2 + psLen] = 0x00
        System.arraycopy(digestInfo, 0, padded, 3 + psLen, digestInfo.size)

        val sigInt = BigInteger(1, padded).modPow(priv.privateExponent, priv.modulus)
        val raw = sigInt.toByteArray()
        return when {
            raw.size == keyBytes -> raw
            raw.size > keyBytes -> raw.copyOfRange(raw.size - keyBytes, raw.size)
            else -> {
                val out = ByteArray(keyBytes)
                System.arraycopy(raw, 0, out, keyBytes - raw.size, raw.size)
                out
            }
        }
    }

    /**
     * Builds the exact 524-byte Android adbd RSAPublicKey struct, base64-encoded with user@host + NUL.
     */
    fun getAdbPublicKeyPayload(): ByteArray {
        val pub = keyPair.public as RSAPublicKey
        val n = pub.modulus
        val e = pub.publicExponent.toInt()

        val r32 = BigInteger.ONE.shiftLeft(32)
        val r = BigInteger.ONE.shiftLeft(2048)
        val rr = r.multiply(r).mod(n)
        val n0 = n.mod(r32)
        val n0inv = r32.subtract(n0.modInverse(r32)).mod(r32).toLong().toInt()

        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(64)
        buf.putInt(n0inv)

        var tmpN = n
        for (i in 0 until 64) {
            buf.putInt(tmpN.and(BigInteger.valueOf(0xFFFFFFFFL)).toInt())
            tmpN = tmpN.shiftRight(32)
        }

        var tmpRR = rr
        for (i in 0 until 64) {
            buf.putInt(tmpRR.and(BigInteger.valueOf(0xFFFFFFFFL)).toInt())
            tmpRR = tmpRR.shiftRight(32)
        }

        buf.putInt(e)

        val b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP)
        return "$b64 controlbt@android\u0000".toByteArray(Charsets.US_ASCII)
    }
}
