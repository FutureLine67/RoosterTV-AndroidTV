package com.nuvio.tv.core.sync

import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.usenet.UsenetSourceSettings
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.local.PluginDataStore
import com.nuvio.tv.data.mediaserver.ServerRepository
import com.nuvio.tv.livetv.data.LiveTvPreferences
import com.nuvio.tv.livetv.sync.LiveTvCloudSync
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Read configured sources, independent of provider reachability or a cached channel count. */
class SourceStartup @Inject constructor(
    private val live: LiveTvPreferences,
    private val addons: AddonPreferences,
    private val plugins: PluginDataStore,
    private val servers: ServerRepository,
    private val usenet: UsenetSourceSettings,
    private val profiles: ProfileManager,
    private val sync: StartupSyncService,
    private val serverSync: MediaServerSyncService,
    private val cloud: LiveTvCloudSync
) {
    private val defaults = addons.getDefaultAddons()

    private val activePlaylist = combine(live.playlists, live.userState) { lists, viewer ->
        lists.any { source ->
            usablePlaylist(
                source.enabled,
                source.id !in viewer.hiddenPlaylists && (!source.isAddon || AppFeaturePolicy.pluginsEnabled),
                source.importLive,
                source.importVod
            )
        }
    }

    private val activeRepository = if (AppFeaturePolicy.pluginsEnabled) {
        combine(plugins.repositories, plugins.pluginsEnabled) { repos, enabled ->
            enabled && repos.any { it.enabled && it.url.isNotBlank() }
        }
    } else flowOf(false)

    private val activeAddons = if (AppFeaturePolicy.pluginsEnabled) {
        combine(addons.installedAddonUrls, addons.addonEnabledStates, ::Pair)
    } else flowOf(emptyList<String>() to emptyMap<String, Boolean>())

    internal val hasSource = combine(
        activePlaylist, activeAddons, activeRepository, servers.uiState, usenet.snapshots
    ) { playlist, installed, repository, media, snapshot ->
        val news = snapshot.second.getOrThrow()
        hasMediaSource(
            playlist, media.enabledConnections.isNotEmpty(), news.enabled && news.providers.any { it.enabled },
            AppFeaturePolicy.pluginsEnabled, repository, installed.first, defaults, installed.second
        )
    }.flowOn(Dispatchers.IO).catch {
        // An unreadable local credential store is not proof the user has no sources.
        emit(true)
    }

    suspend fun needsSetup(account: String?, profile: Int): Boolean = withContext(Dispatchers.IO) {
        if (profiles.activeProfileId.value != profile) return@withContext false
        servers.selectProfile(profile)
        if (account != null) cloud.start()
        val alreadyConfigured = hasSource.first()
        if (account == null || alreadyConfigured) return@withContext !alreadyConfigured

        // Observe the actual sync jobs. A timeout never turns an unknown account into an empty one.
        val key = account to profile
        val extensions = if (AppFeaturePolicy.pluginsEnabled) {
            combine(sync.addonsReady, sync.pluginsReady) { addons, plugins ->
                val pluginProfile = if (profiles.activeProfile?.usesPrimaryPlugins == true) 1 else profile
                addons == key && plugins == (account to pluginProfile)
            }
        } else flowOf(true)
        val ready = withTimeoutOrNull(12_000L) {
            combine(extensions, serverSync.sourcesReady, cloud.setupReady, hasSource) { done, media, tv, found ->
                sourceSetupDecision(found, account, profile, done, media, tv)
            }.filterNotNull().first()
        }
        ready == true && !hasSource.first()
    }
}
