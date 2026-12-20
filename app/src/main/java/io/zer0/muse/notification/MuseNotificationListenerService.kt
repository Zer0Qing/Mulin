package io.zer0.muse.notification

import io.zer0.common.VerificationPrivacy
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.notification.NotificationHistoryStore
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.UUID

/**
 * 通知监听服务 — 感知其他 App 的通知作为事件源。
 *
 * 用户需在系统设置中授权"通知使用权"才能生效。
 * 授权后,当其他 App 发通知时,本服务会捕获并存储到 recentNotifications。
 * LLM 可通过 get_recent_notifications 工具查询最近的通知。
 *
 * 注意:本类持有静态 StateFlow,服务实例本身被系统绑定/解绑时不影响已采集的通知。
 */
class MuseNotificationListenerService : NotificationListenerService() {

    companion object {
        // L1-1: 过滤的系统包名,避免每次调用分配新 List
        private val IGNORED_PACKAGES: Set<String> = setOf("android", "com.android.systemui", "io.zer0.muse")

        // 审计修复 (1.5): 高敏通知包名 — 银行/支付/验证码类,正文直接不采集
        // (仅保留来源包名与时间,text 置占位),防止验证码/余额/流水经 LLM 外泄。
        private val SENSITIVE_PACKAGES: Set<String> = setOf(
            // 支付/银行(常见国内)
            "com.eg.android.AlipayGphone", "com.tencent.mm", "com.unionpay",
            "com.android.bankabc", "com.chinamworld.bocmbci", "com.icbc", "com.ccb.life",
            "com.cmbchina.ccd.pluto.cmbActivity", "com.android.citic", "com.spdbccc.app",
            // 短信/验证码聚合类
            "com.google.android.apps.messaging", "com.android.mms", "com.miui.securitycenter",
            "com.huawei.hwid", "com.oneplus.security",
            // B-29: 主流 IM / 邮箱 / 社交——自由文本(private 聊天、群里闲聊)经 PII 遮蔽仍挡不住,
            // 正文直接不采集,只保留来源包名与时间。
            // IM/即时通讯
            "com.tencent.mobileqq", "com.alibaba.android.rimet", "org.telegram.messenger",
            "com.slack", "com.tencent.tim", "com.immomo.momo", "com.tencent.wework",
            // 邮箱
            "com.google.android.gm", "com.microsoft.office.outlook",
            // 社交/短视频
            "com.sina.weibo", "com.ss.android.ugc.aweme",
        )

        // 通知监听不仅服务当前进程;保留最近 200 条,应用重启后仍可在页面和工具中查看。
        private const val MAX_RECENT_NOTIFICATIONS = 200
        private const val PREFS_NAME = "muse_notification_listener"
        private const val KEY_RECORDS = "records_json"
        private const val KEY_UNLOCKED_PACKAGES = "unlocked_packages"
        private const val KEY_DELETED = "deleted_post_hashes"
        private const val KEY_CLEARED_AT = "cleared_at"
        private const val KEY_CLEARED_POSTS = "cleared_post_hashes"
        private const val RETENTION_MS = NotificationHistoryStore.DEFAULT_RETENTION_DAYS * 86_400_000L
        private var clearedAt = 0L
        private var deletedPosts: Set<String> = emptySet()
        private var clearedPosts: Set<String> = emptySet()
        private const val TAG = "MuseNotifListener"
        private const val REBIND_BACKOFF_MS = 30_000L
        private val stateLock = Any()
        private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
        private val persistenceMutex = Mutex()

        // 事件快速到达时,只允许最新快照落盘,防止并发 IO 把旧列表写回。
        private var persistenceSequence = 0L
        private var persistedSequence = 0L
        private var preferences: SharedPreferences? = null
        private var appContext: Context? = null
        private var history: NotificationHistoryStore? = null
        private var accessGeneration = 0L
        private val historyAccess = NotificationHistoryAccess()
        private val _refreshGeneration = MutableStateFlow(0L)
        internal val refreshGeneration = _refreshGeneration.asStateFlow()

        private fun invalidateRefresh() {
            serviceInstance?.pendingHistoryVersions?.clear()
            _refreshGeneration.value++
        }

        @Volatile
        private var serviceInstance: MuseNotificationListenerService? = null

        @Volatile
        private var initialized = false

        // 最近通知列表(最多保留 MAX_RECENT_NOTIFICATIONS 条)
        private val _recentNotifications = MutableStateFlow<List<NotificationRecord>>(emptyList())
        val recentNotifications = _recentNotifications.asStateFlow()

        // 是否已连接(用户已授权)
        @Volatile
        private var connected = false
        fun isConnected() = connected

        // ── v1.0.92: 消息桥授权(per-package) — 用户显式开启后,该包通知正文
        //    经 PII 遮蔽保留(未授权的高敏包仍只记来源不记正文)。

        /** 已授权读取正文的包名集合。 */
        private val unlockedPackages = MutableStateFlow<Set<String>>(emptySet())

        /** 供 UI 订阅的授权状态。 */
        val unlockedPackagesFlow: StateFlow<Set<String>> = unlockedPackages.asStateFlow()

        /** 该包是否已授权读取正文。 */
        fun isPackageUnlocked(pkg: String): Boolean = pkg in unlockedPackages.value

        fun shouldHideBody(pkg: String): Boolean = pkg in SENSITIVE_PACKAGES && !isPackageUnlocked(pkg)

        fun visibleRecord(record: NotificationRecord): NotificationRecord = if (
            shouldHideBody(record.packageName) || VerificationPrivacy.privateNotification(record.title + "\n" + record.text)
        ) {
            record.copy(
                title = "[敏感通知]", text = "(已隐藏正文,来源: ${record.packageName})",
                channelId = null, category = null, groupKey = null,
            )
        } else {
            record
        }

        /** 设置某包的正文读取授权并持久化。 */
        fun setPackageUnlocked(pkg: String, unlocked: Boolean): Boolean = synchronized(stateLock) {
            if (pkg !in SENSITIVE_PACKAGES) return@synchronized false
            val context = appContext
            if (context != null && !verifyListenerAccess(context)) return@synchronized false
            val updated = if (unlocked) unlockedPackages.value + pkg else unlockedPackages.value - pkg
            if (unlocked && context != null && !historyStore(context).redactPackage(pkg)) return@synchronized false
            val permissionChanged = updated != unlockedPackages.value
            if (permissionChanged) invalidateRefresh()
            unlockedPackages.value = updated
            val historyOk = unlocked || context == null || historyStore(context).redactPackage(pkg)
            val saved = persistDecision(
                normalize(
                    _recentNotifications.value.map { record ->
                        val visible = visibleRecord(record)
                        if (permissionChanged && record.packageName == pkg) {
                            visible.copy(historyVersion = UUID.randomUUID().toString())
                        } else {
                            visible
                        }
                    },
                ),
            )
            if (!saved && unlocked) unlockedPackages.value = updated - pkg
            saved && historyOk
        }

        fun postId(record: NotificationRecord): String = postId(keyOf(record), record.timestamp)

        private fun postId(key: String, timestamp: Long): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
            return "$timestamp:" + android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
        }

        private fun persistDecision(records: List<NotificationRecord>): Boolean {
            _recentNotifications.value = records
            persistedSequence = ++persistenceSequence
            return commitDecision(records)
        }

        private fun commitDecision(records: List<NotificationRecord>, clearedMarkers: Set<String> = clearedPosts): Boolean {
            val prefs = preferences ?: return appContext == null
            return runCatching {
                prefs.edit()
                    .putString(KEY_RECORDS, AppJson.encodeToString(ListSerializer(NotificationRecord.serializer()), records))
                    .putStringSet(KEY_UNLOCKED_PACKAGES, unlockedPackages.value)
                    .putLong(KEY_CLEARED_AT, clearedAt)
                    .putStringSet(KEY_DELETED, deletedPosts)
                    .putStringSet(KEY_CLEARED_POSTS, clearedMarkers)
                    .commit()
            }.onFailure { Logger.w(TAG, "保存通知变更失败", it) }.getOrDefault(false)
        }

        private fun acceptsRefresh(service: MuseNotificationListenerService, generation: Long): Boolean =
            !VerificationPrivacy.active && serviceInstance === service && connected && generation == _refreshGeneration.value &&
                verifyListenerAccess(service.applicationContext)

        /** 在同一连接和授权代次内读取、提交、报告。旧批次不得标记当前通知为失效。 */
        fun refreshActiveNotifications(onComplete: (Boolean) -> Unit = {}) {
            refreshWithHistory { complete, _ -> onComplete(complete) }
        }

        internal fun refreshWithHistory(onComplete: (Boolean, Int) -> Unit) {
            val service = serviceInstance
            val generation = _refreshGeneration.value
            if (service == null || !connected) {
                onComplete(false, 0)
                return
            }
            persistenceScope.launch {
                val missing = runCatching {
                    val baseline = synchronized(stateLock) {
                        check(acceptsRefresh(service, generation))
                        _recentNotifications.value
                    }
                    check(!VerificationPrivacy.active)
                    val active = checkNotNull(service.activeNotifications)
                    val keys = active.mapTo(mutableSetOf(), ::sourceKey)
                    val records = active.mapNotNull { service.prepareNotification(it) }
                    synchronized(stateLock) {
                        if (!acceptsRefresh(service, generation) || baseline !== _recentNotifications.value) {
                            return@synchronized null
                        }
                        service.applyRefresh(generation, baseline, keys, records)
                    }
                }.onFailure { error ->
                    Logger.w(TAG, "Notification refresh failed: " + error.javaClass.simpleName)
                }.getOrNull()
                val valid = missing != null && synchronized(stateLock) { acceptsRefresh(service, generation) }
                onComplete(valid && missing == 0, if (valid) missing else 0)
            }
        }

        /** 根据系统对象构建跨进程稳定键。 */
        private fun sourceKey(sbn: StatusBarNotification): String {
            val key = "${sbn.key}|${sbn.id}|${sbn.tag.orEmpty()}"
            // Android embeds the app-supplied tag in the key. Keep a stable opaque ID for tagged posts.
            return if (sbn.tag.isNullOrEmpty()) key else postId(key, 0L)
        }

        /** 初始化持久化存储;可由 UI 先调用,不必等系统绑定监听服务。 */
        fun initialize(context: Context) {
            synchronized(stateLock) {
                val application = context.applicationContext
                if (appContext !== application) {
                    appContext = application
                    initialized = false
                    preferences = null
                    history?.close()
                    history = null
                    deletedPosts = emptySet()
                    clearedPosts = emptySet()
                    clearedAt = 0L
                    unlockedPackages.value = emptySet()
                    accessGeneration++
                    invalidateRefresh()
                    _recentNotifications.value = emptyList()
                }
                if (!verifyListenerAccess(context)) return
                if (initialized) {
                    val recent = normalize(_recentNotifications.value)
                    if (recent.size != _recentNotifications.value.size) updateRecords { recent }
                    return
                }
                val prefs = context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                preferences = prefs
                val restored = prefs.getString(KEY_RECORDS, null)
                    ?.let { raw ->
                        runCatching {
                            AppJson.decodeFromString(
                                ListSerializer(NotificationRecord.serializer()),
                                raw,
                            )
                        }.onFailure { error ->
                            Logger.w(TAG, "通知记录恢复失败,清空损坏缓存: ${error.message}", error)
                            prefs.edit().remove(KEY_RECORDS).apply()
                        }.getOrNull()
                    }
                    .orEmpty()
                unlockedPackages.value = prefs.getStringSet(KEY_UNLOCKED_PACKAGES, emptySet())
                    ?.toSet()
                    .orEmpty()
                clearedAt = prefs.getLong(KEY_CLEARED_AT, 0L)
                deletedPosts = prefs.getStringSet(KEY_DELETED, emptySet()).orEmpty().toSet()
                clearedPosts = prefs.getStringSet(KEY_CLEARED_POSTS, emptySet()).orEmpty().toSet()
                val visible = normalize(restored.map(::visibleRecord))
                _recentNotifications.value = visible
                if (visible != restored) persistAsync(visible)
                val generation = accessGeneration
                persistenceScope.launch {
                    synchronized(stateLock) {
                        if (generation == accessGeneration && application === appContext) {
                            historyStore(application).prune(System.currentTimeMillis())
                        }
                    }
                }
                initialized = true
            }
        }

        /** 当前应用是否已在系统通知使用权列表中。 */
        fun hasListenerAccess(context: Context): Boolean = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val component = ComponentName(context, MuseNotificationListenerService::class.java)
                context.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(component) == true
            } else {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            }
        }.onFailure { error ->
            Logger.w(TAG, "读取通知使用权失败: ${error.message}", error)
        }.getOrDefault(false)

        private fun verifyListenerAccess(context: Context): Boolean = synchronized(stateLock) {
            val allowed = hasListenerAccess(context)
            // 授权与连接是两个状态。首次同步前撤权也要阻止旧通知写入历史。
            if (historyAccess.observe(allowed, System.currentTimeMillis())) {
                accessGeneration++
                invalidateRefresh()
            }
            if (allowed) return@synchronized true
            connected = false
            _recentNotifications.value = emptyList()
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            initialized = false
            unlockedPackages.value = emptySet()
            if ((prefs.contains(KEY_RECORDS) || prefs.contains(KEY_UNLOCKED_PACKAGES)) &&
                !prefs.edit().remove(KEY_RECORDS).remove(KEY_UNLOCKED_PACKAGES).commit()
            ) {
                Logger.w(TAG, "撤销通知使用权后清除通知缓存失败")
            }
            historyStore(context).clear()
            false
        }

        private fun historyStore(context: Context): NotificationHistoryStore =
            history ?: NotificationHistoryStore(File(context.filesDir, NotificationHistoryStore.FILE_NAME)).also { history = it }

        /** 查询最近通知(供 ToolRegistry 调用)。 */
        fun getRecent(
            context: Context,
            limit: Int = 20,
            packageName: String? = null,
            query: String? = null,
            unreadOnly: Boolean = false,
            activeOnly: Boolean = false,
        ): List<NotificationRecord>? = synchronized(stateLock) {
            initialize(context)
            if (!verifyListenerAccess(context)) return@synchronized null
            if (VerificationPrivacy.active) return@synchronized null
            val normalizedQuery = query?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            val records = _recentNotifications.value
                .map(::visibleRecord)
                .let { list ->
                    list.filter { record ->
                        (packageName.isNullOrBlank() || record.packageName == packageName) &&
                            (!unreadOnly || !record.isRead) &&
                            (!activeOnly || record.isActive) &&
                            (normalizedQuery == null || record.matches(normalizedQuery))
                    }
                }
                .take(limit.coerceIn(1, MAX_RECENT_NOTIFICATIONS))
            records.takeIf { verifyListenerAccess(context) }
        }

        fun readAuthorizedHistory(context: Context, limit: Int): List<NotificationHistoryStore.Entry>? = synchronized(stateLock) {
            if (VerificationPrivacy.active) return@synchronized null
            initialize(context)
            if (!verifyListenerAccess(context)) return@synchronized null
            val store = historyStore(context)
            val entries = store.recent(limit.coerceAtMost(NotificationHistoryStore.MAX_ENTRIES)).map { entry ->
                if (shouldHideBody(entry.packageName)) entry.copy(title = "", text = "") else entry
            }
            entries.takeIf { verifyListenerAccess(context) }
        }

        /** 当前已出现过的来源包名,供 UI 筛选菜单使用。 */
        fun getPackages(): List<String> = _recentNotifications.value
            .map { it.packageName }
            .distinct()
            .sorted()

        /** v1.0.92: 最近通知记录中出现过的高敏包(供消息桥授权 UI 列表)。 */
        fun getSensitivePackagesPresent(): List<String> = _recentNotifications.value
            .map { it.packageName }
            .filter { it in SENSITIVE_PACKAGES }
            .distinct()
            .sorted()

        /** 获取单条记录的稳定键,兼容旧版没有 sourceKey 的记录。 */
        fun keyOf(record: NotificationRecord): String = record.sourceKey
            .takeIf { it.isNotBlank() }
            ?: "legacy:${record.packageName}:${record.timestamp}:${record.title}:${record.text}"

        internal fun markHistoryRead(selection: Set<String>): NotificationHistoryChange = synchronized(stateLock) {
            val context = appContext ?: return@synchronized NotificationHistoryChange.Failed
            if (!verifyListenerAccess(context)) return@synchronized NotificationHistoryChange.Failed
            val records = normalize(_recentNotifications.value)
            val selected = selectHistoryVersions(records, selection)
                ?: return@synchronized NotificationHistoryChange.Changed
            if (selected.all { it.isRead }) return@synchronized NotificationHistoryChange.Applied
            val updated = records.map { record ->
                if (record.historyVersion in selection && !record.isRead) record.copy(isRead = true) else record
            }
            if (!commitDecision(updated)) {
                if (!commitDecision(records)) Logger.w(TAG, "标读失败后无法恢复最近通知缓存")
                return@synchronized NotificationHistoryChange.Failed
            }
            persistedSequence = ++persistenceSequence
            _recentNotifications.value = updated
            NotificationHistoryChange.Applied
        }

        private fun selectHistoryVersions(records: List<NotificationRecord>, selection: Set<String>): List<NotificationRecord>? =
            records.filter { it.historyVersion in selection }.takeIf { it.isNotEmpty() && it.size == selection.size }

        /** 删除单条记录。 */
        fun delete(record: NotificationRecord): Boolean = synchronized(stateLock) {
            val context = appContext ?: return@synchronized false
            if (!verifyListenerAccess(context)) return@synchronized false
            val id = postId(record)
            if (_recentNotifications.value.none { it.historyVersion == record.historyVersion }) return@synchronized false
            if (!historyStore(context).removeRecord(record.packageName, keyOf(record), record.timestamp)) {
                return@synchronized false
            }
            serviceInstance?.pendingHistoryVersions?.remove(record.historyVersion)
            val earliest = System.currentTimeMillis() - RETENTION_MS
            deletedPosts = (deletedPosts.filter { it.substringBefore(':').toLongOrNull()?.let { at -> at >= earliest } == true } + id)
                .sortedByDescending { it.substringBefore(':').toLongOrNull() }
                .take(NotificationHistoryStore.MAX_ENTRIES).toSet()
            persistDecision(_recentNotifications.value.filterNot { postId(it) == id })
        }

        fun exportJson(selection: Set<String>? = null): String = synchronized(stateLock) {
            val allowed = appContext?.let(::verifyListenerAccess) == true
            val records = if (allowed) {
                normalize(_recentNotifications.value)
                    .filter { selection == null || postId(it) in selection }.map(::visibleRecord)
            } else {
                emptyList()
            }
            AppJson.encodeToString(ListSerializer(NotificationRecord.serializer()), records)
        }

        internal fun exportHistory(selection: Set<String>): String? = synchronized(stateLock) {
            val context = appContext ?: return@synchronized null
            if (!verifyListenerAccess(context)) return@synchronized null
            val selected = selectHistoryVersions(normalize(_recentNotifications.value), selection)
                ?: return@synchronized null
            AppJson.encodeToString(ListSerializer(NotificationRecord.serializer()), selected.map(::visibleRecord))
                .takeIf { verifyListenerAccess(context) }
        }

        internal fun canExportHistory(selection: Set<String>): Boolean = synchronized(stateLock) {
            val context = appContext ?: return@synchronized false
            verifyListenerAccess(context) && selectHistoryVersions(normalize(_recentNotifications.value), selection) != null
        }

        internal fun prepareHistoryClear(filter: NotificationHistoryFilter): NotificationHistoryClearPlan? = synchronized(stateLock) {
            val context = appContext ?: return@synchronized null
            if (!verifyListenerAccess(context)) return@synchronized null
            val entries = historyEntriesForClear(context) ?: return@synchronized null
            NotificationHistoryClearPlan.capture(filter, accessGeneration, normalize(_recentNotifications.value), entries)
        }

        internal fun clearHistory(plan: NotificationHistoryClearPlan): NotificationHistoryChange = synchronized(stateLock) {
            val context = appContext ?: return@synchronized NotificationHistoryChange.Failed
            if (!verifyListenerAccess(context)) return@synchronized NotificationHistoryChange.Failed
            val records = normalize(_recentNotifications.value)
            val entries = historyEntriesForClear(context) ?: return@synchronized NotificationHistoryChange.Failed
            val current = NotificationHistoryClearPlan.capture(plan.filter, accessGeneration, records, entries)
            if (plan.totalCount == 0 || plan != current) return@synchronized NotificationHistoryChange.Changed

            // Reject replay of cleared posts when synchronizing the system tray. Live callbacks can
            // still deliver a new post, even if it arrived before the disk write or reuses a key.
            val earliest = System.currentTimeMillis() - RETENTION_MS
            val clearedMarkers = clearedPosts.filterTo(mutableSetOf()) { marker ->
                marker.substringBefore(':').toLongOrNull()?.let { it >= earliest } == true
            }.apply {
                records.mapTo(this, ::postId)
                entries.filter { it.sourceKey.isNotBlank() }.mapTo(this) { postId(it.sourceKey, it.atMillis) }
            }
            if (!commitDecision(emptyList(), clearedMarkers) || !historyStore(context).clear()) {
                if (!commitDecision(records)) Logger.w(TAG, "清空历史失败后无法恢复最近通知缓存")
                return@synchronized NotificationHistoryChange.Failed
            }
            clearedPosts = clearedMarkers
            accessGeneration++
            invalidateRefresh()
            persistedSequence = ++persistenceSequence
            _recentNotifications.value = emptyList()
            NotificationHistoryChange.Applied
        }

        private fun historyEntriesForClear(context: Context): List<NotificationHistoryStore.Entry>? {
            val file = File(context.filesDir, NotificationHistoryStore.FILE_NAME)
            if (file.exists() && (!file.isFile || !file.canRead())) {
                Logger.w(TAG, "无法读取待清空的本机通知历史")
                return null
            }
            return historyStore(context).recent(NotificationHistoryStore.MAX_ENTRIES)
        }

        fun clearAll(): Boolean = synchronized(stateLock) {
            val context = appContext ?: return@synchronized false
            if (!historyStore(context).clear()) return@synchronized false
            accessGeneration++
            invalidateRefresh()
            clearedAt = System.currentTimeMillis()
            deletedPosts = emptySet()
            persistDecision(emptyList())
        }

        private fun updateRecords(transform: (List<NotificationRecord>) -> List<NotificationRecord>) {
            val snapshot = synchronized(stateLock) {
                val updated = normalize(transform(_recentNotifications.value))
                _recentNotifications.value = updated
                updated
            }
            persistAsync(snapshot)
        }

        private fun persistAsync(snapshot: List<NotificationRecord>) {
            val prefs = preferences ?: return
            val encoded = runCatching {
                AppJson.encodeToString(ListSerializer(NotificationRecord.serializer()), snapshot)
            }.getOrElse { error ->
                Logger.w(TAG, "通知记录序列化失败: ${error.message}", error)
                return
            }
            val (sequence, generation) = synchronized(stateLock) {
                if (snapshot !== _recentNotifications.value) return
                persistenceSequence += 1
                persistenceSequence to accessGeneration
            }
            persistenceScope.launch {
                persistenceMutex.withLock {
                    // IO 调度可能乱序,旧快照即使后拿到锁也不能覆盖新快照。
                    synchronized(stateLock) {
                        val context = appContext ?: return@withLock
                        if (sequence < persistedSequence || generation != accessGeneration || !verifyListenerAccess(context)) return@withLock
                        if (prefs.edit().putString(KEY_RECORDS, encoded).commit()) persistedSequence = sequence
                    }
                }
            }
        }

        private fun normalize(records: List<NotificationRecord>): List<NotificationRecord> {
            val earliest = System.currentTimeMillis() - RETENTION_MS
            return records.filter { it.timestamp >= earliest }
                .distinctBy(::keyOf)
                .sortedByDescending { it.timestamp }
                .take(MAX_RECENT_NOTIFICATIONS)
        }
    }

    private var lastRebindRequestAt = 0L

    override fun onCreate() {
        super.onCreate()
        synchronized(stateLock) {
            serviceInstance = this
            connected = false
            invalidateRefresh()
        }
        initialize(this)
    }

    override fun onDestroy() {
        synchronized(stateLock) {
            if (serviceInstance === this) {
                serviceInstance = null
                connected = false
                invalidateRefresh()
            }
        }
        super.onDestroy()
    }

    override fun onListenerConnected() {
        synchronized(stateLock) {
            if (serviceInstance !== this) return
            initialize(this)
            if (!verifyListenerAccess(this)) return
            connected = true
            invalidateRefresh()
        }
        Logger.i(TAG, "通知监听服务已连接")
        refreshActiveNotifications()
    }

    override fun onListenerDisconnected() {
        synchronized(stateLock) {
            if (serviceInstance !== this) return
            if (!verifyListenerAccess(this)) return
            connected = false
            invalidateRefresh()
        }
        Logger.w(TAG, "通知监听服务已断开")
        // Android 可能因系统回收/权限切换主动解绑;请求一次系统重绑,但做退避防止日志/IPC 风暴。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val now = System.currentTimeMillis()
            if (now - lastRebindRequestAt >= REBIND_BACKOFF_MS) {
                lastRebindRequestAt = now
                runCatching {
                    requestRebind(ComponentName(this, MuseNotificationListenerService::class.java))
                }.onFailure { error ->
                    Logger.w(TAG, "请求通知监听服务重绑失败: ${error.message}", error)
                }
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        runCatching { recordNotification(sbn) }
            .onFailure { error -> Logger.w(TAG, "处理通知失败: ${error.message}", error) }
    }

    private fun prepareNotification(sbn: StatusBarNotification): NotificationRecord? {
        val notification = checkNotNull(sbn.notification)
        val extras = notification.extras
        val pkg = sbn.packageName

        // 过滤掉系统 UI 和自身通知,避免噪音
        if (pkg in IGNORED_PACKAGES || VerificationPrivacy.active) return null

        val rawTitle = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        val rawText = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.joinToString("\n"),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
        )

        // 高敏包名默认只记来源不记正文;用户显式开启"消息桥"授权后,
        // 该包正文经 PII 遮蔽保留(未授权仍隐藏)。其余通知正文一律过 PII 遮蔽。
        // The collapsed title can supply the only label for a code in expanded text.
        val fields = listOf(
            rawTitle, rawText, extras.getCharSequence(Notification.EXTRA_TITLE),
            extras.getCharSequence(Notification.EXTRA_TEXT), extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
            notification.channelId, notification.category, sbn.tag, sbn.groupKey,
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
        )
        val bodyHidden = shouldHideBody(pkg) || VerificationPrivacy.privateNotification(fields.filterNotNull().joinToString("\n"))
        val (safeTitle, safeText) = if (bodyHidden) {
            "[敏感通知]" to "(已隐藏正文,来源: $pkg)"
        } else {
            rawTitle to rawText
        }
        val appLabel = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.onFailure { error -> Logger.d(TAG, "读取通知应用名称失败($pkg): ${error.message}") }
            .getOrDefault(pkg)

        return NotificationRecord(
            packageName = pkg,
            appLabel = appLabel,
            title = safeTitle,
            text = safeText,
            timestamp = sbn.postTime,
            sourceKey = sourceKey(sbn),
            channelId = notification.channelId.takeUnless { bodyHidden },
            category = notification.category.takeUnless { bodyHidden },
            groupKey = sbn.groupKey.takeUnless { bodyHidden || !sbn.tag.isNullOrEmpty() },
            priority = notification.priority,
            visibility = notification.visibility,
            isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            isClearable = sbn.isClearable,
            isActive = true,
            removedAt = null,
            removedReason = null,
            isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0,
        )

    }

    /** 在锁内合并。清理标记、敏感来源和较新通知始终优先。 */
    private fun mergeRecord(
        current: List<NotificationRecord>,
        record: NotificationRecord,
        recordHistory: Boolean,
    ): NotificationRecord? {
        if (record.timestamp <= clearedAt || record.timestamp < System.currentTimeMillis() - RETENTION_MS ||
            (deletedPosts.isNotEmpty() && postId(record) in deletedPosts) ||
            (!recordHistory && clearedPosts.isNotEmpty() && postId(record) in clearedPosts)
        ) return null
        val old = current.firstOrNull { keyOf(it) == keyOf(record) }
        if (old != null && old.timestamp > record.timestamp) return null
        val unchanged = old?.takeIf { it.title == record.title && it.text == record.text }
        val same = unchanged?.takeIf { !recordHistory && it.timestamp == record.timestamp }
        return visibleRecord(record.copy(isRead = unchanged?.isRead ?: false, historyVersion = same?.historyVersion ?: record.historyVersion))
    }

    private fun historyEntry(record: NotificationRecord): NotificationHistoryStore.Entry {
        val hidden = shouldHideBody(record.packageName)
        return NotificationHistoryStore.Entry(
            atMillis = record.timestamp,
            packageName = record.packageName,
            title = if (hidden) "" else record.title,
            text = if (hidden) "" else record.text,
            sourceKey = keyOf(record),
        )
    }

    // 只在当前连接内记住未写入的版本号。正文始终取自锁内最新、仍获准的记录。
    private val pendingHistoryVersions = mutableSetOf<String>()

    private fun applyRefresh(
        generation: Long,
        baseline: List<NotificationRecord>,
        activeKeys: Set<String>,
        records: List<NotificationRecord>,
    ): Int? {
        var staged = baseline.map {
            if (it.isActive && keyOf(it) !in activeKeys) it.copy(isActive = false, removedAt = System.currentTimeMillis()) else it
        }
        val additions = mutableListOf<NotificationRecord>()
        for (record in records) {
            val next = mergeRecord(staged, record, recordHistory = false) ?: continue
            if (historyAccess.mayRecord(next.timestamp) &&
                staged.none { keyOf(it) == keyOf(next) && historyAccess.mayRecord(it.timestamp) }
            ) {
                additions.add(next)
            }
            staged = listOf(next) + staged.filterNot { keyOf(it) == keyOf(next) }
        }
        val updated = normalize(staged)
        if (!acceptsRefresh(this, generation) || !commitDecision(updated)) return null
        persistedSequence = ++persistenceSequence
        _recentNotifications.value = updated
        additions.mapTo(pendingHistoryVersions) { it.historyVersion }
        val currentVersions = updated.associateBy { it.historyVersion }
        pendingHistoryVersions.retainAll(currentVersions.keys)
        for (version in pendingHistoryVersions.toList()) {
            val candidate = currentVersions.getValue(version)
            if (!acceptsRefresh(this, generation)) return null
            if (!candidate.isActive || !historyAccess.mayRecord(candidate.timestamp) ||
                mergeRecord(emptyList(), candidate, recordHistory = false) == null
            ) {
                pendingHistoryVersions.remove(candidate.historyVersion)
                continue
            }
            val saved = runCatching {
                historyStore(applicationContext).appendChecked(historyEntry(candidate))
            }.onFailure { error ->
                Logger.w(TAG, "Notification history append failed: " + error.javaClass.simpleName)
            }.getOrDefault(false)
            if (saved) pendingHistoryVersions.remove(candidate.historyVersion)
        }
        return pendingHistoryVersions.size
    }

    private fun recordNotification(sbn: StatusBarNotification) {
        val record = prepareNotification(sbn) ?: return
        val (snapshot, generation) = synchronized(stateLock) {
            if (!verifyListenerAccess(this)) return
            val current = _recentNotifications.value
            val next = mergeRecord(current, record, recordHistory = true) ?: return
            val updated = normalize(listOf(next) + current.filterNot { keyOf(it) == keyOf(record) })
            _recentNotifications.value = updated
            updated to accessGeneration
        }
        persistenceScope.launch {
            synchronized(stateLock) {
                if (generation == accessGeneration && verifyListenerAccess(applicationContext) &&
                    historyAccess.mayRecord(record.timestamp) && _recentNotifications.value.any { it.historyVersion == record.historyVersion }
                ) {
                    historyStore(applicationContext).append(historyEntry(record))
                }
            }
        }
        persistAsync(snapshot)
    }

    private fun firstNonBlank(vararg values: String?): String = values.firstOrNull { !it.isNullOrBlank() }.orEmpty()

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        markNotificationRemoved(sbn, null)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        markNotificationRemoved(sbn, reason)
    }

    private fun markNotificationRemoved(sbn: StatusBarNotification, reason: Int?) {
        val removedKey = sourceKey(sbn)
        updateRecords { current ->
            current.map { record ->
                if (keyOf(record) == removedKey) {
                    record.copy(
                        isActive = false,
                        removedAt = System.currentTimeMillis(),
                        removedReason = reason,
                    )
                } else {
                    record
                }
            }
        }
    }
}

/**
 * 单条通知记录(供 LLM 工具读取)。
 */
@Serializable
data class NotificationRecord(
    val packageName: String,
    val title: String,
    val text: String,
    val timestamp: Long,
    /** 系统 sbn.key,用于更新去重;旧记录为空时由内容生成兼容键。 */
    val sourceKey: String = "",
    /** 是否已在 Muse 中查看。 */
    val isRead: Boolean = false,
    /** 是否为常驻通知。 */
    val isOngoing: Boolean = false,
    /** 应用可读名称,取不到时回退包名。 */
    val appLabel: String = "",
    /** Android 通知渠道 id。 */
    val channelId: String? = null,
    /** Android 通知类别。 */
    val category: String? = null,
    /** 系统分组键。 */
    val groupKey: String? = null,
    /** 通知优先级与可见性。 */
    val priority: Int = Notification.PRIORITY_DEFAULT,
    val visibility: Int = Notification.VISIBILITY_PRIVATE,
    /** 是否为通知组摘要。 */
    val isGroupSummary: Boolean = false,
    /** 系统是否允许用户清除。 */
    val isClearable: Boolean = true,
    /** 通知是否仍存在于系统通知栏。 */
    val isActive: Boolean = true,
    /** 移除时间与系统移除原因(旧数据为空)。 */
    val removedAt: Long? = null,
    val removedReason: Int? = null,
    // Picker selections expire when a post is replaced or when the app process ends.
    @Transient internal val historyVersion: String = UUID.randomUUID().toString(),
)

private fun NotificationRecord.matches(query: String): Boolean = packageName.lowercase().contains(query) ||
    appLabel.lowercase().contains(query) ||
    title.lowercase().contains(query) ||
    text.lowercase().contains(query) ||
    channelId.orEmpty().lowercase().contains(query) ||
    category.orEmpty().lowercase().contains(query)
