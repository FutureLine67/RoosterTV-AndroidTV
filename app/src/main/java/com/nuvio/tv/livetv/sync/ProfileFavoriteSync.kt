package com.nuvio.tv.livetv.sync

import com.nuvio.tv.livetv.data.LiveTvPreferences
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Replays local TV edits, then applies newer values for channels this TV can identify. */
@Singleton
class ProfileFavoriteSync @Inject internal constructor(
    private val prefs: LiveTvPreferences,
    private val queue: ProfileFavoriteQueue,
    private val api: ProfileFavoriteApi,
    private val profiles: ProfileManager,
) {
    private val mutex = Mutex()
    private val cursors = mutableMapOf<Pair<String, String>, Long>()
    private val remoteByScope = mutableMapOf<Pair<String, String>, MutableMap<Pair<String, String>, Boolean>>()
    private val identitySignatures = mutableMapOf<Pair<String, String>, String>()
    private val registeredSourceIds = mutableSetOf<Pair<String, String>>()
    private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    suspend fun sync(channels: List<LiveChannel>) = mutex.withLock {
        if (channels.isEmpty()) return@withLock
        val profile = profiles.activeProfileId.value
        val scope = queue.activeScope(profile) ?: return@withLock
        val profileId = try { api.resolveProfile(profile) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null } ?: return@withLock
        if (profiles.profiles.value.firstOrNull { it.id == profile }?.serverUuid != profileId) return@withLock
        if (queue.activeScope(profile) != scope) return@withLock

        val sources = prefs.currentPlaylists().associateBy { it.id }
        val bindings = mutableMapOf<String, String>()
        for ((localId, source) in sources) {
            if (source.isAddon || !source.importLive) continue
            val fallback = PortableFavoriteIdentity.sourceId(scope.first, localId)
            val preferred = source.favoriteSourceId.takeIf { uuid.matches(it) } ?: fallback
            val name = source.name
            val accepted = if ((scope.first to preferred) in registeredSourceIds) true else try { api.registerSource(preferred, name) } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
            if (accepted) {
                registeredSourceIds += (scope.first to preferred)
                bindings[localId] = preferred
            } else if (preferred != fallback) {
                val fallbackAccepted = if ((scope.first to fallback) in registeredSourceIds) true else try { api.registerSource(fallback, name) } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { false }
                if (fallbackAccepted) {
                    registeredSourceIds += (scope.first to fallback)
                    bindings[localId] = fallback
                }
            }
        }
        if (bindings.isEmpty()) return@withLock
        val digests = PortableFavoriteIdentity.channelDigests(channels)
        val byKey = channels.associateBy { it.key }
        val bound = channels.mapNotNull { channel ->
            val sourceId = bindings[channel.sourceId] ?: return@mapNotNull null
            val digest = digests[channel.key] ?: return@mapNotNull null
            channel.key to (sourceId to digest)
        }.toMap()
        if (bound.isEmpty()) return@withLock
        val cursorKey = scope.first to profileId
        val signature = bound.toSortedMap().entries.joinToString("\n") { (key, identity) ->
            "$key:${identity.first}:${identity.second}"
        }
        if (identitySignatures[cursorKey] != signature) {
            cursors.remove(cursorKey)
            remoteByScope.remove(cursorKey)
            identitySignatures[cursorKey] = signature
        }

        val registered = bindings.values.toSet()
        val pending = queue.pending().filter { it.profileIndex == profile && it.profileUuid == profileId }
        for (edit in pending) {
            if (queue.activeScope(profile) != scope) return@withLock
            val identity = bound[edit.localChannelKey] ?: continue
            val (sourceId, digest) = identity
            if (sourceId !in registered || byKey[edit.localChannelKey] == null) continue
            var current = try { api.readItem(profileId, sourceId, digest) } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null } ?: continue
            if (current.first == edit.favorite) {
                if (!queue.remove(edit.operationId)) return@withLock
                continue
            }
            var saved = false
            var operationId = edit.operationId
            repeat(2) {
                if (saved || queue.activeScope(profile) != scope) return@repeat
                val result = try {
                    api.write(profileId, operationId, sourceId, digest, edit.favorite, current.second)
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                when (result) {
                    is ProfileFavoriteWrite.Saved -> saved = true
                    ProfileFavoriteWrite.Conflict -> {
                        current = try { api.readItem(profileId, sourceId, digest) } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) { null } ?: return@repeat
                        if (current.first == edit.favorite) saved = true
                        else operationId = queue.rebase(operationId) ?: return@withLock
                    }
                    else -> Unit
                }
            }
            if (saved && !queue.remove(operationId)) return@withLock
        }

        if (queue.activeScope(profile) != scope) return@withLock
        val startingCursor = cursors[cursorKey] ?: 0L
        var cursor = startingCursor
        val remote = remoteByScope.getOrPut(cursorKey) { mutableMapOf() }
        var hasMore: Boolean
        do {
            val page = try { api.readState(profileId, cursor) } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null } ?: return@withLock
            page.rows.forEach { row -> if (row.sourceId in registered) remote[row.sourceId to row.channelDigest] = row.favorite }
            if (page.hasMore && page.nextCursor <= cursor) return@withLock
            cursor = page.nextCursor
            hasMore = page.hasMore
        } while (hasMore)
        if (queue.activeScope(profile) != scope) return@withLock
        // Import legacy favorites only when the complete remote state was read from the start.
        // A false tombstone blocks an old local favorite from resurrecting a later removal.
        if (startingCursor == 0L) {
            val localFavorites = prefs.userState.first().favorites.toSet()
            if (queue.activeScope(profile) != scope) return@withLock
            val pendingKeys = queue.pending().filter { it.profileIndex == profile && it.profileUuid == profileId }.mapTo(HashSet()) { it.localChannelKey }
            for (key in localFavorites) {
                val identity = bound[key] ?: continue
                if (identity.first !in registered || identity in remote || key in pendingKeys) continue
                if (!queue.record(scope, key, true)) return@withLock
            }
        }
        val stillPending = queue.pending().filter { it.profileIndex == profile && it.profileUuid == profileId }.mapTo(HashSet()) { it.localChannelKey }
        val changes = bound.mapNotNull { (key, identity) ->
            if (key in stillPending || identity.first !in registered) null else remote[identity]?.let { key to it }
        }.toMap()
        prefs.applySyncedFavorites(profile, changes)
        if (queue.activeScope(profile) != scope) return@withLock
        if (!queue.markReconciled(scope, profileId)) return@withLock
        cursors[cursorKey] = cursor
    }
}
