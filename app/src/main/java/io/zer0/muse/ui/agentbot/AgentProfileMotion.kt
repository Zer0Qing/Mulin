package io.zer0.muse.ui.agentbot

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.ui.common.animation.LocalMuseSharedScope
import io.zer0.muse.ui.common.animation.museSharedElement
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion

/** The pager invokes the header outside the chat page, so carry the page's visibility scope with it. */
internal class AgentProfileAvatarMotion(val key: String, val visibility: AnimatedVisibilityScope)

@Composable
internal fun Modifier.agentProfileAvatar(motion: AgentProfileAvatarMotion?): Modifier =
    if (motion == null) this else museSharedElement(motion.key, animatedVisibilityScope = motion.visibility)

@Composable
internal fun AgentProfilePages(
    profileOpen: Boolean,
    assistantId: String,
    openedFor: String?,
    navigation: BotPlanBarNavigation,
    detail: @Composable (AgentProfileAvatarMotion?) -> Unit,
    conversation: @Composable (AgentProfileAvatarMotion?) -> Unit,
) {
    val page: @Composable (Boolean, AgentProfileAvatarMotion?) -> Unit = { profile, motion ->
        if (profile) {
            detail(motion)
        } else {
            CompositionLocalProvider(LocalUi106BotPlanNavigation provides navigation) { conversation(motion) }
        }
    }
    if (LocalMuseSharedScope.current == null || MuseMotion.isReducedMotion()) {
        page(profileOpen, null)
        return
    }
    AnimatedContent(
        targetState = profileOpen,
        transitionSpec = {
            val enter = MuseMotion.fadeEnter(MuseAnimation.NORMAL_MS)
            val exit = MuseMotion.fadeExit(MuseAnimation.FAST_MS) + ExitTransition.KeepUntilTransitionsFinished
            (enter togetherWith exit).using(null)
        },
        label = "agent_profile",
    ) { profile ->
        // Even a lone entering avatar can activate the shared host. After a switch or restore,
        // arm the new header for the next click only once its page has finished entering.
        val settledHeader = !profile && transition.currentState == EnterExitState.Visible &&
            transition.targetState == EnterExitState.Visible
        val motion = if (assistantId.isNotBlank() && (openedFor == assistantId || settledHeader)) {
            remember(assistantId, this) { AgentProfileAvatarMotion("agent-profile-avatar-$assistantId", this) }
        } else {
            null
        }
        Box(if (profile == profileOpen) Modifier else Modifier.semantics { hideFromAccessibility() }) {
            page(profile, motion)
        }
    }
}
