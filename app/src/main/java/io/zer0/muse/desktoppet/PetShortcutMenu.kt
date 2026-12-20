package io.zer0.muse.desktoppet

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.ui.graphics.toArgb
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.theme.DarkDivider
import io.zer0.muse.ui.theme.DarkInk
import io.zer0.muse.ui.theme.DarkSurface
import io.zer0.muse.ui.theme.DarkSurfaceHigh
import io.zer0.muse.ui.theme.Divider
import io.zer0.muse.ui.theme.Ink
import io.zer0.muse.ui.theme.LightSurface
import io.zer0.muse.ui.theme.LightSurfaceSoft
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import io.zer0.muse.ui.theme.scaled
import kotlin.math.roundToInt
import io.zer0.muse.data.primaryLocale

internal class PetShortcutMenu(
    private val context: Context,
    private val manager: WindowManager,
    private val dismiss: () -> Unit,
    private val onOutsideTouch: (MotionEvent) -> Unit,
    private val onSelect: (PetAction) -> Unit,
) {
    private var view: View? = null

    fun show(
        frame: Rect,
        pet: Rect,
        rightEdge: Boolean,
        actions: List<PetAction>,
        strings: Context,
        fontScale: String,
        builtInAssistantName: String?,
    ) {
        val density = context.resources.displayMetrics.density
        fun px(value: Float) = (value * density).roundToInt()
        val gap = px(MuseSpacing.xs.value)
        val touchTarget = px(MusePaddings.touchTarget.value)
        val maxSweep = px(MuseSpacing.xl.value)
        val side = petShortcutSide(frame, pet, rightEdge, gap)
        val fallback = petShortcutFallback(frame, pet, side, touchTarget, gap)
        val availableWidth = fallback.width().coerceAtLeast(1)
        val maxWidth = minOf(touchTarget * 3, maxOf(availableWidth - maxSweep, touchTarget), availableWidth)

        val configuration = strings.resources.configuration
        val dark = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val surface = (if (dark) DarkSurface else LightSurface).toArgb()
        val ink = (if (dark) DarkInk else Ink).toArgb()
        val border = (if (dark) DarkDivider else Divider).toArgb()
        val feedback = (if (dark) DarkSurfaceHigh else LightSurfaceSoft).toArgb()
        val labelSize = MuseTypography.scaled(fontScale).labelSmall.fontSize.value

        val buttons = actions.map { action ->
            Button(context).apply {
                text = action.label(strings, builtInAssistantName)
                textLocale = configuration.primaryLocale()
                textDirection = View.TEXT_DIRECTION_LOCALE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, labelSize)
                setTextColor(ink)
                isAllCaps = false
                gravity = Gravity.CENTER
                minWidth = touchTarget
                minimumWidth = touchTarget
                minHeight = touchTarget
                minimumHeight = touchTarget
                stateListAnimator = null
                backgroundTintList = null
                val face = GradientDrawable().apply {
                    setColor(surface)
                    setStroke(px(MuseBorderWidth.hairline.value).coerceAtLeast(1), border)
                    cornerRadius = touchTarget / 2f
                }
                background = InsetDrawable(RippleDrawable(ColorStateList.valueOf(feedback), face, null), 0, gap, 0, gap)
                setPadding(px(MuseSpacing.sm.value), gap, px(MuseSpacing.sm.value), gap)
                filterTouchesWhenObscured = true
                setOnClickListener { if (view != null) onSelect(action) }
                measure(
                    View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
            }
        }
        val sizes = buttons.map { Size(it.measuredWidth, it.measuredHeight) }
        val slots = petShortcutArc(side, pet.centerY(), rightEdge, sizes, gap, maxSweep)
        val root = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    onOutsideTouch(event)
                    return true
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { dismiss() }
        }
        val bounds = if (slots.isEmpty()) {
            addScrollableButtons(root, buttons, sizes, fallback, pet, rightEdge)
        } else {
            Rect().apply {
                slots.forEach { union(it) }
                buttons.zip(slots).forEach { (button, slot) ->
                    root.addView(
                        button,
                        FrameLayout.LayoutParams(slot.width(), slot.height(), Gravity.TOP or Gravity.LEFT).apply {
                            leftMargin = slot.left - left
                            topMargin = slot.top - top
                        },
                    )
                }
            }
        }

        val params = WindowManager.LayoutParams(
            bounds.width(),
            bounds.height(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = bounds.left
            y = bounds.top
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            title = "DesktopPetShortcuts"
        }
        manager.addView(root, params)
        view = root
        if (ValueAnimator.areAnimatorsEnabled()) {
            root.alpha = 0f
            root.animate().alpha(1f).setDuration(MuseAnimation.FAST_MS.toLong()).start()
        }
    }

    private fun addScrollableButtons(
        root: FrameLayout,
        buttons: List<Button>,
        sizes: List<Size>,
        area: Rect,
        pet: Rect,
        rightEdge: Boolean,
    ): Rect {
        val width = sizes.maxOf { it.width }
        val height = sizes.sumOf { it.height }.coerceAtMost(area.height())
        val left = if (rightEdge) area.right - width else area.left
        val top = (pet.centerY() - height / 2).coerceIn(area.top, area.bottom - height)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            buttons.forEach { addView(it, LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        }
        root.addView(ScrollView(context).apply { addView(column) })
        return Rect(left, top, left + width, top + height)
    }

    fun close() {
        val old = view ?: return
        view = null
        old.animate().cancel()
        try {
            manager.removeViewImmediate(old)
        } catch (error: IllegalArgumentException) {
            Logger.w("DesktopPet", "The shortcut window was already detached", error)
        }
    }
}
