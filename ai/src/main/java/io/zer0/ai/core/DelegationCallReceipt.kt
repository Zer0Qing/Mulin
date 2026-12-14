package io.zer0.ai.core

import kotlinx.serialization.Serializable

@Serializable
enum class DelegationCallState {
    AWAITING_APPROVAL,
    RUNNING,
    COMPLETED,
    REJECTED,
    POLICY_BLOCKED,
    APPROVAL_FAILED,
    FAILED,
    CANCELLED,
    TIMED_OUT,
}

@Serializable
data class DelegationCallReceipt(
    val state: DelegationCallState,
    val assistantId: String?,
    val assistantName: String?,
    val task: String,
    val expectedModel: String? = null,
    val actualRequest: AcceptedModelRequest? = null,
    val result: String? = null,
    val error: String? = null,
    val httpCode: Int? = null,
    val expectedProviderId: String? = null,
    val retryNodeId: String? = null,
    val executionUncertain: Boolean = false,
)
