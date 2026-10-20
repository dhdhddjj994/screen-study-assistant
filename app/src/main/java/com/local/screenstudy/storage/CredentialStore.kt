package com.local.screenstudy.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.local.screenstudy.StudyException
import com.local.screenstudy.agent.ApiProtocol
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CredentialStore(context: Context) {
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)
    private val alias = "screenstudy.api.aes.v1"
    private fun origin(url: String) = ApiProtocol.origin(url)
    private fun slot(url: String) = MessageDigest.getInstance("SHA-256").digest(origin(url).toByteArray()).joinToString("") { "%02x".format(it) }
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun hasKey(url: String): Boolean = prefs.contains(slot(url))
    @Synchronized fun save(url: String, secret: String) {
        require(secret.isNotBlank() && secret.length <= 4096 && !secret.contains('\n') && !secret.contains('\r'))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(origin(url).toByteArray())
        val encrypted = cipher.doFinal(secret.trim().toByteArray())
        val value = Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        if (!prefs.edit().putString(slot(url), value).commit()) throw StudyException("密钥保存失败，请重试")
    }
    @Synchronized fun read(url: String): String {
        val value = prefs.getString(slot(url), null) ?: throw StudyException("请先配置 API Key")
        return try {
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(origin(url).toByteArray())
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        } catch (_: Exception) { throw StudyException("无法解密已保存的 Key，请重新填写") }
    }
    @Synchronized fun delete(url: String) {
        if(!prefs.edit().remove(slot(url)).commit()) throw StudyException("密钥删除失败，请重试")
    }
}
