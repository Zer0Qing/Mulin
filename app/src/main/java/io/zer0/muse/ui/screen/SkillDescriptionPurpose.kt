package io.zer0.muse.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.listPurpose

@Composable
internal fun rememberSkillListPurpose(skill: SkillEntity): String {
    val builtInPurpose = builtInSkillPurposeStrings[skill.id]
    if (builtInPurpose != null) return stringResource(builtInPurpose)
    return remember(skill.description, skill.parametersJson, skill.id, skill.implementationKotlin) { skill.listPurpose() }
}
