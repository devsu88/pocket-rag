package com.pocketrag.app.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.pocketrag.app.domain.model.EmbeddingDimension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val secretCipher: SecretCipher,
) {
    private object Keys {
        val EMBEDDING_DIM = intPreferencesKey("embedding_dim")
        val PHOTO_AUTO_INDEX = booleanPreferencesKey("photo_auto_index")
        val SELECTED_MEDIA_BUCKETS = stringSetPreferencesKey("selected_media_buckets")
        val SAF_FOLDER_URIS = stringSetPreferencesKey("saf_folder_uris")
        val INDEX_ONLY_CHARGING = booleanPreferencesKey("index_only_charging")
        val AUTO_OCR_SCREENSHOTS = booleanPreferencesKey("auto_ocr_screenshots")
        val HUGGING_FACE_TOKEN = stringPreferencesKey("hugging_face_token")
        val ONBOARDING_DISMISSED = booleanPreferencesKey("onboarding_dismissed")
        val GEMMA_TERMS_ACCEPTED = booleanPreferencesKey("gemma_terms_accepted")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
    }

    val preferencesFlow: Flow<UserPreferences> = dataStore.data.map { prefs ->
        val rawToken = prefs[Keys.HUGGING_FACE_TOKEN] ?: ""
        UserPreferences(
            embeddingDimension = EmbeddingDimension.fromDims(
                prefs[Keys.EMBEDDING_DIM] ?: EmbeddingDimension.BALANCED.dims,
            ),
            photoAutoIndexEnabled = prefs[Keys.PHOTO_AUTO_INDEX] ?: true,
            selectedMediaBuckets = prefs[Keys.SELECTED_MEDIA_BUCKETS] ?: emptySet(),
            safFolderUris = prefs[Keys.SAF_FOLDER_URIS] ?: emptySet(),
            indexOnlyWhileCharging = prefs[Keys.INDEX_ONLY_CHARGING] ?: false,
            autoOcrScreenshots = prefs[Keys.AUTO_OCR_SCREENSHOTS] ?: true,
            huggingFaceToken = secretCipher.decrypt(rawToken),
            onboardingDismissed = prefs[Keys.ONBOARDING_DISMISSED] ?: false,
            gemmaTermsAccepted = prefs[Keys.GEMMA_TERMS_ACCEPTED] ?: false,
            useDynamicColor = prefs[Keys.USE_DYNAMIC_COLOR] ?: false,
        )
    }.flowOn(Dispatchers.IO)

    suspend fun getSnapshot(): UserPreferences = preferencesFlow.first()

    suspend fun setEmbeddingDimension(dimension: EmbeddingDimension) {
        dataStore.edit { it[Keys.EMBEDDING_DIM] = dimension.dims }
    }

    suspend fun setPhotoAutoIndexEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.PHOTO_AUTO_INDEX] = enabled }
    }

    suspend fun setSelectedMediaBuckets(buckets: Set<String>) {
        dataStore.edit { it[Keys.SELECTED_MEDIA_BUCKETS] = buckets }
    }

    suspend fun addSafFolderUri(uriString: String) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.SAF_FOLDER_URIS] ?: emptySet()
            prefs[Keys.SAF_FOLDER_URIS] = current + uriString
        }
    }

    suspend fun removeSafFolderUri(uriString: String) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.SAF_FOLDER_URIS] ?: emptySet()
            prefs[Keys.SAF_FOLDER_URIS] = current - uriString
        }
    }

    suspend fun setIndexOnlyWhileCharging(enabled: Boolean) {
        dataStore.edit { it[Keys.INDEX_ONLY_CHARGING] = enabled }
    }

    suspend fun setAutoOcrScreenshots(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_OCR_SCREENSHOTS] = enabled }
    }

    suspend fun setHuggingFaceToken(token: String) {
        val trimmed = token.trim()
        val encrypted = if (trimmed.isEmpty()) "" else secretCipher.encrypt(trimmed)
        dataStore.edit { it[Keys.HUGGING_FACE_TOKEN] = encrypted }
    }

    suspend fun setOnboardingDismissed(dismissed: Boolean) {
        dataStore.edit { it[Keys.ONBOARDING_DISMISSED] = dismissed }
    }

    suspend fun setGemmaTermsAccepted(accepted: Boolean) {
        dataStore.edit { it[Keys.GEMMA_TERMS_ACCEPTED] = accepted }
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.USE_DYNAMIC_COLOR] = enabled }
    }
}
