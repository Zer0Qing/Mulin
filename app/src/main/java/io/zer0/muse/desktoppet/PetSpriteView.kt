package io.zer0.muse.desktoppet

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import androidx.core.content.ContextCompat
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal open class PetSpriteView(context: Context) : ImageView(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
    private val artStore = PetArtStore(context.applicationContext)
    private val player = PetMotionPlayer(scope, ::render)
    private var appearance = PetAppearance()
    private var loadedAppearance: PetAppearance? = null
    private var motions = PetMotionOptions()
    private var art = emptyMap<PetPose, Bitmap>()
    private var shownBitmap: Bitmap? = null
    private var load: Job? = null
    private var hostAllowsMotion = true
    private var visibleInTree = false

    private val animatorScale = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = syncVisibility()
    }
    private val powerMode = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = syncVisibility()
    }

    init {
        scaleType = ScaleType.FIT_CENTER
        setImageResource(io.zer0.muse.R.drawable.desktop_pet_xiaoling)
    }

    fun configure(state: DesktopPetState) {
        motions = state.motionOptions
        if (appearance != state.appearance) {
            appearance = state.appearance
            if (appearance.base != null && loadedAppearance == null) setImageDrawable(null)
            player.configure(motions, emptySet())
            if (isAttachedToWindow) loadArt()
        } else {
            applyMotions()
        }
    }

    fun setHostVisible(visible: Boolean) {
        hostAllowsMotion = visible
        syncVisibility()
    }

    fun dragMotion(active: Boolean) = player.setDragging(active)

    fun clickMotion(feedbackIfQuiet: Boolean = false) {
        syncVisibility()
        player.click(feedbackIfQuiet)
    }

    fun greetMotion() {
        syncVisibility()
        player.greet()
    }

    fun previewMotion(motion: PetMotion) {
        syncVisibility()
        player.preview(motion)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        context.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, animatorScale)
        ContextCompat.registerReceiver(
            context, powerMode, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        visibleInTree = isShown
        syncVisibility()
        loadArt()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleInTree = isVisible
        syncVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncVisibility()
    }

    override fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(animatorScale)
        context.unregisterReceiver(powerMode)
        visibleInTree = false
        syncVisibility()
        player.setDragging(false)
        scope.coroutineContext.cancelChildren()
        super.onDetachedFromWindow()
    }

    private fun syncVisibility() {
        player.setVisibility(hostAllowsMotion && visibleInTree && isAttachedToWindow && windowVisibility == View.VISIBLE, !ValueAnimator.areAnimatorsEnabled())
    }

    private fun loadArt() {
        load?.cancel()
        val requested = appearance
        load = scope.launch {
            art = withContext(Dispatchers.IO) { artStore.load(requested) }
            loadedAppearance = requested
            render(PetPresentation())
            applyMotions()
        }
    }

    private fun applyMotions() {
        val available = if (appearance == loadedAppearance) PetMotion.entries.filter { it.pose in art }.toSet() else emptySet()
        player.configure(motions, available)
    }

    private fun render(presentation: PetPresentation) {
        val bitmap = art[presentation.pose] ?: art[PetPose.STAND]
        if (bitmap != null && bitmap !== shownBitmap) {
            setImageBitmap(bitmap)
            shownBitmap = bitmap
        }
        alpha = if (presentation.feedback) 0.75f else 1f
    }
}
