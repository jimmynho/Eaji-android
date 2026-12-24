package org.eaji.app

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/**
 * Empreinte digitale du téléphone : celle qui le déverrouille déjà.
 * Le téléphone fabrique une clé gardée dans son coffre (« Keystore ») : elle ne sort jamais du téléphone, et seul le doigt du
 * propriétaire permet de s'en servir. Eaji ne voit jamais l'empreinte : la page reçoit une réponse signée (événement « eaji-bio »).
 * Si une empreinte est ajoutée dans le téléphone, Android efface la clé : il faut se reconnecter avec le mot de passe.
 */
class Bio(private val a: MainActivity) {
    private companion object { const val STORE = "AndroidKeyStore"; const val PREFIX = "eaji-bio-" }

    /** « ok » : une empreinte est enregistrée ; « aucune » : lecteur présent mais aucune empreinte ; « non » : pas possible ici. */
    fun state(): String = try {
        when (BiometricManager.from(a).canAuthenticate(BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> "ok"
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "aucune"
            else -> "non"
        }
    } catch (e: Exception) { "non" }

    /** Nouvelle clé pour un compte, confirmée tout de suite avec le doigt. */
    fun create(id: String, text: String, title: String, subtitle: String, cancel: String) {
        val alias = PREFIX + UUID.randomUUID()
        try {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply { initialize(spec.build()) }.generateKeyPair()
            val public = Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)
            prompt(id, alias, text, title, subtitle, cancel, JSONObject().put("alias", alias).put("publicKey", public)) { delete(alias) }
        } catch (e: Exception) { delete(alias); fail(id, "erreur") }
    }

    /** Signe le défi envoyé par le serveur, après l'empreinte. */
    fun sign(id: String, alias: String, text: String, title: String, subtitle: String, cancel: String) =
        prompt(id, alias, text, title, subtitle, cancel, JSONObject()) { }

    fun delete(alias: String) {
        if (!alias.startsWith(PREFIX)) return
        try { KeyStore.getInstance(STORE).apply { load(null) }.deleteEntry(alias) } catch (e: Exception) { /* déjà effacée */ }
    }

    private fun prompt(id: String, alias: String, text: String, title: String, subtitle: String, cancel: String, answer: JSONObject, onFail: () -> Unit) {
        // Seulement les défis d'Eaji (« eaji|connexion|… ») : jamais un autre texte.
        if (!text.startsWith("eaji|") || text.length > 300 || !alias.startsWith(PREFIX)) { fail(id, "erreur"); return }
        val signature = try {
            val key = KeyStore.getInstance(STORE).apply { load(null) }.getKey(alias, null) as? PrivateKey
            if (key == null) { fail(id, "perdue"); return }
            Signature.getInstance("SHA256withECDSA").apply { initSign(key) }
        } catch (e: KeyPermanentlyInvalidatedException) { delete(alias); fail(id, "perdue"); return }
        catch (e: Exception) { onFail(); fail(id, "erreur"); return }

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title.ifBlank { "Eaji" }).setSubtitle(subtitle)
            .setNegativeButtonText(cancel.ifBlank { a.getString(R.string.annuler) })
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val s = result.cryptoObject?.signature ?: signature
                    s.update(text.toByteArray(Charsets.UTF_8))
                    send(answer.put("id", id).put("ok", true).put("signature", Base64.encodeToString(s.sign(), Base64.NO_WRAP)))
                } catch (e: Exception) { onFail(); fail(id, "erreur") }
            }
            override fun onAuthenticationError(code: Int, message: CharSequence) {
                onFail()
                fail(id, when (code) {
                    BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricPrompt.ERROR_CANCELED, BiometricPrompt.ERROR_TIMEOUT -> "annule"
                    BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> "bloque"
                    else -> "erreur"
                })
            }
        }
        a.runOnUiThread {
            try { BiometricPrompt(a, ContextCompat.getMainExecutor(a), callback).authenticate(info, BiometricPrompt.CryptoObject(signature)) }
            catch (e: Exception) { onFail(); fail(id, "erreur") }
        }
    }

    private fun fail(id: String, code: String) = send(JSONObject().put("id", id).put("ok", false).put("code", code))
    private fun send(o: JSONObject) = a.sendEvent("eaji-bio", o.toString())
}
