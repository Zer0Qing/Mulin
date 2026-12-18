package io.zer0.muse.desktoppet

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.view.ViewCompat
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlin.math.roundToInt

internal class DesktopPetWindow(
    private val context: Context,
    private val manager: WindowManager,
    private val onShortcut: (PetAction) -> Unit,
    private val onPlacement: (PetPlacement) -> Unit,
    private val onFailure: (RuntimeException) -> Unit,
) {
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        title = "DesktopPet"
    }

    private var view: DesktopPetView? = null
    private var frame = Rect()
    private var placement = PetPlacement()
    private var dragOrigin = Point()
    private var shortcuts = emptyList<PetAction>()
    private var shortcutMenu: PetShortcutMenu? = null
    private var strings = context
    private var menuConfiguration = Configuration(context.resources.configuration)
    private var fontScale = "medium"
    private var builtInAssistantName: String? = null

    fun show(
        state: DesktopPetState,
        languageContext: Context,
        nextFontScale: String = "medium",
        nextBuiltInAssistantName: String? = null,
    ) {
        val nextShortcuts = PetAction.entries.filter { it in state.shortcuts }
        val configurationChanged = menuConfiguration != languageContext.resources.configuration
        if (shortcuts != nextShortcuts || fontScale != nextFontScale ||
            configurationChanged || builtInAssistantName != nextBuiltInAssistantName
        ) {
            closeShortcuts()
        }
        shortcuts = nextShortcuts
        strings = languageContext
        menuConfiguration = Configuration(languageContext.resources.configuration)
        fontScale = nextFontScale
        builtInAssistantName = nextBuiltInAssistantName
        val existing = view
        val nextFrame = usableBounds()
        val nextSize = (state.sizeDp * context.resources.displayMetrics.density).roundToInt()
            .coerceAtMost(minOf(nextFrame.width(), nextFrame.height())).coerceAtLeast(1)
        val layoutChanged = frame != nextFrame || params.width != nextSize || placement != state.placement
        frame = nextFrame
        placement = state.placement
        if (layoutChanged) {
            closeShortcuts()
            existing?.resetGesture()
            params.width = nextSize
            params.height = nextSize
            applyPlacement()
        }
        if (existing == null) {
            val pet = createView()
            pet.configure(state)
            updateAccessibility(pet, languageContext, state.appearance, configurationChanged)
            manager.addView(pet, params)
            view = pet
        } else {
            existing.configure(state)
            updateAccessibility(existing, languageContext, state.appearance, configurationChanged)
            if (layoutChanged) manager.updateViewLayout(existing, params)
        }
    }

    fun close() {
        closeShortcuts()
        val pet = view ?: return
        view = null
        pet.setHostVisible(false)
        try {
            manager.removeViewImmediate(pet)
        } catch (exception: IllegalArgumentException) {
            Logger.w("DesktopPet", "The window was already detached", exception)
        }
    }

    private fun createView(): DesktopPetView = DesktopPetView(
        context = context,
        onGrab = { dragOrigin = Point(params.x, params.y) },
        onMove = { dx, dy ->
            closeShortcuts()
            params.x = (dragOrigin.x + dx).coerceIn(frame.left, frame.left + horizontalTravel)
            params.y = (dragOrigin.y + dy).coerceIn(frame.top, frame.top + verticalTravel)
            updateGestureLayout()
        },
        onRelease = { commit ->
            if (commit) {
                placement = PetPlacement.fromPosition(
                    params.x - frame.left, params.y - frame.top, horizontalTravel, verticalTravel, placement,
                )
                onPlacement(placement)
            }
            applyPlacement()
            updateGestureLayout()
        },
    ).apply {
        setOnClickListener {
            clickMotion(feedbackIfQuiet = true)
            if (shortcutMenu != null) closeShortcuts() else if (shortcuts.isNotEmpty()) openShortcuts()
        }
    }

    private fun openShortcuts() {
        val buttonFrame = Rect(params.x, params.y, params.x + params.width, params.y + params.height)
        val menu = PetShortcutMenu(context, manager, ::closeShortcuts, ::onShortcutOutsideTouch) { action ->
            closeShortcuts()
            if (action == PetAction.GREET) view?.greetMotion() else onShortcut(action)
        }
        try {
            menu.show(frame, buttonFrame, placement.right, shortcuts, strings, fontScale, builtInAssistantName)
            shortcutMenu = menu
        } catch (exception: RuntimeException) {
            menu.close()
            Logger.w("DesktopPet", "Could not display shortcuts", exception)
        }
    }

    private fun onShortcutOutsideTouch(event: MotionEvent) {
        val pet = view ?: return
        val location = IntArray(2).also(pet::getLocationOnScreen)
        val petBounds = Rect(location[0], location[1], location[0] + pet.width, location[1] + pet.height)
        // The pet handles its own tap or drag when both windows receive the same gesture.
        val coordinatesAvailable = event.rawX != 0f || event.rawY != 0f
        if (!coordinatesAvailable || !petBounds.contains(event.rawX.toInt(), event.rawY.toInt())) closeShortcuts()
    }

    private fun closeShortcuts() {
        val menu = shortcutMenu
        shortcutMenu = null
        menu?.close()
    }

    private fun updateGestureLayout() {
        val pet = view ?: return
        try {
            manager.updateViewLayout(pet, params)
        } catch (exception: RuntimeException) {
            onFailure(exception)
        }
    }

    private fun updateAccessibility(
        pet: DesktopPetView,
        languageContext: Context,
        appearance: PetAppearance,
        configurationChanged: Boolean,
    ) {
        val petName = appearance.description(languageContext.resources)
        if (!configurationChanged && pet.contentDescription == petName) return
        pet.contentDescription = petName
        pet.edgeActions.forEach { ViewCompat.removeAccessibilityAction(pet, it) }
        pet.edgeActions = listOf(false, true).map { right ->
            val label = languageContext.getString(if (right) R.string.desktop_pet_move_right else R.string.desktop_pet_move_left)
            ViewCompat.addAccessibilityAction(pet, label) { _, _ ->
                onPlacement(placement.copy(right = right))
                true
            }
        }
    }

    private val horizontalTravel: Int get() = (frame.width() - params.width).coerceAtLeast(0)
    private val verticalTravel: Int get() = (frame.height() - params.height).coerceAtLeast(0)

    private fun applyPlacement() {
        val point = placement.position(horizontalTravel, verticalTravel)
        params.x = frame.left + point.x
        params.y = frame.top + point.y
    }

    private fun usableBounds(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = manager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return Rect(metrics.bounds).apply { inset(insets.left, insets.top, insets.right, insets.bottom) }
        }
        // The legacy overlay is placed inside the display frame after system bars have been laid out.
        @Suppress("DEPRECATION")
        val size = Point().also { manager.defaultDisplay.getSize(it) }
        return Rect(0, 0, size.x, size.y)
    }
}

internal class DesktopPetView(
    context: Context,
    private val onGrab: () -> Unit,
    private val onMove: (Int, Int) -> Unit,
    private val onRelease: (Boolean) -> Unit,
) : PetSpriteView(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var dragging = false
    var edgeActions = emptyList<Int>()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        filterTouchesWhenObscured = true
    }

    fun resetGesture() {
        tracking = false
        dragging = false
        dragMotion(false)
        isPressed = false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                tracking = true
                dragging = false
                isPressed = true
                onGrab()
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> if (tracking) {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!dragging && dx * dx + dy * dy > slop * slop) {
                    dragging = true
                    dragMotion(true)
                }
                if (dragging) onMove(dx.roundToInt(), dy.roundToInt())
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val moved = dragging
                    resetGesture()
                    if (moved) onRelease(true) else performClick()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                val moved = dragging
                resetGesture()
                if (moved) onRelease(false)
            }
        }
        return true
    }
}
