package io.zer0.muse.desktoppet

import android.app.Application
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class DesktopPetWindowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun slopDistinguishesTapFromDragEvenIfFingerReturns() {
        var clickCount = 0
        val endStates = mutableListOf<Boolean>()
        val moves = mutableListOf<Point>()
        val view = DesktopPetView(context, {}, { x, y -> moves += Point(x, y) }, endStates::add)
        view.setOnClickListener { clickCount++ }
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

        view.touch(MotionEvent.ACTION_DOWN, 0f)
        view.touch(MotionEvent.ACTION_MOVE, slop / 2)
        view.touch(MotionEvent.ACTION_UP, 0f)
        assertEquals(1, clickCount)
        assertEquals(emptyList<Point>(), moves)

        view.touch(MotionEvent.ACTION_DOWN, 0f)
        view.touch(MotionEvent.ACTION_MOVE, slop * 2)
        view.touch(MotionEvent.ACTION_UP, 0f)
        assertEquals(1, clickCount)
        assertEquals(listOf(true), endStates)
        assertEquals(Point((slop * 2).toInt(), 0), moves.first())

        view.touch(MotionEvent.ACTION_DOWN, 0f)
        view.touch(MotionEvent.ACTION_MOVE, slop * 2)
        view.touch(MotionEvent.ACTION_CANCEL, slop * 2)
        assertEquals(listOf(true, false), endStates)
        assertEquals(1, clickCount)
    }

    @Test
    fun placementSnapsToNearestEdgeAndReflowsWithinNewBounds() {
        val initial = PetPlacement()
        val left = PetPlacement.fromPosition(-50, 150, 300, 500, initial)
        assertEquals(Point(0, 150), left.position(300, 500))
        assertEquals(Point(0, 60), left.position(500, 200))
        val right = PetPlacement.fromPosition(250, 701, 300, 500, left)
        assertEquals(Point(300, 500), right.position(300, 500))
        assertEquals(Point(500, 200), right.position(500, 200))
        assertEquals(right, PetPlacement.fromPosition(0, 0, 0, 0, right))
    }

    @Test
    fun largeLabelsKeepTheirTouchTargetsInTheSafeFrameAtAllFourCorners() {
        val frame = Rect(8, 24, 328, 400)
        val sizes = listOf(Size(105, 54), Size(115, 62), Size(100, 76), Size(108, 54))
        for (right in listOf(false, true)) {
            for (bottom in listOf(false, true)) {
                val x = if (right) frame.right - 144 else frame.left
                val y = if (bottom) frame.bottom - 144 else frame.top
                val pet = Rect(x, y, x + 144, y + 144)
                val side = petShortcutSide(frame, pet, right, gap = 4)
                val slots = petShortcutArc(side, pet.centerY(), right, sizes, gap = 4, maxSweep = 24)
                assertEquals(sizes, slots.map { Size(it.width(), it.height()) })
                assertTrue(slots.all { side.contains(it) && frame.contains(it) && !Rect.intersects(pet, it) })
                assertTrue(slots.zipWithNext().all { (first, second) -> first.bottom < second.top })
                assertTrue(if (right) slots[1].right < slots.first().right else slots[1].left > slots.first().left)
                assertEquals(if (bottom) frame.bottom else frame.top, if (bottom) slots.last().bottom else slots.first().top)
            }
        }
    }

    @Test
    fun aSingleShortcutOpensAtTheCenterOfTheArc() {
        val side = Rect(0, 20, 200, 600)
        val slot = petShortcutArc(side, 320, false, listOf(Size(60, 48)), gap = 4, maxSweep = 24).single()
        assertEquals(Rect(24, 296, 84, 344), slot)
    }

    @Test
    fun tapOnlyOpensTheWindowAndOnlySelectingAnActionDispatchesIt() {
        val windows = mutableListOf<View>()
        val system = context.getSystemService(WindowManager::class.java)
        val manager = object : WindowManager by system {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                windows.add(view)
            }
            override fun removeViewImmediate(view: View) {
                windows.remove(view)
            }
        }
        val launched = mutableListOf<PetAction>()
        val window = DesktopPetWindow(context, manager, { launched.add(it) }, {}, { throw it })
        try {
            val state = DesktopPetState()
            window.show(state, context, nextBuiltInAssistantName = "Companion")
            val pet = windows.single()
            pet.performClick()
            val menu = windows.last() as ViewGroup
            assertEquals(2, windows.size)
            assertEquals(context.getString(R.string.desktop_pet_chat, "Companion"), (menu.getChildAt(0) as Button).text)
            assertEquals(emptyList<PetAction>(), launched)

            pet.performClick()
            assertEquals(listOf(pet), windows)
            assertEquals(emptyList<PetAction>(), launched)

            pet.performClick()
            val oldButton = (windows.last() as ViewGroup).getChildAt(0) as Button
            window.show(state, context, nextBuiltInAssistantName = "Renamed companion")
            oldButton.performClick()
            assertEquals(listOf(pet), windows)
            assertEquals(emptyList<PetAction>(), launched)

            pet.performClick()
            val button = (windows.last() as ViewGroup).getChildAt(0) as Button
            assertEquals(context.getString(R.string.desktop_pet_chat, "Renamed companion"), button.text)
            button.performClick()
            button.performClick()
            assertEquals(listOf(PetAction.XIAOLING), launched)
            assertEquals(listOf(pet), windows)
        } finally {
            window.close()
        }
    }

    @Test
    fun changingTheLiveCharacterKeepsTheWindowAndUpdatesItsDescription() {
        val windows = mutableListOf<View>()
        val system = context.getSystemService(WindowManager::class.java)
        val manager = object : WindowManager by system {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                windows.add(view)
            }
            override fun removeViewImmediate(view: View) {
                windows.remove(view)
            }
        }
        val window = DesktopPetWindow(context, manager, {}, {}, { throw it })
        try {
            val state = DesktopPetState(sizeDp = 120, placement = PetPlacement(false, 0.25f))
            window.show(state, context)
            val pet = windows.filterIsInstance<DesktopPetView>().single()
            assertEquals(state.appearance.description(context.resources), pet.contentDescription)
            val xiaomu = checkNotNull(pet.drawable)

            val other = state.copy(appearance = PetAppearance(BuiltInPet.XIAOLING))
            window.show(other, context)
            assertEquals(pet, windows.single())
            assertEquals(other.appearance.description(context.resources), pet.contentDescription)
            assertNotSame(xiaomu, checkNotNull(pet.drawable))
        } finally {
            window.close()
        }
    }

    private fun DesktopPetView.touch(action: Int, x: Float) {
        val event = MotionEvent.obtain(1, 2, action, x, 0f, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}
