package io.zer0.muse.ui.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.zer0.muse.ui.common.form.MuseTextAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.provider.CapabilityAxisStatus
import io.zer0.muse.data.provider.CapabilityEvidence
import io.zer0.muse.data.provider.ModelAvailabilitySnapshot
import io.zer0.muse.data.provider.ModelEndpointLocality
import io.zer0.muse.data.provider.ModelProbeStage
import io.zer0.muse.data.provider.ProviderConnectionProbe
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.provider.canCheckModelStream
import io.zer0.muse.data.provider.canProbeModelStage
import io.zer0.muse.data.provider.modelProbeCostsTokens
import io.zer0.muse.data.provider.recordModelCatalogProbe
import io.zer0.muse.data.provider.recordModelReplyProbe
import io.zer0.muse.data.provider.recordModelStreamingProbe
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.ui.settings.messageRes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.vision.VISION_IMAGE_REFUSED
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.zer0.muse.data.primaryLocale

@Composable
internal fun ModelAvailabilityDetails(
    provider: ProviderConfig,
    model: Model,
    availability: ModelAvailabilitySnapshot,
    enabled: Boolean,
) {
    val locality = when (availability.endpointLocality) {
        ModelEndpointLocality.LOCAL -> R.string.model_probe_local
        ModelEndpointLocality.LAN -> R.string.model_probe_lan
        ModelEndpointLocality.CLOUD -> R.string.model_probe_cloud
    }
    Text(stringResource(locality), style = MaterialTheme.typography.labelMedium)
    availability.toProbeSummary().forEach { axis ->
        val stage = stageLabelRes(axis.stage)
        val observedAt = availability.observedAt[axis.stage]
        // 证据来源以快照为准：仅静态声明得出的结论显示为已声明，不冒充已验证。
        val declared = availability.evidenceFor(axis.stage) == CapabilityEvidence.DECLARED
        val status = when (val result = axis.status) {
            CapabilityAxisStatus.Unknown -> R.string.model_probe_not_checked
            CapabilityAxisStatus.Supported -> if (declared) R.string.model_probe_declared else R.string.model_probe_verified
            CapabilityAxisStatus.Unsupported -> if (axis.stage == ModelProbeStage.CATALOG_LIST) {
                R.string.model_probe_absent
            } else {
                R.string.model_probe_unsupported
            }
            is CapabilityAxisStatus.ProbeFailed -> result.messageRes()
        }
        val summary = stringResource(R.string.model_probe_axis_status, stringResource(stage), stringResource(status))
        val locale = LocalConfiguration.current.primaryLocale()
        val date = remember(observedAt, locale) {
            observedAt?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(it)) }
        }
        Text(
            text = if (date == null) summary else "$summary · $date",
            style = MaterialTheme.typography.bodySmall,
            color = if (axis.status is CapabilityAxisStatus.ProbeFailed) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    key(provider, model.id) {
        val scope = rememberCoroutineScope()
        var runningStage by remember { mutableStateOf<ModelProbeStage?>(null) }
        // 只探测要用的能力：已确认支持或没有探测方式（工具/图片/音频）的阶段不提供按钮。
        val probeStages = ModelProbeStage.entries.filter { stage ->
            availability.statusFor(stage) !is CapabilityAxisStatus.Supported && canProbeModelStage(provider, model, stage)
        }
        val undirectStages = ModelProbeStage.entries.filter { stage ->
            availability.statusFor(stage) is CapabilityAxisStatus.Unknown && !canProbeModelStage(provider, model, stage)
        }
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            probeStages.forEach { stage ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseTextAction(
                        text = stringResource(
                            if (runningStage == stage) R.string.audit11_probe_axis_running else R.string.audit11_probe_axis_action,
                            stringResource(stageLabelRes(stage)),
                        ),
                        labelMaxLines = 2,
                        modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                        enabled = enabled && runningStage == null,
                        onClick = {
                            runningStage = stage
                            scope.launch {
                                try {
                                    probeModelStage(provider, model, stage)
                                } finally {
                                    runningStage = null
                                }
                            }
                        },
                    )
                    Text(
                        stringResource(
                            if (modelProbeCostsTokens(stage)) R.string.audit11_probe_billed else R.string.audit11_probe_free,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (undirectStages.isNotEmpty()) {
                Text(
                    stringResource(R.string.audit11_probe_no_direct),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@StringRes
private fun stageLabelRes(stage: ModelProbeStage): Int = when (stage) {
    ModelProbeStage.CATALOG_LIST -> R.string.model_probe_catalog
    ModelProbeStage.TEXT_REPLY -> R.string.model_probe_reply
    ModelProbeStage.STREAMING -> R.string.model_probe_stream
    ModelProbeStage.TOOLS -> R.string.audit11_probe_tools_stage
    ModelProbeStage.IMAGE_INPUT -> R.string.ui106_models_image_input
    ModelProbeStage.AUDIO_INPUT -> R.string.model_probe_audio
}

private suspend fun probeModelStage(provider: ProviderConfig, model: Model, stage: ModelProbeStage) {
    val probe = ProviderConnectionProbe()
    val reference = ModelReference(provider.id, model.id)
    val revision = ModelCallHealthStore.revision(provider.id)
    when (stage) {
        ModelProbeStage.CATALOG_LIST -> {
            val catalog = withContext(Dispatchers.IO) { probe.checkLight(provider, model.id) }
            ModelCallHealthStore.recordIfCurrent(provider.id, revision) { recordModelCatalogProbe(reference, catalog) }
        }
        ModelProbeStage.TEXT_REPLY -> {
            val reply = withContext(Dispatchers.IO) { probe.checkModel(provider, model) }
            ModelCallHealthStore.recordIfCurrent(provider.id, revision) { recordModelReplyProbe(reference, reply) }
        }
        ModelProbeStage.STREAMING -> {
            if (!provider.canCheckModelStream(model)) return
            val stream = withContext(Dispatchers.IO) { probe.checkModelStream(provider, model) }
            ModelCallHealthStore.recordIfCurrent(provider.id, revision) { recordModelStreamingProbe(reference, stream) }
        }
        ModelProbeStage.TOOLS, ModelProbeStage.IMAGE_INPUT, ModelProbeStage.AUDIO_INPUT -> Unit
    }
}

private fun CapabilityAxisStatus.ProbeFailed.messageRes(): Int = modelProbeFailureMessageRes(reason)

internal fun modelProbeFailureMessageRes(reason: String?): Int = when (reason) {
    VISION_IMAGE_REFUSED -> R.string.model_probe_image_refused
    "STREAM_UNCONFIRMED" -> R.string.model_probe_stream_unconfirmed
    else -> ProviderProbeFailure.entries.firstOrNull { it.name == reason }?.messageRes() ?: R.string.model_probe_failed
}
