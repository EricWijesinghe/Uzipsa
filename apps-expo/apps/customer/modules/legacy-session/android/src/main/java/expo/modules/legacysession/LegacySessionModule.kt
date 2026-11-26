package expo.modules.legacysession

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Base64
import expo.modules.kotlin.exception.Exceptions
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

// The layout flutter_secure_storage 11.2.0 writes with default options (the only one the 1.6.x app ever used).
private const val DATA_FILE = "FlutterSecureStorage"
private const val KEY_FILE = "FlutterSecureKeyStorage"
private const val CONFIG_FILE = "FlutterSecureStorageConfiguration:FlutterSecureStorage"
private const val PREFIX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIHNlY3VyZSBzdG9yYWdlCg_"
private const val WRAPPED_KEY = "AESVGhpcyBpcyB0aGUga2V5IGZvciBhIHNlY3VyZSBzdG9yYWdlIEFFUyBLZXkK"
private const val RSA_OAEP = "RSA_ECB_OAEPwithSHA_256andMGF1Padding"
private const val AES_GCM = "AES_GCM_NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128

class LegacySessionModule : Module() {
  private val context: Context
    get() = appContext.reactContext ?: throw Exceptions.ReactContextLost()

  override fun definition() = ModuleDefinition {
    Name("LegacySession")

    AsyncFunction("read") { keys: List<String> -> read(keys) }

    AsyncFunction("remove") { keys: List<String> ->
      val data = context.getSharedPreferences(DATA_FILE, Context.MODE_PRIVATE)
      data.edit().apply { keys.forEach { remove(PREFIX + it) } }.commit()
    }

    // Same id as the 1.6.x app: Android keeps the user's channel settings (muted, sound) under the id.
    AsyncFunction("ensureChannel") { id: String, name: String ->
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Creating an existing channel again only renames it; the user's settings stay.
        manager.createNotificationChannel(NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH))
      }
    }
  }

  /**
   * Values of `keys` the old app stored. Empty when it stored nothing, wrote another format, or its key is gone (a
   * backup restored on a new phone): the user then signs in once, which is the documented fallback.
   */
  private fun read(keys: List<String>): Map<String, String> {
    val data = context.getSharedPreferences(DATA_FILE, Context.MODE_PRIVATE)
    if (keys.none { data.contains(PREFIX + it) }) return emptyMap()
    val config = context.getSharedPreferences(CONFIG_FILE, Context.MODE_PRIVATE)
    if (config.getString("FlutterSecureSAlgorithmKey", RSA_OAEP) != RSA_OAEP) return emptyMap()
    if (config.getString("FlutterSecureSAlgorithmStorage", AES_GCM) != AES_GCM) return emptyMap()
    val aes = unwrapKey() ?: return emptyMap()
    val out = HashMap<String, String>()
    for (key in keys) {
      val stored = data.getString(PREFIX + key, null) ?: continue
      // One unreadable item (a corrupt pay.pending, a bad tag) is skipped alone: the session keys still move over.
      decrypt(aes, stored)?.let { out[key] = it }
    }
    return out
  }

  /** One stored value, IV then AES-GCM ciphertext; null when it is not valid Base64 or fails to decrypt. */
  private fun decrypt(aes: SecretKey, stored: String): String? =
    try {
      val bytes = Base64.decode(stored, Base64.DEFAULT)
      if (bytes.size <= IV_BYTES) {
        null
      } else {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aes, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
      }
    } catch (e: IllegalArgumentException) {
      null // not Base64
    } catch (e: java.security.GeneralSecurityException) {
      null // bad tag or IV: this item only
    }

  private fun unwrapKey(): SecretKey? {
    val wrapped = context.getSharedPreferences(KEY_FILE, Context.MODE_PRIVATE).getString(WRAPPED_KEY, null) ?: return null
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val privateKey = keyStore.getKey(context.packageName + ".FlutterSecureStoragePluginKeyOAEP", null) as? PrivateKey
      ?: return null
    val rsa = Cipher.getInstance("RSA/ECB/OAEPPadding", "AndroidKeyStoreBCWorkaround")
    val spec = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    rsa.init(Cipher.UNWRAP_MODE, privateKey, spec)
    return rsa.unwrap(Base64.decode(wrapped, Base64.DEFAULT), "AES", Cipher.SECRET_KEY) as SecretKey
  }
}
