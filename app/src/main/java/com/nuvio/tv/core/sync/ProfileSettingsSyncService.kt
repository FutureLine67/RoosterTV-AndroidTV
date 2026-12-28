package com.nuvio.tv.core.sync

import android.os.SystemClock
import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.AmbientModeDataStore
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.ExperienceModeDataStore
import com.nuvio.tv.data.local.PluginDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.supabase.SupabaseProfileSetupCopyResult
import com.nuvio.tv.data.remote.supabase.SupabaseProfileSettingsBlob
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.livetv.data.LiveTvPreferences
import io.github.jan.supabase.postgrest.Postgrest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ProfileSettingsSyncService"
private const val SETTINGS_PUSH_DEBOUNCE_MS = 1500L
private const val FOREGROUND_PULL_DELAY_MS = 2500L
private const val FOREGROUND_PULL_MIN_INTERVAL_MS = 60_000L
private const val SETTINGS_SYNC_PLATFORM = "tv"
private const val PLAYER_SETTINGS_FEATURE = "player_settings"
private const val LIVE_FEATURE = "live"
private const val LIVE_VOD_HIDDEN_KEY = "vod_hidden_categories"
private const val LIVE_FAVORITE_GROUPS_KEY = "favorite_groups"
private const val LIVE_FAVORITES_KEY = "favorites"
private const val LIVE_VOD_HIDDEN_SET_KEY = "vod_hidden_categories_set"
private const val LIVE_FAVORITE_GROUPS_SET_KEY = "favorite_groups_set"
private const val LIVE_FAVORITES_SET_KEY = "favorites_set"

private val catalogKeysExcludedFromProfileSettingsBlob = setOf(
    "home_catalog_order_keys",
    "disabled_home_catalog_keys",
    "custom_catalog_titles"
)

private val localOnlyLayoutProfileSettingsKeys = setOf(
    "last_non_off_discover_location"
)

private val localOnlyPlayerProfileSettingsKeys = setOf(
    "player_preference",
    "internal_player_engine",
    "auto_switch_internal_player_on_error",
    "use_libass",
    "libass_render_type",
    "decoder_priority",
    "downmix_enabled",
    "audio_output_channels",
    "maintain_original_audio_on_downmix",
    "downmix_lfe_level",
    "downmix_normalization_enabled",
    "tunneling_enabled",
    "force_optical_passthrough",
    "audio_amplification_db",
    "center_mix_level_db",
    "night_mode",
    "persist_audio_amplification",
    "remember_audio_delay_per_device",
    "experimental_dv5_to_dv81_enabled",
    "experimental_dv7_to_dv81_preserve_mapping_enabled",
    "dv7_handling_mode",
    "map_dv7_to_hevc",
    "dv7_libdovi_mode_override",
    "strip_hdr10plus_sei",
    "chapter_title_enabled",
    "mpv_hardware_decode_mode",
    "frame_rate_matching",
    "frame_rate_matching_mode",
    "resolution_matching_enabled",
    "external_player_forward_subtitles",
    "external_player_send_skip_segments",
    "vod_cache_enabled",
    "vod_cache_size_mode",
    "vod_cache_size_mb",
    "use_parallel_connections",
    "buffer_engine_enabled",
    "parallel_network_enabled",
    "allow_large_target_buffer",
    "buffer_budget_managed",
    "parallel_connection_count",
    "parallel_chunk_size_mb",
    "parallel_chunk_size_kb",
    "enable_http2",
    "last_playback_diagnostics_json",
    "enable_buffer_logs",
    "resize_mode",
    "min_buffer_ms",
    "max_buffer_ms",
    "buffer_for_playback_ms",
    "buffer_for_playback_after_rebuffer_ms",
    "target_buffer_size_mb",
    "back_buffer_duration_ms",
    "retain_back_buffer_from_keyframe",
    "migration_load_control_defaults_aligned_done",
    "migration_load_control_defaults_retuned_done",
    "migration_load_control_min_buffer_retuned_done",
    "migration_vod_cache_split_done",
    "migration_back_buffer_duration_bumped_done",
    "migration_max_buffer_bumped_done",
    "migration_target_buffer_size_bumped_done",
    "migration_after_rebuffer_lowered_done",
    "migration_back_buffer_duration_reduced_done",
    "migration_target_buffer_size_reduced_done",
    "migration_allow_large_target_buffer_off_done",
    "migration_buffer_budget_managed_exo_done",
    "migration_vod_cache_back_buffer_zeroed_done",
    "nuvio_performance_mode_enabled"
)

// 4K trailers depend on the device's RAM, so a choice made on one device must not reach another.
private val localOnlyTrailerProfileSettingsKeys = setOf(
    "trailer_allow_4k"
)

private val credentialProfileSettingsKeys = mapOf(
    "debrid_settings" to setOf(
        "torbox_api_key",
        "premiumize_api_key",
        "real_debrid_api_key"
    ),
    "mdblist_settings" to setOf("mdblist_api_key"),
    "animeskip_settings" to setOf("animeskip_client_id")
)

internal fun shouldExcludePreferenceFromProfileSettingsSync(feature: String, keyName: String): Boolean {
    return when {
        feature == "layout_settings" && keyName in catalogKeysExcludedFromProfileSettingsBlob -> true
        feature == "layout_settings" && keyName in localOnlyLayoutProfileSettingsKeys -> true
        feature == "layout_settings" && keyName == "search_discover_enabled" -> true
        feature == PLAYER_SETTINGS_FEATURE && keyName in localOnlyPlayerProfileSettingsKeys -> true
        feature == "trailer_settings" && keyName in localOnlyTrailerProfileSettingsKeys -> true
        feature == PluginDataStore.FEATURE && keyName != PluginDataStore.GROUP_STREAMS_BY_REPOSITORY -> true
        keyName in credentialProfileSettingsKeys[feature].orEmpty() -> true
        else -> false
    }
}

@Singleton
class ProfileSettingsSyncService @Inject constructor(
    private val authManager: AuthManager,
    private val postgrest: Postgrest,
    private val profileManager: ProfileManager,
    private val profileDataStoreFactory: ProfileDataStoreFactory,
    private val syncClientIdentity: SyncClientIdentity,
    private val providerCredentialSyncService: ProviderCredentialSyncService,
    private val mediaServerSyncService: MediaServerSyncService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val metaRepository: MetaRepository,
    private val cwEnrichmentCache: ContinueWatchingEnrichmentCache
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    @Volatile
    private var applyingRemoteBlob: Boolean = false

    @Volatile
    private var liveTvPreferences: LiveTvPreferences? = null

    @Inject
    fun attachLiveTvPreferences(preferences: LiveTvPreferences) {
        liveTvPreferences = preferences
    }

    @Volatile
    private var skipNextPushSignature: String? = null
    private var foregroundPullJob: Job? = null
    private var lastForegroundPullAtMs: Long = 0L

    private val syncedFeatures = listOf(
        "theme_settings",
        "layout_settings",
        ExperienceModeDataStore.FEATURE,
        PLAYER_SETTINGS_FEATURE,
        StreamBadgeSettingsDataStore.FEATURE,
        PluginDataStore.FEATURE,
        "trailer_settings",
        "tmdb_settings",
        "mdblist_settings",
        "trakt_settings",
        "debrid_settings",
        "animeskip_settings",
        "track_preference",
        AmbientModeDataStore.FEATURE
    )

    /** The settings this service keeps per profile (Live TV fork: matched profiles follow these). */
    internal val syncedFeatureNames: List<String> get() = syncedFeatures

    init {
        observeLocalSettingsChangesAndSync()
    }

    private suspend fun <T> withJwtRefreshRetry(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: Exception) {
            if (!authManager.refreshSessionIfJwtExpired(e)) throw e
            block()
        }
    }

    suspend fun pushCurrentProfileToRemote(): Result<Unit> =
        pushProfileSettingsToRemote(profileManager.activeProfileId.value)

    private suspend fun pushProfileSettingsToRemote(profileId: Int): Result<Unit> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                pushProfileToRemote(profileId)
                Log.d(TAG, "Pushed profile settings blob for profile $profileId")
                Result.success(Unit)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push profile settings blob", e)
                Result.failure(e)
            }
        }
    }

    suspend fun pullCurrentProfileFromRemote(): Result<Boolean> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                var profileId = profileManager.activeProfileId.value
                val remoteBlob = pullProfileBlobFromRemote(profileId)
                val remoteProfileId = remoteBlob?.profileId
                if (remoteProfileId != null && remoteProfileId != profileId) {
                    if (profileManager.ensureActiveProfile(remoteProfileId)) {
                        profileId = remoteProfileId
                    }
                }
                val inheritedPluginSettingsApplied = pullInheritedPluginSettings(profileId)
                val blob = remoteBlob?.settingsJson
                lastForegroundPullAtMs = SystemClock.elapsedRealtime()
                if (blob == null) {
                    Log.d(TAG, "No remote profile settings blob for profile $profileId; keeping local settings")
                    return@withLock Result.success(inheritedPluginSettingsApplied)
                }

                val featuresJson = blob["features"]?.jsonObject
                    ?: return@withLock Result.success(inheritedPluginSettingsApplied)
                val remoteSignature = buildSettingsSignature(featuresJson)
                val localSignature = buildSettingsSignature(profileId)
                val remoteLive = liveContentFromJson(featuresJson[LIVE_FEATURE] as? JsonObject)
                val remoteLiveSignature = remoteLive?.let(::liveSignature).orEmpty()
                val localLiveSignature = if (remoteLive != null) {
                    liveLocalSignature(profileId, remoteLive)
                } else {
                    ""
                }
                if (remoteSignature == localSignature && remoteLiveSignature == localLiveSignature) {
                    Log.d(TAG, "Remote profile settings already match local for profile $profileId")
                    return@withLock Result.success(inheritedPluginSettingsApplied)
                }

                applySettingsBlob(profileId, featuresJson, remoteSignature)
                Log.d(TAG, "Applied remote profile settings blob for profile $profileId")
                Result.success(true)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to pull profile settings blob", e)
                Result.failure(e)
            }
        }
    }

    suspend fun copyProfileSetup(
        sourceProfileId: Int,
        targetProfileId: Int,
        copyProviderCredentials: Boolean = false,
        matchOnly:Boolean = false
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                try {
                    require(sourceProfileId != targetProfileId)
                    require(profileManager.profiles.value.any { it.id == sourceProfileId })
                    require(profileManager.profiles.value.any { it.id == targetProfileId })

                    if(matchOnly) {
                        val account=authManager.currentUserId
                        val source=exportSettingsBlob(sourceProfileId,respectDeviceSync=false)
                        val local=exportSettingsBlob(targetProfileId,respectDeviceSync=false)
                        check(account==authManager.currentUserId) { "The account changed during matching." }
                        val features=com.nuvio.tv.settings.sharing.SharingTransfer.core(source.getValue("features").jsonObject,local.getValue("features").jsonObject,targetProfileId,sourceProfile=sourceProfileId,respectDeviceSync=false)
                        applySettingsBlob(targetProfileId,features,buildSettingsSignature(features),sourceProfileId)
                        com.nuvio.tv.settings.sharing.SharingPolicy.changed()
                        if(authManager.isAuthenticated) pushProfileToRemote(targetProfileId,source,sourceProfileId)
                        return@withLock Result.success(Unit)
                    }

                    val targetFeatures = if (authManager.isAuthenticated) {
                        if (
                            copyProviderCredentials &&
                            profileManager.activeProfileId.value in setOf(sourceProfileId, targetProfileId)
                        ) {
                            providerCredentialSyncService.syncFromRemote().getOrThrow()
                        }
                        val sourceBlob = if (sourceProfileId == profileManager.activeProfileId.value) {
                            exportSettingsBlob(sourceProfileId).also { blob ->
                                pushProfileToRemote(sourceProfileId, blob)
                            }
                        } else {
                            pullProfileFromRemote(sourceProfileId)
                                ?: exportSettingsBlob(sourceProfileId).also { blob ->
                                    pushProfileToRemote(sourceProfileId, blob)
                                }
                        }
                        require(sourceBlob["features"] is JsonObject)

                        val params = buildJsonObject {
                            put("p_source_profile_id", sourceProfileId)
                            put("p_target_profile_id", targetProfileId)
                            put("p_copy_tv", true)
                            put("p_copy_mobile", false)
                            put("p_copy_desktop", false)
                            put("p_copy_provider_credentials", copyProviderCredentials)
                            put("p_replace_provider_credentials", false)
                            putSyncOriginClientId(syncClientIdentity)
                        }
                        val response = withJwtRefreshRetry {
                            postgrest.rpc("sync_copy_profile_setup", params)
                        }
                        val copyResult = response.decodeList<SupabaseProfileSetupCopyResult>().firstOrNull()
                            ?: error("Profile settings copy returned no result")
                        check(copyResult.sourceProfileId == sourceProfileId)
                        check(copyResult.targetProfileId == targetProfileId)
                        check(copyResult.tvStatus == "copied" || copyResult.tvStatus == "unchanged")
                        if (copyProviderCredentials) {
                            check(
                                copyResult.providerCredentialsStatus in setOf(
                                    "copied",
                                    "copied_partial",
                                    "kept_existing",
                                    "unchanged",
                                    "source_missing"
                                )
                            )
                        }
                        pullProfileFromRemote(targetProfileId)
                            ?.get("features")
                            ?.jsonObject
                            ?: error("Copied TV settings are unavailable")
                    } else {
                        exportSettingsBlob(sourceProfileId)["features"]?.jsonObject
                            ?: error("Source TV settings are unavailable")
                    }

                    applySettingsBlob(
                        profileId = targetProfileId,
                        featuresJson = targetFeatures,
                        signature = buildSettingsSignature(targetFeatures)
                    )
                    if (copyProviderCredentials) {
                        if (authManager.isAuthenticated) {
                            if (profileManager.activeProfileId.value == targetProfileId) {
                                providerCredentialSyncService.syncFromRemote(targetProfileId).getOrThrow()
                            }
                        } else {
                            copyProviderCredentialsLocally(sourceProfileId, targetProfileId)
                        }
                    }
                    Log.d(TAG, "Copied profile setup from $sourceProfileId to $targetProfileId")
                    Result.success(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to copy profile setup from $sourceProfileId to $targetProfileId", e)
                    Result.failure(e)
                }
            }
        }

    fun requestForegroundPull(force: Boolean = false) {
        providerCredentialSyncService.requestForegroundPull(force)
        mediaServerSyncService.requestForegroundPull(force)
        if (!authManager.isAuthenticated) return

        val now = SystemClock.elapsedRealtime()
        if (!force && foregroundPullJob?.isActive == true) return
        if (!force && now - lastForegroundPullAtMs < FOREGROUND_PULL_MIN_INTERVAL_MS) return

        foregroundPullJob = scope.launch {
            if (!force) {
                delay(FOREGROUND_PULL_DELAY_MS)
            }
            if (!authManager.isAuthenticated) return@launch

            lastForegroundPullAtMs = SystemClock.elapsedRealtime()
            pullCurrentProfileFromRemote()
        }
    }

    private suspend fun pushProfileToRemote(
        profileId: Int,
        settingsJson: JsonObject? = null,
        matchSource:Int?=null
    ) {
        val policyRevision=com.nuvio.tv.settings.sharing.SharingPolicy.current.revision
        val account=authManager.currentUserId
        val local=settingsJson ?: exportSettingsBlob(profileId)
        val previous=pullProfileFromRemote(profileId)
        check(account==authManager.currentUserId && policyRevision==com.nuvio.tv.settings.sharing.SharingPolicy.current.revision) { "Sharing choices changed during sync." }
        val resolvedSettingsJson=JsonObject((previous.orEmpty()+local).toMutableMap().apply {
            put("features",com.nuvio.tv.settings.sharing.SharingTransfer.core(local["features"]?.jsonObject ?: JsonObject(emptyMap()),previous?.get("features")?.jsonObject ?: JsonObject(emptyMap()),profileId,true,sourceProfile=matchSource))
        })
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_settings_json", resolvedSettingsJson)
            put("p_platform", SETTINGS_SYNC_PLATFORM)
            putSyncOriginClientId(syncClientIdentity)
        }
        withJwtRefreshRetry {
            postgrest.rpc("sync_push_profile_settings_blob", params)
        }
    }

    private suspend fun pullProfileFromRemote(profileId: Int): JsonObject? =
        pullProfileBlobFromRemote(profileId)?.settingsJson

    private suspend fun pullProfileBlobFromRemote(profileId: Int): SupabaseProfileSettingsBlob? {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_platform", SETTINGS_SYNC_PLATFORM)
        }
        val response = withJwtRefreshRetry {
            postgrest.rpc("sync_pull_profile_settings_blob", params)
        }
        return response.decodeList<SupabaseProfileSettingsBlob>().firstOrNull()
    }

    private suspend fun applySettingsBlob(
        profileId: Int,
        featuresJson: JsonObject,
        signature: String,
        matchSource:Int?=null
    ) {
        val isActiveProfile = profileManager.activeProfileId.value == profileId
        importSettingsBlob(profileId, featuresJson,matchSource)
        applyLiveContentSettings(profileId, featuresJson)
        if (isActiveProfile) {
            skipNextPushSignature = signature
        }
    }

    private data class LiveContent(
        val favorites: List<String>? = null,
        val favoriteGroups: Set<String>? = null,
        val vodHiddenCategories: Set<String>? = null
    )

    private fun decodeLiveStringValues(element: JsonElement?): List<String>? {
        if (element == null || element is JsonNull) return null
        if (element is JsonArray) {
            return element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }
        val encoded = element as? JsonObject ?: return null
        val type = (encoded["type"] as? JsonPrimitive)?.contentOrNull ?: return null
        val value = encoded["value"] ?: return null
        return when (type) {
            "string_set" -> (value as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull
            }
            "string" -> {
                val raw = (value as? JsonPrimitive)?.contentOrNull ?: return null
                if (raw.isBlank()) {
                    emptyList()
                } else {
                    (runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                }
            }
            else -> null
        }
    }

    private fun liveContentFromJson(feature: JsonObject?): LiveContent? {
        if (feature == null) return null
        fun liveList(key: String, setKey: String): List<String>? {
            val values = decodeLiveStringValues(feature[key])?.distinct()
            // An empty list without the portal's explicit-set marker is the profile's
            // untouched default; keep favorites added on the TV instead of clearing them.
            if (values.isNullOrEmpty() && !liveFlag(feature, setKey)) return null
            return values
        }
        val favorites = liveList(LIVE_FAVORITES_KEY, LIVE_FAVORITES_SET_KEY)
        val favoriteGroups = liveList(LIVE_FAVORITE_GROUPS_KEY, LIVE_FAVORITE_GROUPS_SET_KEY)?.toSet()
        val vodHiddenCategories = liveList(LIVE_VOD_HIDDEN_KEY, LIVE_VOD_HIDDEN_SET_KEY)?.toSet()
        if (favorites == null && favoriteGroups == null && vodHiddenCategories == null) return null
        return LiveContent(
            favorites = favorites,
            favoriteGroups = favoriteGroups,
            vodHiddenCategories = vodHiddenCategories
        )
    }

    private fun liveFlag(feature: JsonObject, key: String): Boolean {
        val encoded = feature[key] as? JsonObject ?: return false
        if ((encoded["type"] as? JsonPrimitive)?.contentOrNull != "boolean") return false
        return (encoded["value"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
    }

    private fun liveSignature(content: LiveContent): String = buildList {
        content.favorites?.let { add("$LIVE_FAVORITES_KEY=${it.joinToString("\u0000")}") }
        content.favoriteGroups?.let {
            add("$LIVE_FAVORITE_GROUPS_KEY=${it.sorted().joinToString("\u0000")}")
        }
        content.vodHiddenCategories?.let {
            add("$LIVE_VOD_HIDDEN_KEY=${it.sorted().joinToString("\u0000")}")
        }
    }.joinToString("|")

    private suspend fun liveLocalSignature(profileId: Int, remote: LiveContent): String {
        val preferences = liveTvPreferences ?: return liveSignature(remote)
        if (profileManager.activeProfileId.value != profileId) return liveSignature(remote)
        val user = preferences.userState.first()
        return liveSignature(
            LiveContent(
                favorites = remote.favorites?.let { user.favorites },
                favoriteGroups = remote.favoriteGroups?.let { user.favoriteGroups },
                vodHiddenCategories = remote.vodHiddenCategories?.let { user.vodHiddenCategories }
            )
        )
    }

    private suspend fun applyLiveContentSettings(profileId: Int, featuresJson: JsonObject) {
        val feature = featuresJson[LIVE_FEATURE] as? JsonObject ?: return
        if (profileManager.activeProfileId.value != profileId) return
        val preferences = liveTvPreferences ?: return
        val content = liveContentFromJson(feature) ?: return
        val current = preferences.userState.first()
        var changed = false

        content.vodHiddenCategories?.let { target ->
            val show = current.vodHiddenCategories - target
            val hide = target - current.vodHiddenCategories
            if (show.isNotEmpty() || hide.isNotEmpty()) {
                preferences.updateVodHiddenCategories(show, hide)
                changed = true
            }
        }
        content.favoriteGroups?.let { target ->
            if (target != current.favoriteGroups) {
                preferences.setFavoriteGroups(target)
                changed = true
            }
        }
        content.favorites?.let { target ->
            if (target != current.favorites) {
                preferences.applySetupFavorites(target)
                changed = true
            }
        }

        Log.d(
            TAG,
            "Applied live content settings for profile $profileId: " +
                "hidden=${content.vodHiddenCategories?.size ?: "-"}, " +
                "groups=${content.favoriteGroups?.size ?: "-"}, " +
                "favorites=${content.favorites?.size ?: "-"}, changed=$changed"
        )
    }

    private suspend fun pullInheritedPluginSettings(profileId: Int): Boolean {
        val profile = profileManager.profiles.value.firstOrNull { it.id == profileId }
        if (profileId == 1 || profile?.usesPrimaryPlugins != true) return false
        val features = pullProfileFromRemote(1)?.get("features") as? JsonObject ?: return false
        val pluginSettings = features[PluginDataStore.FEATURE] as? JsonObject ?: return false
        return importPluginSettings(1, pluginSettings)
    }

    private suspend fun importPluginSettings(profileId: Int, featureJson: JsonObject): Boolean {
        val keyName = PluginDataStore.GROUP_STREAMS_BY_REPOSITORY
        val encoded = featureJson[keyName] as? JsonObject ?: return false
        if ((encoded["type"] as? JsonPrimitive)?.contentOrNull != "boolean") return false
        val enabled = (encoded["value"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
            ?: return false
        var changed = false
        profileDataStoreFactory.get(profileId, PluginDataStore.FEATURE).edit { prefs ->
            val key = booleanPreferencesKey(keyName)
            changed = prefs[key] != enabled
            prefs[key] = enabled
        }
        return changed
    }

    private suspend fun copyProviderCredentialsLocally(sourceProfileId: Int, targetProfileId: Int) {
        credentialProfileSettingsKeys.forEach { (feature, keyNames) ->
            val sourcePreferences = profileDataStoreFactory.get(sourceProfileId, feature).data.first()
            profileDataStoreFactory.get(targetProfileId, feature).edit { targetPreferences ->
                keyNames.forEach { keyName ->
                    val key = stringPreferencesKey(keyName)
                    val sourceValue = sourcePreferences[key]?.trim().orEmpty()
                    val targetValue = targetPreferences[key]?.trim().orEmpty()
                    if (sourceValue.isNotEmpty() && targetValue.isEmpty()) {
                        targetPreferences[key] = sourceValue
                    }
                }
            }
        }
    }

    private suspend fun exportSettingsBlob(profileId: Int,respectDeviceSync:Boolean=true): JsonObject {
        val sharingStamp=com.nuvio.tv.settings.sharing.SharingTransactions.snapshot()
        val features = buildJsonObject {
            syncedFeatures.forEach { feature ->
                val prefs = profileDataStoreFactory.get(profileId, feature).data.first()
                val serialized = buildJsonObject {
                    prefs.asMap().forEach { (key, rawValue) ->
                        if (shouldExcludePreferenceFromProfileSettingsSync(feature, key.name) || (respectDeviceSync && !com.nuvio.tv.settings.sharing.SharingTransfer.coreAllowed(feature,key.name,profileId))) return@forEach
                        val encoded = encodePreferenceValue(rawValue) ?: return@forEach
                        put(key.name, encoded)
                    }
                }
                put(feature, serialized)
            }
        }

        com.nuvio.tv.settings.sharing.SharingTransactions.verify(sharingStamp)
        return buildJsonObject {
            put("version", 1)
            put("features", features)
        }
    }

    private suspend fun importSettingsBlob(profileId:Int,featuresJson:JsonObject,matchSource:Int?=null) {
        val sharingTransaction=com.nuvio.tv.settings.sharing.SharingTransactions.begin()
        try {

        applyingRemoteBlob = true
        try {
            syncedFeatures.forEach { feature ->
                val featureJson = featuresJson[feature]?.jsonObject ?: return@forEach
                if (feature == PluginDataStore.FEATURE) {
                    if(com.nuvio.tv.settings.sharing.SharingTransfer.coreAllowed(feature,"group_streams_by_repository",profileId,matchSource,matchSource==null)) importPluginSettings(profileId, featureJson)
                    return@forEach
                }
                profileDataStoreFactory.get(profileId, feature).edit { mutablePrefs ->
                    val policyEntries=mutablePrefs.asMap().filterKeys { !com.nuvio.tv.settings.sharing.SharingTransfer.coreAllowed(feature,it.name,profileId,matchSource,matchSource==null) }
                    val preservedEntries = captureLocalOnlyPreferenceEntries(feature, mutablePrefs)
                    val priorDiscoverLocation = if (feature == "layout_settings") {
                        mutablePrefs[stringPreferencesKey("discover_location")]
                    } else null
                    val priorLastNonOff = if (feature == "layout_settings") {
                        mutablePrefs[stringPreferencesKey("last_non_off_discover_location")]?.let {
                            runCatching { DiscoverLocation.valueOf(it) }.getOrNull()
                        }?.takeIf { it != DiscoverLocation.OFF }
                    } else null

                    mutablePrefs.clear()
                    val hasWellFormedNewDiscoverKey = feature == "layout_settings" &&
                        extractDiscoverLocationString(featureJson) != null
                    featureJson.forEach { (keyName, encodedValue) ->
                        if (!com.nuvio.tv.settings.sharing.SharingTransfer.coreAllowed(feature,keyName,profileId,matchSource,matchSource==null)) return@forEach
                        if (shouldExcludePreferenceFromProfileSettingsSync(feature, keyName)) {
                            if (feature != "layout_settings" || keyName != "search_discover_enabled") return@forEach
                            if (!hasWellFormedNewDiscoverKey) {
                                val legacy = (encodedValue as? JsonObject)
                                    ?.get("value")?.jsonPrimitive?.contentOrNull
                                    ?.toBooleanStrictOrNull()
                                if (legacy != null) {
                                    val translated = DiscoverLocation.fromLegacySearchDiscoverEnabled(legacy)
                                    val priorLocation = priorDiscoverLocation?.let {
                                        runCatching { DiscoverLocation.valueOf(it) }.getOrNull()
                                    }
                                    val priorIsValidNonOff = priorLocation != null && priorLocation != DiscoverLocation.OFF
                                    when {
                                        translated == DiscoverLocation.OFF ->
                                            mutablePrefs[stringPreferencesKey("discover_location")] = translated.name
                                        priorIsValidNonOff -> {}
                                        priorLastNonOff != null ->
                                            mutablePrefs[stringPreferencesKey("discover_location")] = priorLastNonOff.name
                                        else ->
                                            mutablePrefs[stringPreferencesKey("discover_location")] = translated.name
                                    }
                                }
                            }
                            return@forEach
                        }
                        if (feature == "layout_settings" && keyName == "discover_location" && !hasWellFormedNewDiscoverKey) return@forEach
                        applyEncodedPreference(mutablePrefs, keyName, encodedValue)
                    }

                    restorePreferenceEntries(mutablePrefs, preservedEntries)
                    policyEntries.forEach { (key,value) ->
                        @Suppress("UNCHECKED_CAST")
                        mutablePrefs[key as Preferences.Key<Any>]=value
                    }
                    if (feature == "layout_settings" && priorDiscoverLocation != null) {
                        val discoverKey = stringPreferencesKey("discover_location")
                        if (mutablePrefs[discoverKey] == null) {
                            mutablePrefs[discoverKey] = priorDiscoverLocation
                        }
                    }
                    if (feature == "layout_settings") {
                        val finalDiscover = mutablePrefs[stringPreferencesKey("discover_location")]?.let {
                            runCatching { DiscoverLocation.valueOf(it) }.getOrNull()
                        }
                        if (finalDiscover != null && finalDiscover != DiscoverLocation.OFF) {
                            mutablePrefs[stringPreferencesKey("last_non_off_discover_location")] =
                                finalDiscover.name
                        }
                    }
                }
            }
        } finally {
            applyingRemoteBlob = false
        }

        } finally { com.nuvio.tv.settings.sharing.SharingTransactions.finish(sharingTransaction) }
    }

    private fun observeLocalSettingsChangesAndSync() {
        scope.launch {
            profileManager.activeProfileId
                .flatMapLatest { profileId ->
                    val featureFlows = syncedFeatures.map { feature ->
                        profileDataStoreFactory.get(profileId, feature).data
                            .map { prefs ->
                                "$feature={${buildFeatureSignature(prefs, feature)}}"
                            }
                    }
                    combine(featureFlows) { signatures ->
                        profileId to signatures.joinToString(separator = "||")
                    }
                        .distinctUntilChanged()
                        // The first value is the profile's stored state, not a local edit. On a
                        // profile switch it can be older than the cloud copy that is about to be
                        // pulled, so pushing it would overwrite newer settings.
                        .drop(1)
                }
                .debounce(SETTINGS_PUSH_DEBOUNCE_MS)
                .collect { (profileId, signature) ->
                    if (!authManager.isAuthenticated) return@collect
                    if (applyingRemoteBlob) return@collect
                    if (profileDataStoreFactory.corruptedFileNames.isNotEmpty()) {
                        Log.w(TAG, "DataStore corruption detected (${profileDataStoreFactory.corruptedFileNames}) — pulling from remote instead of pushing")
                        profileDataStoreFactory.corruptedFileNames.clear()
                        pullCurrentProfileFromRemote()
                        return@collect
                    }
                    if (signature == skipNextPushSignature) {
                        skipNextPushSignature = null
                        return@collect
                    }
                    // A change debounced across a profile switch still belongs to the profile it was made on.
                    pushProfileSettingsToRemote(profileId)
                }
        }
    }

    private suspend fun buildSettingsSignature(profileId: Int): String {
        val signatures = ArrayList<String>(syncedFeatures.size)
        syncedFeatures.forEach { feature ->
            val prefs = profileDataStoreFactory.get(profileId, feature).data.first()
            signatures += "$feature={${buildFeatureSignature(prefs, feature)}}"
        }
        return signatures.joinToString(separator = "||")
    }

    private fun extractDiscoverLocationString(featureJson: JsonObject): String? {
        val encoded = featureJson["discover_location"] as? JsonObject ?: return null
        val type = encoded["type"]?.jsonPrimitive?.contentOrNull
        if (type != "string") return null
        return encoded["value"]?.jsonPrimitive?.contentOrNull
    }

    private fun normalizeLayoutSettingsForSignature(featureJson: JsonObject): JsonObject {
        val hasLegacy = "search_discover_enabled" in featureJson
        val hasNewKey = "discover_location" in featureJson
        val hasLocalOnly = featureJson.keys.any { it in localOnlyLayoutProfileSettingsKeys }
        if (!hasLegacy && !hasNewKey && !hasLocalOnly) return featureJson
        val newDiscoverString = extractDiscoverLocationString(featureJson)
        if (!hasLegacy && newDiscoverString != null && !hasLocalOnly) return featureJson
        return buildJsonObject {
            featureJson.forEach { (keyName, encodedValue) ->
                when {
                    keyName == "search_discover_enabled" -> return@forEach
                    keyName == "discover_location" && newDiscoverString == null -> return@forEach
                    keyName in localOnlyLayoutProfileSettingsKeys -> return@forEach
                    else -> put(keyName, encodedValue)
                }
            }
            if (newDiscoverString == null && hasLegacy) {
                val legacy = (featureJson["search_discover_enabled"] as? JsonObject)
                    ?.get("value")?.jsonPrimitive?.contentOrNull
                    ?.toBooleanStrictOrNull()
                if (legacy != null) {
                    put(
                        "discover_location",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "value",
                                DiscoverLocation.fromLegacySearchDiscoverEnabled(legacy).name
                            )
                        }
                    )
                }
            }
        }
    }

    private fun buildSettingsSignature(featuresJson: JsonObject): String {
        return syncedFeatures.joinToString(separator = "||") { feature ->
            val featureJson = featuresJson[feature]?.jsonObject ?: JsonObject(emptyMap())
            val normalized = if (feature == "layout_settings") {
                normalizeLayoutSettingsForSignature(featureJson)
            } else {
                featureJson
            }
            "$feature={${buildFeatureSignature(normalized, feature)}}"
        }
    }

    private fun buildFeatureSignature(prefs: Preferences, feature: String = ""): String {
        return prefs.asMap()
            .entries
            .mapNotNull { (key, rawValue) ->
                if (shouldExcludePreferenceFromProfileSettingsSync(feature, key.name)) return@mapNotNull null
                encodePreferenceValue(rawValue)?.let { encoded ->
                    key.name to encoded.toString()
                }
            }
            .sortedBy { it.first }
            .joinToString(separator = "|") { (key, value) -> "$key=$value" }
    }

    private fun buildFeatureSignature(featureJson: JsonObject, feature: String = ""): String {
        return featureJson.entries
            .filterNot { (key, _) -> shouldExcludePreferenceFromProfileSettingsSync(feature, key) }
            .sortedBy { it.key }
            .joinToString(separator = "|") { (key, value) -> "$key=$value" }
    }

    private fun captureLocalOnlyPreferenceEntries(
        feature: String,
        mutablePrefs: MutablePreferences
    ): Map<Preferences.Key<*>, Any> {
        val keyNames = when (feature) {
            "layout_settings" -> catalogKeysExcludedFromProfileSettingsBlob + localOnlyLayoutProfileSettingsKeys
            PLAYER_SETTINGS_FEATURE -> localOnlyPlayerProfileSettingsKeys
            "trailer_settings" -> localOnlyTrailerProfileSettingsKeys
            else -> credentialProfileSettingsKeys[feature].orEmpty()
        }
        if (keyNames.isEmpty()) return emptyMap()
        val entries = mutableMapOf<Preferences.Key<*>, Any>()
        keyNames.forEach { keyName ->
            val stringKey = stringPreferencesKey(keyName)
            runCatching { mutablePrefs[stringKey] }.getOrNull()?.let { entries[stringKey] = it }
            val booleanKey = booleanPreferencesKey(keyName)
            runCatching { mutablePrefs[booleanKey] }.getOrNull()?.let { entries[booleanKey] = it }
            val intKey = intPreferencesKey(keyName)
            runCatching { mutablePrefs[intKey] }.getOrNull()?.let { entries[intKey] = it }
            val longKey = longPreferencesKey(keyName)
            runCatching { mutablePrefs[longKey] }.getOrNull()?.let { entries[longKey] = it }
            val floatKey = floatPreferencesKey(keyName)
            runCatching { mutablePrefs[floatKey] }.getOrNull()?.let { entries[floatKey] = it }
            val doubleKey = doublePreferencesKey(keyName)
            runCatching { mutablePrefs[doubleKey] }.getOrNull()?.let { entries[doubleKey] = it }
            val stringSetKey = stringSetPreferencesKey(keyName)
            runCatching { mutablePrefs[stringSetKey] }.getOrNull()?.let { entries[stringSetKey] = it }
        }
        return entries
    }

    @Suppress("UNCHECKED_CAST")
    private fun restorePreferenceEntries(
        mutablePrefs: MutablePreferences,
        entries: Map<Preferences.Key<*>, Any>
    ) {
        val gson = com.google.gson.Gson()
        entries.forEach { (key, value) ->
            when (value) {
                is String -> mutablePrefs[key as Preferences.Key<String>] = value
                is Boolean -> mutablePrefs[key as Preferences.Key<Boolean>] = value
                is Int -> mutablePrefs[key as Preferences.Key<Int>] = value
                is Long -> mutablePrefs[key as Preferences.Key<Long>] = value
                is Float -> mutablePrefs[key as Preferences.Key<Float>] = value
                is Double -> mutablePrefs[key as Preferences.Key<Double>] = value
                is Set<*> -> {
                    if (value.all { it is String }) {
                        // Catalog keys should be stored as JSON strings, not Sets.
                        // Convert to prevent ClassCastException on read.
                        if (key.name in catalogKeysExcludedFromProfileSettingsBlob) {
                            val jsonValue = gson.toJson((value as Set<String>).toList())
                            mutablePrefs[stringPreferencesKey(key.name)] = jsonValue
                        } else {
                            mutablePrefs[key as Preferences.Key<Set<String>>] = value as Set<String>
                        }
                    }
                }
            }
        }
    }

    private fun encodePreferenceValue(rawValue: Any?): JsonObject? {
        return when (rawValue) {
            is String -> buildJsonObject {
                put("type", "string")
                put("value", rawValue)
            }
            is Boolean -> buildJsonObject {
                put("type", "boolean")
                put("value", rawValue)
            }
            is Int -> buildJsonObject {
                put("type", "int")
                put("value", rawValue)
            }
            is Long -> buildJsonObject {
                put("type", "long")
                put("value", rawValue)
            }
            is Float -> buildJsonObject {
                put("type", "float")
                put("value", rawValue)
            }
            is Double -> buildJsonObject {
                put("type", "double")
                put("value", rawValue)
            }
            is Set<*> -> {
                val allStrings = rawValue.all { it is String }
                if (!allStrings) return null
                buildJsonObject {
                    put("type", "string_set")
                    val values = rawValue.map { it as String }.sorted()
                    put("value", JsonArray(values.map { JsonPrimitive(it) }))
                }
            }
            else -> null
        }
    }

    private fun applyEncodedPreference(
        mutablePrefs: androidx.datastore.preferences.core.MutablePreferences,
        keyName: String,
        encodedValue: JsonElement
    ) {
        val obj = encodedValue as? JsonObject ?: return
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return
        val value = obj["value"] ?: JsonNull

        when (type) {
            "string" -> {
                val parsed = value.jsonPrimitive.contentOrNull ?: return
                mutablePrefs[stringPreferencesKey(keyName)] = parsed
            }
            "boolean" -> {
                val parsed = value.jsonPrimitive.contentOrNull?.toBooleanStrictOrNull() ?: return
                mutablePrefs[booleanPreferencesKey(keyName)] = parsed
            }
            "int" -> {
                val parsed = value.jsonPrimitive.intOrNull ?: return
                mutablePrefs[intPreferencesKey(keyName)] = parsed
            }
            "long" -> {
                val parsed = value.jsonPrimitive.longOrNull ?: return
                mutablePrefs[longPreferencesKey(keyName)] = parsed
            }
            "float" -> {
                val parsed = value.jsonPrimitive.floatOrNull ?: return
                mutablePrefs[floatPreferencesKey(keyName)] = parsed
            }
            "double" -> {
                val parsed = value.jsonPrimitive.doubleOrNull ?: return
                mutablePrefs[doublePreferencesKey(keyName)] = parsed
            }
            "string_set" -> {
                val parsed = value.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
                mutablePrefs[stringSetPreferencesKey(keyName)] = parsed
            }
        }
    }
}
