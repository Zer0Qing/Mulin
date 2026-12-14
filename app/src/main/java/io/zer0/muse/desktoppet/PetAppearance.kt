package io.zer0.muse.desktoppet

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import io.zer0.muse.R

internal enum class BuiltInPet(val key: String, @StringRes val nameRes: Int) {
    XIAOMU("xiaomu", R.string.desktop_pet_xiaomu_name),
    XIAOLING("xiaoling", R.string.assistant_repo_default_name),
    ;

    @DrawableRes
    fun drawableRes(pose: PetPose): Int = when (this) {
        XIAOMU -> R.drawable.desktop_pet_xiaomu
        XIAOLING -> when (pose) {
            PetPose.STAND -> R.drawable.desktop_pet_xiaoling
            PetPose.BLINK -> R.drawable.desktop_pet_xiaoling_blink
            PetPose.WAVE_IN -> R.drawable.desktop_pet_xiaoling_wave_in
            PetPose.WAVE_OUT -> R.drawable.desktop_pet_xiaoling_wave_out
            PetPose.LISTEN -> R.drawable.desktop_pet_xiaoling_listen
            PetPose.IDEA -> R.drawable.desktop_pet_xiaoling_idea
            PetPose.STRETCH -> R.drawable.desktop_pet_xiaoling_stretch
            PetPose.TIPTOE -> R.drawable.desktop_pet_xiaoling_tiptoe
        }
    }
}

internal data class PetCustomArt(val base: String, val frames: Map<PetMotion, String> = emptyMap()) {
    val fileIds: Set<String> get() = frames.values.toSet() + base
}

internal data class PetAppearance(
    val builtIn: BuiltInPet = BuiltInPet.XIAOMU,
    val custom: PetCustomArt? = null,
    val useCustom: Boolean = false,
) {
    val activeCustom: PetCustomArt? get() = custom.takeIf { useCustom }
    val selectableMotions: Set<PetMotion> get() = activeCustom?.frames?.keys ?: PetMotion.entries.toSet()

    @get:StringRes
    val nameRes: Int get() = if (activeCustom == null) builtIn.nameRes else R.string.desktop_pet_custom_art

    fun description(resources: Resources): String = if (activeCustom == null) {
        resources.getString(R.string.desktop_pet_character, resources.getString(nameRes))
    } else {
        resources.getString(nameRes)
    }
}
