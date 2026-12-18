package io.zer0.muse.schedule

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.DiscoveryPrefs
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.Ui107DailyInterestScope
import io.zer0.muse.data.Ui107DailyInterests
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.rankDiscovery
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.koin.core.context.GlobalContext

internal enum class DiscoveryResult { UPDATED, NO_NEW, UNAVAILABLE, FAILED, BUSY, EMPTY, PARTIAL, NO_NOTE }

/** Public editions have no conversation source and never enter the memory store. */
internal class DiscoveryShelf private constructor(private val app: Context) {
    private val store = PreferenceDataStoreFactory.create { File(app.noBackupFilesDir, "discovery.preferences_pb") }
    private val codec = Json { ignoreUnknownKeys = true }
    private val refreshLock = Mutex()
    private val koin get() = GlobalContext.get()
    private val settings get() = koin.get<SettingsRepository>()
    private val assistants get() = koin.get<AssistantRepository>()
    private val interests get() = Ui107DailyInterests.get(app)

    private fun key(scope: Ui107DailyInterestScope) = stringPreferencesKey(
        Hashing.sha256Hex(codec.encodeToString(Ui107DailyInterestScope.serializer(), scope)),
    )

    private fun decode(raw: String?) = raw?.let { codec.decodeFromString(DiscoveryPrefs.serializer(), it) } ?: DiscoveryPrefs()

    fun observe(scope: Ui107DailyInterestScope) = store.data.map { decode(it[key(scope)]) }.distinctUntilChanged()

    suspend fun change(scope: Ui107DailyInterestScope, transform: (DiscoveryPrefs) -> DiscoveryPrefs) {
        val revision = ProcessWriteGate.generation
        val key = key(scope)
        store.edit { row ->
            check(!ProcessWriteGate.restoring && revision == ProcessWriteGate.generation)
            val old = decode(row[key])
            val next = transform(old)
            if (next == DiscoveryPrefs()) row.remove(key)
            else if (next != old) row[key] = codec.encodeToString(DiscoveryPrefs.serializer(), next)
        }
    }

    private fun wifi(): Boolean {
        val network = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return network.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private suspend fun eligible(scope: Ui107DailyInterestScope, prefs: DiscoveryPrefs, scheduledHour: Int?): Boolean {
        val policies = koin.get<ToolConfigStore>().policiesFlow.first()
        if (ToolConfigStore.UNREADABLE in policies || settings.currentSpaceIdFlow.first() != scope.spaceId ||
            assistants.getById(scope.assistantId)?.enabled != true || ProcessWriteGate.restoring
        ) return false
        when (policies["web_fetch"]) {
            ToolApprovalPolicy.ALWAYS_DENY -> return false
            ToolApprovalPolicy.AUTO_REVIEW, ToolApprovalPolicy.ASK_EVERY_TIME -> if (scheduledHour != null) return false
            ToolApprovalPolicy.ALWAYS_ALLOW, null -> Unit
        }
        return scheduledHour == null || (prefs.automatic && (!prefs.wifiOnly || wifi()) &&
            settings.scheduleWorkEnabledFlow.first() && scheduledHour in settings.dailySummarySlotsFlow.first())
    }

    suspend fun refreshScheduled(space: String, hour: Int) {
        val day = LocalDate.now().toString()
        for (assistant in assistants.observeAll.first().filter { it.enabled }) {
            val scope = Ui107DailyInterestScope(space, assistant.id)
            val prefs = observe(scope).first()
            if (prefs.automatic && prefs.attempted != day) refresh(scope, hour)
        }
    }

    suspend fun refresh(scope: Ui107DailyInterestScope, scheduledHour: Int? = null): DiscoveryResult = withContext(Dispatchers.IO) {
        if (!refreshLock.tryLock()) return@withContext DiscoveryResult.BUSY
        try {
            load(scope, scheduledHour)
        } finally {
            refreshLock.unlock()
        }
    }

    private suspend fun load(scope: Ui107DailyInterestScope, hour: Int?): DiscoveryResult {
        val day = LocalDate.now().toString()
        val revision = ProcessWriteGate.generation
        val job = currentCoroutineContext()
        val initial = observe(scope).first()
        val sources = initial.sources - initial.blockedSources
        if (sources.isEmpty()) return DiscoveryResult.EMPTY
        if (hour != null && initial.attempted == day) return DiscoveryResult.NO_NEW
        fun live() = job.isActive && !ProcessWriteGate.restoring && revision == ProcessWriteGate.generation
        suspend fun allowed(): Boolean {
            val current = observe(scope).first()
            return live() && current.sources == initial.sources && current.blockedSources == initial.blockedSources &&
                eligible(scope, current, hour)
        }
        if (!allowed()) return DiscoveryResult.UNAVAILABLE
        if (hour != null) change(scope) { it.copy(attempted = day) }
        val permits = Semaphore(3)
        val results = coroutineScope {
            // Interceptors need a synchronous revocation check after DNS resolution.
            val revoked = AtomicBoolean(false)
            val watch = launch {
                combine(observe(scope), settings.currentSpaceIdFlow, koin.get<ToolConfigStore>().policiesFlow,
                    assistants.observeAll, settings.scheduleWorkEnabledFlow,
                ) { current, space, policies, active, scheduled ->
                    val policy = policies["web_fetch"]
                    space != scope.spaceId || current.sources != initial.sources ||
                        current.blockedSources != initial.blockedSources || active.none { it.enabled && it.id == scope.assistantId } ||
                        ToolConfigStore.UNREADABLE in policies || policy == ToolApprovalPolicy.ALWAYS_DENY ||
                        (hour != null && (!current.automatic || !scheduled || (policy != null && policy != ToolApprovalPolicy.ALWAYS_ALLOW)))
                }.first { it }
                revoked.set(true)
            }
            sources.map { source ->
                async {
                    permits.withPermit {
                        val stories = try {
                            if (!allowed()) emptyList() else withTimeoutOrNull(15_000) {
                                DiscoverySources.fetch(source) { live() && !revoked.get() }
                            }.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Logger.w("Discovery", "Source unavailable (${error.javaClass.simpleName})")
                            emptyList()
                        }
                        source to stories
                    }
                }
            }.awaitAll().also { watch.cancel() }
        }
        if (!allowed()) return DiscoveryResult.UNAVAILABLE
        val failed = results.filter { it.second.isEmpty() }.mapTo(mutableSetOf()) { it.first }
        val profile = interests.snapshot().profile(scope.spaceId, scope.assistantId)
        val prefs = observe(scope).first()
        val all = results.flatMap { it.second }.filter { prefs.visible(it, profile) }
        val selected = rankDiscovery(all, prefs, profile, System.currentTimeMillis())
        if (selected.isEmpty()) {
            change(scope) { it.copy(failures = failed) }
            return if (failed.size == sources.size) DiscoveryResult.FAILED else DiscoveryResult.NO_NEW
        }
        val annotate = initial.commentary && prefs.commentary && prefs.edited != day
        val edition = if (annotate) {
            change(scope) { it.copy(edited = day) }
            DiscoveryEditor.edit(selected) { allowed() && observe(scope).first().commentary }
        } else selected
        if (!allowed()) return DiscoveryResult.UNAVAILABLE
        val latest = interests.snapshot().profile(scope.spaceId, scope.assistantId)
        change(scope) { current ->
            check(live())
            val visible = edition.filter { current.visible(it, latest) }
            if (visible.isEmpty()) current else current.publish(visible, day, failed)
        }
        return when {
            annotate && edition.none { it.note.isNotBlank() } -> DiscoveryResult.NO_NOTE
            failed.isNotEmpty() -> DiscoveryResult.PARTIAL
            else -> DiscoveryResult.UPDATED
        }
    }

    companion object {
        @Volatile private var instance: DiscoveryShelf? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: DiscoveryShelf(context.applicationContext).also { instance = it }
        }
    }
}
