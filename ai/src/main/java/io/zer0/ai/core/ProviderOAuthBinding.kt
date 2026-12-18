package io.zer0.ai.core

import kotlinx.serialization.Serializable

@Serializable
data class ProviderOAuthBinding(val credentialId: String, val targetFingerprint: String)
