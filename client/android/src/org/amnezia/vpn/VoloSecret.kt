package org.amnezia.vpn

import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

object VoloSecret {
    private const val NONCE_SIZE = 12
    private const val TAG_BITS = 128

    private val PARTS_A = intArrayOf(
        109, 209, 222, 99, 233, 138, 102, 119, 238, 112, 86, 94, 189, 71, 31, 11,
        20, 52, 123, 212, 41, 218, 130, 79, 153, 187, 177, 166, 149, 53, 47, 192
    )

    private val PARTS_B = intArrayOf(
        19, 24, 30, 91, 12, 127, 153, 79, 119, 189, 250, 244, 103, 133, 58, 86,
        239, 186, 225, 126, 195, 99, 187, 124, 116, 247, 86, 39, 41, 97, 20, 17
    )

    fun resolvePremiumKey(config: JSONObject): String? {
        val encrypted = config.optString("premium_key_enc")
        if (encrypted.isNotEmpty()) {
            decrypt(encrypted)?.let { key ->
                if (key.startsWith("vpn://")) {
                    return key
                }
            }
        }
        val plain = config.optString("premium_key")
        if (plain.startsWith("vpn://")) {
            return plain
        }
        return null
    }

    private fun decrypt(encoded: String): String? {
        return try {
            val blob = Base64.decode(encoded, Base64.DEFAULT)
            if (blob.size <= NONCE_SIZE + TAG_BITS / 8) {
                return null
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(secret(), "AES"),
                GCMParameterSpec(TAG_BITS, blob, 0, NONCE_SIZE)
            )
            String(cipher.doFinal(blob, NONCE_SIZE, blob.size - NONCE_SIZE), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun secret(): ByteArray = ByteArray(PARTS_A.size) { i -> (PARTS_A[i] xor PARTS_B[i]).toByte() }
}
