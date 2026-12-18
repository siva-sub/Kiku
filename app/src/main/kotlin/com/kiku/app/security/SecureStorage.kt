package com.kiku.app.security

import android.content.Context
import java.io.File

/**
 * The app's encrypted-store construction points, so provider keys and voiceprints cannot accidentally
 * be created with a different (or absent) Keystore alias. Neither factory exposes key material.
 */
object SecureStorage {

    const val VOICEPRINT_KEY_ALIAS = "kiku.voiceprints.v1"
    const val PROVIDER_KEY_ALIAS = "kiku.provider.keys.v1"

    fun voiceprints(context: Context): VoiceprintStore = VoiceprintStore(
        root = File(context.filesDir, "secure/voiceprints"),
        aead = KeystoreAead(VOICEPRINT_KEY_ALIAS)
    )

    fun providerSecrets(context: Context): AndroidSecretStore =
        AndroidSecretStore(context, PROVIDER_KEY_ALIAS)
}
