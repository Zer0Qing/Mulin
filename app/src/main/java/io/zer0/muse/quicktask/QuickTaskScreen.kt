package io.zer0.muse.quicktask

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.diagnostics.WorkflowCode
import io.zer0.muse.diagnostics.WorkflowKind
import io.zer0.muse.diagnostics.WorkflowSource
import io.zer0.muse.diagnostics.WorkflowStage
import io.zer0.muse.diagnostics.WorkflowTraceRecorder
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.ReminderNotificationAccess
import io.zer0.muse.notification.reminderNotificationAccess
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.workspace.WorkspaceAudioPreview
import io.zer0.muse.util.launchSafely
import io.zer0.muse.workspace.WorkspaceAudioSource
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject
import java.time.Clock
import java.time.LocalDate

internal val QuickTaskAction.titleResource: Int
    get() = when (this) {
        QuickTaskAction.CALENDAR -> R.string.quick_task_calendar
        QuickTaskAction.TODO -> R.string.quick_task_todo
        QuickTaskAction.CHECKLIST -> R.string.quick_task_checklist
    }

@Serializable
private data class QuickTaskPageOrigin(
    val source: String,
    val fromFile: Boolean,
    val sample: Boolean,
    val missing: Int,
    val materialId: String?,
    val receiptId: String?,
    val inbox: Boolean,
    val action: QuickTaskAction?,
    val options: QuickTaskTemplateOptions,
    val templateId: String? = null,
)

private val pageHistorySaver = Saver<List<QuickTaskPageOrigin>, String>(
    save = { AppJson.encodeToString(it) },
    restore = { AppJson.decodeFromString<List<QuickTaskPageOrigin>>(it) },
)

@Serializable
private data class QuickTaskReminderRequest(
    val receipt: QuickTaskReceipt,
    val at: Long,
    val saveRule: Boolean,
    val generation: Long,
)

private val reminderRequestSaver = Saver<QuickTaskReminderRequest?, String>(
    save = { request -> request?.let { AppJson.encodeToString(it) } },
    restore = { AppJson.decodeFromString<QuickTaskReminderRequest>(it) },
)

private val importedTemplateSaver = Saver<SharedTaskTemplate?, String>(
    save = { template -> template?.let { AppJson.encodeToString(it) } },
    restore = { AppJson.decodeFromString<SharedTaskTemplate>(it) },
)

@Composable
internal fun QuickTaskScreen(
    initialIntent: Intent?,
    platform: QuickTaskPlatform,
    store: QuickTaskStore,
    onIntentConsumed: (Intent) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clock = remember { Clock.systemDefaultZone() }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    val libraryFlow = remember(store) {
        store.library.catch {
            Logger.w("QuickTask", "读取任务记录失败", it)
            error = R.string.quick_task_storage_unavailable
        }
    }
    val library by libraryFlow.collectAsStateWithLifecycle(initialValue = null)
    var source by rememberSaveable { mutableStateOf("") }
    var sourceFromFile by rememberSaveable { mutableStateOf(false) }
    var preferredAction by rememberSaveable { mutableStateOf<QuickTaskAction?>(null) }
    var preferredMaterial by rememberSaveable { mutableStateOf(QuickTaskMaterial.ANY) }
    var preferredShowSource by rememberSaveable { mutableStateOf(false) }
    var activeTemplateId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingTemplateId by rememberSaveable { mutableStateOf<String?>(null) }
    var importedTemplate by rememberSaveable(stateSaver = importedTemplateSaver) { mutableStateOf<SharedTaskTemplate?>(null) }
    var templateRequest by rememberSaveable { mutableStateOf<String?>(null) }
    val draftScroll = rememberScrollState()
    var widgetAdded by remember { mutableStateOf(platform.hasQuickWidget()) }
    var widgetNotice by rememberSaveable { mutableStateOf<Int?>(null) }
    var receiptRequest by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedReceipt by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedMaterialId by rememberSaveable { mutableStateOf<String?>(null) }
    var materialRequest by rememberSaveable { mutableStateOf<String?>(null) }
    var showInbox by rememberSaveable { mutableStateOf(false) }
    var pageHistory by rememberSaveable(stateSaver = pageHistorySaver) {
        mutableStateOf(emptyList<QuickTaskPageOrigin>())
    }
    val pageState = rememberSaveableStateHolder()
    var sample by rememberSaveable { mutableStateOf(false) }
    var missing by rememberSaveable { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var reminderAccess by remember { mutableStateOf(reminderNotificationAccess(context)) }
    var pendingReminder by rememberSaveable(stateSaver = reminderRequestSaver) {
        mutableStateOf<QuickTaskReminderRequest?>(null)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context, lifecycle, platform) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reminderAccess = reminderNotificationAccess(context)
                widgetAdded = platform.hasQuickWidget()
                if (widgetAdded) widgetNotice = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var audioPreview by remember { mutableStateOf<QuickTaskAudioPlayback?>(null) }
    val workspace = koinInject<WorkspaceManager>()
    val sessions = koinInject<SessionRepository>()

    fun selectAction(action: QuickTaskAction?, options: QuickTaskTemplateOptions = QuickTaskTemplateOptions(), templateId: String? = null) {
        preferredAction = action
        preferredMaterial = options.material
        preferredShowSource = options.showSource
        activeTemplateId = templateId
    }

    fun receive(input: QuickTaskInput) {
        when (input) {
            is QuickTaskInput.Content -> {
                source = input.text
                sourceFromFile = input.fromFile
                sample = false
                selectedReceipt = null
                selectedMaterialId = null
                showInbox = false
                missing = input.missing
            }
            is QuickTaskInput.Template -> importedTemplate = input.template
        }
    }

    fun perform(message: Int = R.string.quick_task_operation_failed, operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("QuickTask", "任务操作失败", failure)
                error = if (failure is QuickTaskInboxFull) R.string.quick_task_inbox_full else message
            } finally {
                busy = false
            }
        }
    }

    fun playAudio(material: QuickTaskInboxMaterial) {
        val reference = material.audio ?: return
        perform(R.string.workspace_audio_reference_unavailable) {
            val sessionId = material.chatSessionId
            if (reference.fromChat) {
                val parent = sessionId?.let { sessions.getSessionById(it) }
                check(parent != null && parent.deletedAt == null)
            }
            val media = checkNotNull(workspace.resolveMedia(reference.workspacePath, workspace.sessionMountIds(sessionId)))
            val audio = checkNotNull(WorkspaceAudioSource.from(media, reference.workspacePath, sessionId))
            check(audio.identity == reference.identity)
            audioPreview = QuickTaskAudioPlayback(material.label, audio, reference.positionMs)
        }
    }

    val sampleText = stringResource(R.string.quick_task_sample, LocalDate.now(clock).plusDays(7).toString())

    fun loadSample() {
        selectedReceipt = null
        selectedMaterialId = null
        showInbox = false
        source = sampleText
        sample = true
        sourceFromFile = false
        selectAction(QuickTaskAction.CALENDAR, QuickTaskTemplateOptions())
        missing = 0
    }

    fun openMaterial(material: QuickTaskInboxMaterial) {
        source = material.text
        sourceFromFile = material.fromFile
        missing = material.missingFiles
        sample = false
        selectedReceipt = null
        selectedMaterialId = material.id
        showInbox = false
        error = null
    }

    fun pageOrigin() = QuickTaskPageOrigin(
        source = source,
        fromFile = sourceFromFile,
        sample = sample,
        missing = missing,
        materialId = selectedMaterialId,
        receiptId = selectedReceipt,
        inbox = showInbox,
        action = preferredAction,
        options = QuickTaskTemplateOptions(preferredMaterial, preferredShowSource),
        templateId = activeTemplateId,
    )

    fun rememberOrigin() {
        // Drafts can be large. Keep nearby origins within Android's saved-state size limit.
        pageHistory = (pageHistory + pageOrigin()).takeLast(8)
    }

    fun restoreOrigin(origin: QuickTaskPageOrigin) {
        pageHistory = pageHistory.dropLast(1)
        source = origin.source
        sourceFromFile = origin.fromFile
        sample = origin.sample
        missing = origin.missing
        selectedMaterialId = origin.materialId
        selectedReceipt = origin.receiptId
        showInbox = origin.inbox
        selectAction(origin.action, origin.options, origin.templateId)
        error = null
    }

    fun visitMaterial(material: QuickTaskInboxMaterial) {
        rememberOrigin()
        openMaterial(material)
    }

    fun visitReceipt(id: String) {
        if (selectedReceipt == id) return
        val previous = pageHistory.lastOrNull()
        if (previous?.receiptId == id) {
            restoreOrigin(previous)
        } else {
            rememberOrigin()
            selectedReceipt = id
            showInbox = false
            error = null
        }
    }

    var pickingMaterial by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialIntent, pickingMaterial) {
        if (pickingMaterial) return@LaunchedEffect
        val intent = initialIntent ?: return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow { busy }.first { !it }
        val generation = ProcessWriteGate.generation
        templateRequest = intent.getStringExtra(QuickTaskActivity.EXTRA_TEMPLATE_ID)
        receiptRequest = intent.getStringExtra(QuickTaskActivity.EXTRA_RECEIPT_ID)
        materialRequest = intent.getStringExtra(QuickTaskActivity.EXTRA_MATERIAL_ID)
        if (intent.getBooleanExtra(QuickTaskActivity.EXTRA_INBOX, false)) {
            selectedReceipt = null
            showInbox = true
        }
        val shared = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE ||
            intent.action == Intent.ACTION_VIEW
        if (shared && intent.type != QuickTaskTemplateFile.MIME) {
            if (source.isNotBlank() || selectedReceipt != null || selectedMaterialId != null || showInbox) {
                rememberOrigin()
            }
            receive(QuickTaskInput.Content(""))
            draftScroll.scrollTo(0)
            templateRequest = null
            receiptRequest = null
            materialRequest = null
        } else if (showInbox || receiptRequest != null || templateRequest != null || materialRequest != null) {
            pageHistory = emptyList()
        }
        if (shared) {
            val sourceType = when {
                intent.type == QuickTaskTemplateFile.MIME -> WorkflowSource.SHARE_TEMPLATE
                intent.action == Intent.ACTION_SEND_MULTIPLE || intent.type?.startsWith("text/") != true ->
                    WorkflowSource.SHARE_FILES
                else -> WorkflowSource.SHARE_TEXT
            }
            val trace = WorkflowTraceRecorder.shared.start(WorkflowKind.MATERIAL, sourceType)
            var stage = WorkflowStage.READ
            busy = true
            error = null
            try {
                val input = platform.receive(intent)
                trace.record(
                    stage,
                    when {
                        input !is QuickTaskInput.Content -> WorkflowCode.OK
                        input.missing > 0 -> WorkflowCode.PARTIAL
                        input.text.isBlank() && input.originals.isEmpty() -> WorkflowCode.EMPTY
                        else -> WorkflowCode.OK
                    },
                )
                if (input is QuickTaskInput.Content) {
                    stage = WorkflowStage.ARCHIVE
                    val material = try {
                        store.captureMaterial(input, clock.millis(), generation)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        receive(input)
                        throw failure
                    }
                    receive(input)
                    trace.record(stage, if (material != null) WorkflowCode.OK else WorkflowCode.EMPTY)
                    if (material != null) {
                        openMaterial(material)
                    } else if (input.missing == 0) {
                        error = R.string.quick_task_read_failed
                    }
                } else {
                    receive(input)
                }
            } catch (cancelled: CancellationException) {
                trace.record(stage, WorkflowCode.CANCELLED)
                throw cancelled
            } catch (failure: Exception) {
                trace.record(
                    stage,
                    when (failure) {
                        is QuickTaskInboxFull -> WorkflowCode.CAPACITY
                        is SecurityException -> WorkflowCode.ACCESS_DENIED
                        else -> WorkflowCode.FAILED
                    },
                )
                Logger.w("QuickTask", "读取分享内容失败", failure)
                error = when {
                    failure is QuickTaskInboxFull -> R.string.quick_task_inbox_full
                    intent.type == QuickTaskTemplateFile.MIME -> R.string.quick_task_invalid_template
                    else -> R.string.quick_task_read_failed
                }
            } finally {
                busy = false
            }
        } else if (templateRequest == null && receiptRequest == null && intent.getBooleanExtra(QuickTaskActivity.EXTRA_SAMPLE, false)) {
            loadSample()
        }
        onIntentConsumed(intent)
    }
    LaunchedEffect(library, materialRequest) {
        val current = library ?: return@LaunchedEffect
        val id = materialRequest ?: return@LaunchedEffect
        val matched = current.materials.firstOrNull { it.id == id }
        if (matched != null) openMaterial(matched) else error = R.string.quick_task_inbox_material_unavailable
        materialRequest = null
    }
    LaunchedEffect(library, templateRequest) {
        val current = library ?: return@LaunchedEffect
        val id = templateRequest ?: return@LaunchedEffect
        val template = current.templates.firstOrNull { it.id == id }
        if (template == null) {
            selectAction(null)
            error = R.string.quick_task_template_unavailable
        } else {
            selectAction(template.action, template.options, template.id)
            error = null
        }
        selectedReceipt = null
        showInbox = false
        templateRequest = null
        draftScroll.scrollTo(0)
    }
    LaunchedEffect(library, receiptRequest) {
        val current = library ?: return@LaunchedEffect
        val id = receiptRequest ?: return@LaunchedEffect
        selectedReceipt = current.receipts.firstOrNull { it.id == id }?.id
        showInbox = false
        if (selectedReceipt == null) error = R.string.quick_task_receipt_unavailable
        receiptRequest = null
    }

    val chooseMaterial = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickingMaterial = false
        if (uri != null) {
            perform(R.string.quick_task_read_failed) {
                val generation = ProcessWriteGate.generation
                val input = platform.pickContent(uri)
                val entry = if (missing > 0) {
                    store.completeMaterial(input, source, missing, selectedMaterialId, clock.millis(), generation)
                } else {
                    store.captureMaterial(input, clock.millis(), generation)
                }
                if (entry == null) error = R.string.quick_task_read_failed else openMaterial(entry)
            }
        }
    }
    val chooseTemplate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform(R.string.quick_task_invalid_template) { importedTemplate = platform.readTemplate(uri) }
    }
    fun scheduleReminder(request: QuickTaskReminderRequest) {
        val next = request.receipt
        if (selectedReceipt != next.id || ProcessWriteGate.restoring || request.generation != ProcessWriteGate.generation) return
        if (request.at <= clock.millis()) {
            error = R.string.quick_task_reminder_past
            return
        }
        reminderAccess = reminderNotificationAccess(context)
        if (reminderAccess != ReminderNotificationAccess.AVAILABLE) return
        perform(R.string.quick_task_reminder_failed) {
            store.change(next.id, request.generation) { current ->
                check(
                    current.reminderAt == next.reminderAt && current.reminderCancelled == next.reminderCancelled &&
                        current.reminderNeedsReview == next.reminderNeedsReview,
                )
                current.copy(
                    draft = next.draft,
                    reminderMinutes = next.reminderMinutes,
                    savedRuleApplied = next.savedRuleApplied,
                    reminderAt = request.at,
                    reminderNeedsReview = false,
                    reminderCancelled = false,
                )
            }
            if (platform.scheduleReminder(next, request.at)) {
                if (request.saveRule) store.setCalendarLead(next.reminderMinutes)
            } else {
                reminderAccess = reminderNotificationAccess(context)
                if (request.at <= clock.millis()) error = R.string.quick_task_reminder_past
            }
        }
    }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = pendingReminder
        pendingReminder = null
        reminderAccess = reminderNotificationAccess(context)
        if (granted && request != null) scheduleReminder(request)
    }
    val receipt = library?.receipts?.firstOrNull { it.id == selectedReceipt }
    val material = library?.materials?.firstOrNull { it.id == selectedMaterialId }
    val receiptMaterial = receipt?.let { current ->
        library?.materials?.firstOrNull { it.id == current.materialId && it.matchesSource(current.source) }
    }
    val inboxScroll = rememberScrollState()
    val receiptScroll = rememberScrollState()
    val scroll = when {
        receipt != null -> receiptScroll
        showInbox -> inboxScroll
        else -> draftScroll
    }
    LaunchedEffect(selectedReceipt) { receiptScroll.scrollTo(0) }
    LaunchedEffect(selectedMaterialId) { draftScroll.scrollTo(0) }
    val back = {
        val origin = pageHistory.lastOrNull()
        if (origin != null) {
            restoreOrigin(origin)
        } else if (selectedReceipt != null) {
            selectedReceipt = null
            error = null
        } else if (showInbox) {
            showInbox = false
            error = null
        } else {
            onBack()
        }
    }
    BackHandler(enabled = selectedReceipt != null || showInbox || pageHistory.isNotEmpty(), onBack = back)

    MusePageScaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            MuseTopBar(
                title = stringResource(
                    when {
                        receipt != null -> R.string.quick_task_receipt
                        showInbox -> R.string.quick_task_inbox_title
                        else -> R.string.quick_task_title
                    },
                ),
                onBack = back,
                actions = {
                    if (receipt == null && !showInbox && library != null) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.quick_task_inbox_title),
                            onClick = {
                                rememberOrigin()
                                showInbox = true
                            },
                            enabled = !busy,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            leadingIcon = MuseIcons.inbox,
                            fillWidth = false,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(scroll)
                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.cardGap),
        ) {
            error?.let { message ->
                MuseErrorStateBox(
                    message = stringResource(message),
                    onDismiss = { error = null },
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (busy) {
                MuseSurface(shape = MuseShapes.large) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        MuseSpinner(size = MuseIconSizes.iconSmall)
                        Text(
                            text = stringResource(R.string.quick_task_reading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val current = library
            if (receipt != null) {
                receiptMaterial?.let { linked ->
                    MuseSurface(shape = MuseShapes.extraLarge) {
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            TaskTextButton(R.string.quick_task_inbox_open_material, !busy) { visitMaterial(linked) }
                            QuickTaskDocumentSources(linked, store, platform, enabled = !busy)
                            MaterialHandoffAction(linked, store, enabled = !busy)
                            MaterialPackageExportAction(linked, receipt, store, enabled = !busy)
                            MaterialSyncSendAction(linked, receipt, enabled = !busy)
                            linked.audio?.let { reference ->
                                AudioReferenceButton(reference, !busy) { playAudio(linked) }
                            }
                            val linkedAction = when (receipt.action) {
                                QuickTaskAction.CALENDAR -> QuickTaskAction.CHECKLIST
                                QuickTaskAction.CHECKLIST -> QuickTaskAction.CALENDAR
                                QuickTaskAction.TODO -> null
                            }
                            if (linkedAction != null && current != null) {
                                val related = current.receiptForMaterial(linked, linkedAction)
                                if (related != null) {
                                    TaskTextButton(linkedAction.existingReceiptResource, !busy) { visitReceipt(related.id) }
                                } else if (linked.text.isNotBlank() &&
                                    current.receipts.size < QuickTaskStore.MAX_RECEIPTS
                                ) {
                                    TaskTextButton(linkedAction.titleResource, !busy) {
                                        val draft = QuickTaskDrafts.build(
                                            linkedAction,
                                            linked.text,
                                            clock,
                                            current.calendarLead,
                                        )
                                        val origin = pageOrigin()
                                        perform {
                                            val id = store.openOrAddMaterialReceipt(draft, linked.id)
                                            if (pageOrigin() == origin) visitReceipt(id)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val reminderFlow = remember(receipt.id, receipt.reminderAt) { platform.observeReminder(receipt.id) }
                val alarm by reminderFlow.collectAsStateWithLifecycle(initialValue = null)
                pageState.SaveableStateProvider("receipt:${receipt.id}") {
                    QuickTaskReceiptContent(
                        receipt = receipt,
                        alarm = alarm,
                        reminderAccess = reminderAccess,
                        clock = clock,
                        busy = busy,
                        onUpdate = { next -> perform { store.change(receipt.id) { next } } },
                        onSaveList = { expected, items ->
                            store.change(receipt.id) { currentReceipt ->
                                check(currentReceipt.draft.items == expected)
                                currentReceipt.withListItems(items)
                            }
                        },
                        onHandoff = { next, start, end ->
                            perform(R.string.quick_task_calendar_unavailable) {
                                val editor = platform.calendarEditor(next.draft, start, end)
                                store.change(next.id) {
                                    it.copy(
                                        draft = next.draft,
                                        reminderMinutes = next.reminderMinutes,
                                        savedRuleApplied = next.savedRuleApplied,
                                        status = QuickTaskStatus.NEEDS_CHECK,
                                    )
                                }
                                try {
                                    context.startActivity(editor)
                                } catch (failure: Exception) {
                                    store.change(next.id) { it.copy(status = QuickTaskStatus.REVIEW) }
                                    throw failure
                                }
                                store.change(next.id) { it.copy(status = QuickTaskStatus.HANDED_OFF) }
                            }
                        },
                        onOpenLocation = { location ->
                            perform(R.string.quick_task_map_unavailable) {
                                val point = "geo:0,0?q=${Uri.encode(location)}".toUri()
                                context.startActivity(Intent(Intent.ACTION_VIEW, point))
                            }
                        },
                        onOpenReminderSettings = {
                            perform(R.string.quick_task_reminder_settings_unavailable) {
                                val access = reminderNotificationAccess(context)
                                val settings = if (access == ReminderNotificationAccess.CHANNEL_BLOCKED) {
                                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_CHANNEL_ID, MuseNotificationManager.CHANNEL_PROACTIVE_MESSAGE)
                                } else {
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                }
                                context.startActivity(settings.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                            }
                        },
                        onRemind = { next, at, saveRule ->
                            if (!busy && pendingReminder == null) {
                                val request = QuickTaskReminderRequest(next, at, saveRule, ProcessWriteGate.generation)
                                reminderAccess = reminderNotificationAccess(context)
                                if (reminderAccess == ReminderNotificationAccess.APP_BLOCKED &&
                                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    pendingReminder = request
                                    requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    scheduleReminder(request)
                                }
                            }
                        },
                        onCancelReminder = {
                            perform {
                                platform.cancelReminder(receipt.id)
                                store.change(receipt.id) {
                                    it.copy(reminderAt = null, reminderNeedsReview = false, reminderCancelled = true)
                                }
                            }
                        },
                        onRetryReminder = { at ->
                            reminderAccess = reminderNotificationAccess(context)
                            if (reminderAccess == ReminderNotificationAccess.AVAILABLE) {
                                perform(R.string.quick_task_reminder_delivery_failed) { check(platform.retryReminder(receipt.id, at)) }
                            }
                        },
                        onSaveRule = { minutes -> perform { store.setCalendarLead(minutes) } },
                        onSaveTemplate = { name, options ->
                            store.saveTemplate(name, receipt.action, options)
                        },
                        onShareResult = { title, body, notice ->
                            perform { context.startActivity(Intent.createChooser(platform.shareResultCard(title, body, notice), null)) }
                        },
                        onTryOwn = {
                            pageHistory = emptyList()
                            selectedReceipt = null
                            source = ""
                            sample = false
                            selectedMaterialId = null
                            sourceFromFile = false
                            missing = 0
                        },
                        onRemove = {
                            perform {
                                platform.cancelReminder(receipt.id)
                                store.remove(receipt.id)
                                pageState.removeState("receipt:${receipt.id}")
                                pageHistory = pageHistory.filterNot { it.receiptId == receipt.id }
                                if (selectedReceipt == receipt.id) back()
                            }
                        },
                    )
                }
            } else if (showInbox && current != null) {
                pageState.SaveableStateProvider("inbox") {
                    QuickTaskInboxContent(
                        materials = current.materials,
                        busy = busy,
                        onOpen = ::visitMaterial,
                        onRemove = { removed ->
                            perform {
                                store.removeMaterial(removed.id)
                                if (selectedMaterialId == removed.id) selectedMaterialId = null
                            }
                        },
                    )
                    MuseSurface(shape = MuseShapes.extraLarge) {
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            MaterialPackageImportAction(current, store, enabled = !busy) { imported ->
                                imported.library.materials.firstOrNull { it.id == imported.materialId }?.let(::visitMaterial)
                                imported.receiptId?.let(::visitReceipt)
                            }
                            MaterialSyncInboxAction(current, enabled = !busy) { imported ->
                                imported.library.materials.firstOrNull { it.id == imported.materialId }?.let(::visitMaterial)
                                imported.receiptId?.let(::visitReceipt)
                            }
                            MaterialOriginalArchiveAction(current.materials, enabled = !busy, store = store, onOpen = ::visitMaterial)
                            PickMaterialHandoffAction(enabled = !busy)
                        }
                    }
                }
            } else if (current != null) {
                current.templates.firstOrNull { it.id == activeTemplateId }?.let { template ->
                    MuseSurface(
                        shape = MuseShapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.quick_task_using_template, template.name),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            TaskTextButton(R.string.quick_task_exit_template, !busy) { selectAction(null) }
                        }
                    }
                }

                // ── 材料输入与来源卡片 ──
                MuseSurface(shape = MuseShapes.extraLarge) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        if (material != null) {
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                QuickTaskDocumentSources(material, store, platform, enabled = !busy)
                                material.audio?.let { reference ->
                                    AudioReferenceButton(reference, !busy) { playAudio(material) }
                                }
                                TaskTextButton(R.string.quick_task_inbox_share, !busy) {
                                    perform(R.string.quick_task_inbox_material_unavailable) {
                                        val originals = material.files.map { original ->
                                            original to checkNotNull(store.readableOriginal(material.id, original))
                                        }
                                        context.startActivity(Intent.createChooser(platform.shareMaterial(material, originals), null))
                                    }
                                }
                                MaterialHandoffAction(material, store, enabled = !busy)
                                MaterialPackageExportAction(material, null, store, enabled = !busy)
                                MaterialSyncSendAction(material, null, enabled = !busy)
                                material.chatSessionId?.let { session ->
                                    TaskTextButton(R.string.quick_task_inbox_open_chat, !busy) {
                                        val uri = Uri.Builder().scheme("muse").authority("session").appendPath(session).build()
                                        context.startActivity(Intent(Intent.ACTION_VIEW, uri, context, MainActivity::class.java))
                                    }
                                }
                                material.files.forEach { original ->
                                    MuseCapsuleButton(
                                        text = stringResource(R.string.quick_task_inbox_original, original.title),
                                        enabled = !busy,
                                        variant = IosCapsuleButtonVariant.Text,
                                        size = MuseButtonSize.Compact,
                                        fillWidth = false,
                                        onClick = {
                                            perform(R.string.quick_task_inbox_material_unavailable) {
                                                val owner = checkNotNull(material)
                                                val file = checkNotNull(store.readableOriginal(owner.id, original))
                                                context.startActivity(platform.openOriginal(original, file))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                        if (missing > 0) {
                            Text(
                                text = androidx.compose.ui.res.pluralStringResource(
                                    R.plurals.quick_task_share_incomplete,
                                    missing,
                                    missing,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (sample) {
                            Text(
                                text = stringResource(R.string.quick_task_sample_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        MuseTextField(
                            value = source,
                            onValueChange = {
                                source = it.take(QuickTaskDrafts.SOURCE_LIMIT)
                                if (source.isBlank()) sourceFromFile = false
                                sample = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            label = { Text(stringResource(R.string.quick_task_source)) },
                            minLines = 3,
                            maxLines = 7,
                        )
                        val draftMaterial = material?.takeIf { it.matchesSource(source) }
                        if (draftMaterial == null && material != null && source.isNotBlank() && !sample) {
                            Text(
                                text = stringResource(R.string.quick_task_edited_source_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.quick_task_choose_file),
                                onClick = {
                                    pickingMaterial = true
                                    if (!chooseMaterial.launchSafely(
                                            arrayOf("image/*", "text/*", "application/pdf") +
                                                io.zer0.muse.doc.OfficePreviewFormat.entries.map { it.mimeType },
                                            context,
                                        )
                                    ) {
                                        pickingMaterial = false
                                    }
                                },
                                enabled = !busy,
                                variant = IosCapsuleButtonVariant.Secondary,
                                size = MuseButtonSize.Compact,
                                leadingIcon = MuseIcons.folderOpen,
                                fillWidth = false,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.quick_task_try_sample),
                                onClick = { loadSample() },
                                enabled = !busy,
                                variant = IosCapsuleButtonVariant.Secondary,
                                size = MuseButtonSize.Compact,
                                leadingIcon = MuseIcons.sparkle,
                                fillWidth = false,
                            )
                            if (draftMaterial == null) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.quick_task_inbox_save),
                                    onClick = {
                                        val input = QuickTaskInput.Content(source, missing, sourceFromFile)
                                        val entry = QuickTaskInboxMaterial.capture(input, clock.millis()) ?: return@MuseCapsuleButton
                                        perform {
                                            store.saveMaterial(entry)
                                            selectedMaterialId = entry.id
                                        }
                                    },
                                    enabled = !sample && !busy && source.isNotBlank(),
                                    variant = IosCapsuleButtonVariant.Text,
                                    size = MuseButtonSize.Compact,
                                    leadingIcon = MuseIcons.inbox,
                                    fillWidth = false,
                                )
                            }
                        }
                    }
                }

                // ── 处理动作卡片组 ──
                val draftMaterial = material?.takeIf { it.matchesSource(source) }
                CardGroup {
                    (listOfNotNull(preferredAction) + QuickTaskAction.entries).distinct().forEach { action ->
                        val useTemplate = action == preferredAction
                        val expected = if (useTemplate) preferredMaterial else QuickTaskMaterial.ANY
                        val matchesMaterial = when (expected) {
                            QuickTaskMaterial.ANY -> true
                            QuickTaskMaterial.TEXT -> !sourceFromFile
                            QuickTaskMaterial.FILE -> sourceFromFile
                        }
                        val existing = draftMaterial?.let { current.receiptForMaterial(it, action) }
                        val label = if (existing == null) action.titleResource else action.existingReceiptResource
                        val canExecute = !busy && (
                            existing != null ||
                                (source.isNotBlank() && matchesMaterial && current.receipts.size < QuickTaskStore.MAX_RECEIPTS)
                            )
                        val actionIcon = when (action) {
                            QuickTaskAction.CALENDAR -> MuseIcons.calendar
                            QuickTaskAction.TODO -> MuseIcons.check
                            QuickTaskAction.CHECKLIST -> MuseIcons.fileText
                        }
                        content(key = action.name) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                if (!matchesMaterial && source.isNotBlank()) {
                                    Text(
                                        text = stringResource(expected.labelResource),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                MuseCapsuleButton(
                                    text = stringResource(label),
                                    enabled = canExecute,
                                    variant = if (useTemplate || action == QuickTaskAction.CALENDAR && preferredAction == null) {
                                        IosCapsuleButtonVariant.Primary
                                    } else {
                                        IosCapsuleButtonVariant.Secondary
                                    },
                                    leadingIcon = actionIcon,
                                    onClick = {
                                        val options = QuickTaskTemplateOptions(expected, useTemplate && preferredShowSource)
                                        val next = QuickTaskDrafts.build(action, source, clock, current.calendarLead, sample, options)
                                        val origin = pageOrigin()
                                        perform {
                                            val id = store.add(next, origin.materialId)
                                            if (pageOrigin() == origin) visitReceipt(id)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                if (current.receipts.size >= QuickTaskStore.MAX_RECEIPTS) {
                    Text(
                        text = stringResource(R.string.quick_task_history_full),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                QuickTaskTemplatesContent(
                    library = current,
                    busy = busy,
                    widgetAdded = widgetAdded,
                    widgetNotice = widgetNotice,
                    onImport = { chooseTemplate.launchSafely(arrayOf("*/*"), context) },
                    onUse = {
                        selectAction(it.action, it.options, it.id)
                        scope.launch { draftScroll.animateScrollTo(0) }
                    },
                    onEdit = { editingTemplateId = it.id },
                    onWidgetTemplate = { id ->
                        perform {
                            store.setWidgetTemplate(id)
                            platform.updateWidget()
                        }
                    },
                    onAddWidget = {
                        perform(R.string.quick_task_widget_unavailable) {
                            widgetAdded = platform.hasQuickWidget()
                            widgetNotice = if (widgetAdded) {
                                null
                            } else if (platform.requestQuickWidget()) {
                                R.string.quick_task_widget_confirm_add
                            } else {
                                R.string.quick_task_widget_unavailable
                            }
                        }
                    },
                    onShare = { template ->
                        perform { context.startActivity(Intent.createChooser(platform.shareTemplate(template), null)) }
                    },
                    onRemove = { template ->
                        perform {
                            store.removeTemplate(template.id)
                            if (activeTemplateId == template.id) selectAction(null)
                            platform.updateWidget()
                        }
                    },
                )
                QuickTaskLibraryContent(
                    library = current,
                    busy = busy,
                    onOpenReceipt = { visitReceipt(it.id) },
                    onSaveRule = { minutes -> perform { store.setCalendarLead(minutes) } },
                )
            }
            Spacer(Modifier.height(MuseSpacing.lg))
        }
    }
    audioPreview?.let { audio ->
        WorkspaceAudioPreview(audio.title, audio.source, { audioPreview = null }, null, audio.positionMs)
    }
    importedTemplate?.let { template ->
        QuickTaskTemplateDialog(
            titleResource = R.string.quick_task_import,
            action = template.action,
            initialName = stringResource(template.action.titleResource),
            initialOptions = template.options,
            confirmResource = R.string.quick_task_import_use,
            onDismiss = { importedTemplate = null },
            onSave = { name, options ->
                val saved = store.saveTemplate(name, template.action, options)
                selectAction(saved.action, saved.options, saved.id)
                selectedReceipt = null
                showInbox = false
            },
        )
    }
    library?.templates?.firstOrNull { it.id == editingTemplateId }?.let { template ->
        key(template.id) {
            QuickTaskTemplateDialog(
                titleResource = R.string.quick_task_edit_template,
                action = template.action,
                initialName = template.name,
                initialOptions = template.options,
                onDismiss = { editingTemplateId = null },
                onSave = { name, options ->
                    val edited = store.editTemplate(template, name, options)
                    if (activeTemplateId == edited.id) selectAction(edited.action, edited.options, edited.id)
                    if (library?.widgetTemplateId == edited.id) perform { platform.updateWidget() }
                },
            )
        }
    }
}

private data class QuickTaskAudioPlayback(val title: String, val source: WorkspaceAudioSource, val positionMs: Long)

@Composable
private fun AudioReferenceButton(reference: QuickTaskAudioReference, enabled: Boolean, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(R.string.workspace_audio_open_time, DateUtils.formatElapsedTime(reference.positionMs / 1000)),
        variant = IosCapsuleButtonVariant.Text,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun QuickTaskLibraryContent(
    library: QuickTaskLibrary,
    busy: Boolean,
    onOpenReceipt: (QuickTaskReceipt) -> Unit,
    onSaveRule: (Int?) -> Unit,
) {
    if (library.calendarLead != null) {
        var editRule by rememberSaveable { mutableStateOf(false) }
        CardGroup {
            item(
                key = "calendar-rule",
                onClick = if (busy) null else ({ editRule = true }),
                leadingContent = {
                    Icon(
                        imageVector = MuseIcons.clock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                    )
                },
                headlineContent = {
                    Text(stringResource(R.string.quick_task_saved_rule, reminderLabel(library.calendarLead)))
                },
                trailingContent = {
                    TaskTextButton(R.string.quick_task_edit_rule, !busy) { editRule = true }
                },
            )
        }
        if (editRule) {
            QuickTaskRuleDialog(
                initial = library.calendarLead,
                onDismiss = { editRule = false },
                onSave = {
                    onSaveRule(it)
                    editRule = false
                },
            )
        }
    }
    if (library.receipts.isNotEmpty()) {
        CardGroup(
            title = { Text(stringResource(R.string.quick_task_history)) },
        ) {
            library.receipts.forEach { receipt ->
                val name = receipt.draft.title.ifBlank {
                    receipt.draft.items.firstOrNull().orEmpty().ifBlank { stringResource(receipt.action.titleResource) }
                }
                val icon = when (receipt.action) {
                    QuickTaskAction.CALENDAR -> MuseIcons.calendar
                    QuickTaskAction.TODO -> MuseIcons.check
                    QuickTaskAction.CHECKLIST -> MuseIcons.fileText
                }
                item(
                    key = receipt.id,
                    onClick = if (busy) null else ({ onOpenReceipt(receipt) }),
                    leadingContent = {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = {
                        Text(
                            text = name.take(80),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Text(
                            text = stringResource(receipt.action.titleResource),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingContent = {
                        Icon(
                            imageVector = MuseIcons.chevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun TaskTextButton(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = onClick,
        enabled = enabled,
        variant = IosCapsuleButtonVariant.Text,
        size = MuseButtonSize.Compact,
        fillWidth = false,
    )
}
