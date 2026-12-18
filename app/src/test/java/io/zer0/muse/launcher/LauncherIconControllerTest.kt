package io.zer0.muse.launcher

import io.zer0.muse.launcher.LauncherIcon.ForestEar
import io.zer0.muse.launcher.LauncherIcon.MorningDew
import io.zer0.muse.launcher.LauncherIcon.OriginalLeaf
import io.zer0.muse.launcher.LauncherIcon.XiaomuPortrait
import io.zer0.muse.launcher.LauncherIcon.XiaomuSilhouette
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherIconControllerTest {
    @Test
    fun `reads the system selection and avoids redundant writes`() {
        val system = FakeComponents(XiaomuSilhouette)
        val controller = LauncherIconController(system) { error -> throw error }

        assertEquals(LauncherIconSelection(XiaomuSilhouette), controller.restore())
        assertEquals(LauncherIconSelection(XiaomuSilhouette), controller.select(XiaomuSilhouette))
        assertEquals(emptyList<LauncherIcon>(), system.writes)
    }

    @Test
    fun `switches between all icons and keeps the system choice after restart`() {
        val system = FakeComponents(MorningDew)
        val controller = LauncherIconController(system) { error -> throw error }

        for (icon in listOf(ForestEar, XiaomuSilhouette, XiaomuPortrait, OriginalLeaf, MorningDew)) {
            assertEquals(LauncherIconSelection(icon), controller.select(icon))
            assertEquals(setOf(icon), system.enabledIcons())
            assertEquals(LauncherIconSelection(icon), LauncherIconController(system) { error -> throw error }.restore())
        }
    }

    @Test
    fun `restores the default from zero launchers and repeated recovery is a no-op`() {
        val system = FakeComponents()
        val controller = LauncherIconController(system) { error -> throw error }

        assertEquals(LauncherIconSelection(OriginalLeaf), controller.restore())
        assertEquals(LauncherIconSelection(OriginalLeaf), controller.restore())
        assertEquals(listOf(OriginalLeaf), system.writes)
    }

    @Test
    fun `keeps the selected alias when an upgrade introduces the original leaf`() {
        val system = FakeComponents(ForestEar, OriginalLeaf)
        val controller = LauncherIconController(system) { error -> throw error }

        assertEquals(LauncherIconSelection(ForestEar), controller.restore())
        assertEquals(setOf(ForestEar), system.enabledIcons())
    }

    @Test
    fun `repairs an interrupted legacy switch with two enabled launchers`() {
        val system = FakeComponents(XiaomuPortrait, ForestEar)
        val controller = LauncherIconController(system) { error -> throw error }

        assertEquals(LauncherIconSelection(ForestEar), controller.restore())
        assertEquals(LauncherIconSelection(ForestEar), controller.restore())
        assertEquals(setOf(ForestEar), system.enabledIcons())
        assertEquals(listOf(ForestEar), system.writes)
    }

    @Test
    fun `restores the prior icon after a partial legacy update`() {
        val system = FakeComponents(ForestEar)
        val errors = mutableListOf<RuntimeException>()
        val controller = LauncherIconController(system, errors::add)
        system.writeEffects.add {
            system.enabled = system.enabled + XiaomuPortrait
            throw IllegalStateException("Legacy disable failed")
        }

        assertEquals(LauncherIconSelection(ForestEar, failed = true), controller.select(XiaomuPortrait))
        assertEquals(setOf(ForestEar), system.enabledIcons())
        assertEquals(listOf(XiaomuPortrait, ForestEar), system.writes)
        assertEquals(1, errors.size)
    }

    @Test
    fun `rejects an apparently successful write that did not change the system`() {
        val system = FakeComponents(MorningDew)
        val errors = mutableListOf<RuntimeException>()
        val controller = LauncherIconController(system, errors::add)
        system.writeEffects.add {}

        assertEquals(LauncherIconSelection(MorningDew, failed = true), controller.select(XiaomuPortrait))
        assertEquals(setOf(MorningDew), system.enabledIcons())
        assertEquals(listOf(XiaomuPortrait), system.writes)
        assertEquals(1, errors.size)
    }

    @Test
    fun `reports the actual active icon when a rollback fails`() {
        val system = FakeComponents(ForestEar)
        val errors = mutableListOf<RuntimeException>()
        val controller = LauncherIconController(system, errors::add)
        system.writeEffects.add {
            system.enabled = setOf(XiaomuSilhouette)
            throw IllegalStateException("Switch was interrupted")
        }
        system.writeEffects.add { throw IllegalStateException("Rollback was rejected") }

        assertEquals(LauncherIconSelection(XiaomuSilhouette, failed = true), controller.select(XiaomuPortrait))
        assertEquals(LauncherIconSelection(XiaomuSilhouette), controller.restore())
        assertEquals(2, errors.size)
    }

    @Test
    fun `leaves the selection empty after a failed rollback and permits recovery`() {
        val system = FakeComponents(ForestEar)
        val errors = mutableListOf<RuntimeException>()
        val controller = LauncherIconController(system, errors::add)
        system.writeEffects.add {
            system.enabled = system.enabled + XiaomuPortrait
            throw IllegalStateException("Legacy disable failed")
        }
        system.writeEffects.add { throw IllegalStateException("Rollback was rejected") }

        assertEquals(LauncherIconSelection(icon = null, failed = true), controller.select(XiaomuPortrait))
        assertEquals(LauncherIconSelection(ForestEar), controller.restore())
        assertEquals(setOf(ForestEar), system.enabledIcons())
    }

    @Test
    fun `does not invent a selection when the system read fails`() {
        val system = FakeComponents(MorningDew)
        val errors = mutableListOf<RuntimeException>()
        val controller = LauncherIconController(system, errors::add)
        system.readError = IllegalStateException("Launcher query failed")

        assertEquals(LauncherIconSelection(icon = null, failed = true), controller.restore())
        assertEquals(emptyList<LauncherIcon>(), system.writes)
        assertEquals(1, errors.size)
    }

    private class FakeComponents(vararg icons: LauncherIcon) : LauncherIconComponents {
        var enabled = icons.toSet()
        var readError: RuntimeException? = null
        val writes = mutableListOf<LauncherIcon>()
        val writeEffects = ArrayDeque<() -> Unit>()

        override fun enabledIcons(): Set<LauncherIcon> {
            readError?.let { throw it }
            return enabled
        }

        override fun activate(target: LauncherIcon, enabled: Set<LauncherIcon>) {
            writes.add(target)
            val effect = writeEffects.removeFirstOrNull()
            if (effect == null) {
                this.enabled = setOf(target)
            } else {
                effect()
            }
        }
    }
}
