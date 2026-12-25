package com.sahruday.dhruv.voice

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The owner's voice template (enrolled embeddings + tuned thresholds), stored in app-private storage and
 * encrypted with an AES-GCM key from the Android Keystore. Wiped by a reinstall.
 */
data class VoiceProfile(
    val embeddings: List<FloatArray>,
    val thresholds: VoiceMath.Thresholds,
    /** Owner's own leave-one-out scores at enrollment, shown next to the threshold slider. */
    val ownerScores: List<Float>,
    /** Whether Android's recognizer could read Dhruv's own recordings (else the server fallback is used). */
    val onDeviceStt: Boolean,
    val enrolledUtc: Long,
) {
    fun score(sample: FloatArray): Float = VoiceMath.score(sample, embeddings)

    companion object {
        private const val FILE = "voice_profile.bin"
        private const val KEY_ALIAS = "dhruv_voice_profile_v1"

        fun load(context: Context): VoiceProfile? = runCatching {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) return null
            val bytes = f.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            fromJson(JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)))
        }.getOrNull()

        fun save(context: Context, profile: VoiceProfile) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val enc = cipher.doFinal(toJson(profile).toString().toByteArray(Charsets.UTF_8))
            val tmp = File(context.filesDir, "$FILE.tmp")
            tmp.writeBytes(cipher.iv + enc)
            tmp.renameTo(File(context.filesDir, FILE))
        }

        fun delete(context: Context) {
            File(context.filesDir, FILE).delete()
        }

        private fun key(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
        }

        fun toJson(p: VoiceProfile): JSONObject = JSONObject()
            .put("embeddings", JSONArray(p.embeddings.map { e -> JSONArray(e.map { it.toDouble() }) }))
            .put("accept", p.thresholds.accept.toDouble())
            .put("reject", p.thresholds.reject.toDouble())
            .put("ownerScores", JSONArray(p.ownerScores.map { it.toDouble() }))
            .put("onDeviceStt", p.onDeviceStt)
            .put("enrolledUtc", p.enrolledUtc)

        fun fromJson(j: JSONObject): VoiceProfile {
            val arr = j.getJSONArray("embeddings")
            val embeddings = (0 until arr.length()).map { i ->
                val e = arr.getJSONArray(i)
                FloatArray(e.length()) { e.getDouble(it).toFloat() }
            }
            val scores = j.optJSONArray("ownerScores") ?: JSONArray()
            return VoiceProfile(
                embeddings = embeddings,
                thresholds = VoiceMath.Thresholds(j.getDouble("accept").toFloat(), j.getDouble("reject").toFloat()),
                ownerScores = (0 until scores.length()).map { scores.getDouble(it).toFloat() },
                onDeviceStt = j.optBoolean("onDeviceStt"),
                enrolledUtc = j.getLong("enrolledUtc"),
            )
        }
    }
}
