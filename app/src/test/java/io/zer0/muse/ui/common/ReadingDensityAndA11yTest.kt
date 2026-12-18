package io.zer0.muse.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingDensityAndA11yTest {

    @Test
    fun `quiet and classic presets share single show process toggle while keeping safety elements reachable`() {
        val granular = GranularMessageDisplayPreferences(
            showModelName = false,
            showThinkingProcess = true,
            showToolProgress = true,
            showTokenUsage = true,
        )

        val quiet = resolveReadingDensity(ReadingDensityPreset.fromShowProcess(false), granular)
        assertEquals(ReadingDensityPreset.QUIET, quiet.preset)
        assertFalse(quiet.showProcessDetails)
        assertFalse(quiet.showThinkingSteps)
        assertFalse(quiet.showRoutineToolSteps)
        assertFalse(quiet.showModelName)
        assertFalse(quiet.showTokenUsage)
        assertTrue(quiet.showFinalBody)
        assertTrue(quiet.showErrors)
        assertTrue(quiet.showApprovals)
        assertTrue(quiet.showCitations)

        val classic = resolveReadingDensity(ReadingDensityPreset.fromShowProcess(true), granular)
        assertEquals(ReadingDensityPreset.CLASSIC, classic.preset)
        assertTrue(classic.showProcessDetails)
        assertTrue(classic.showThinkingSteps)
        assertTrue(classic.showRoutineToolSteps)
        assertFalse(classic.showModelName)
        assertTrue(classic.showTokenUsage)
        assertTrue(classic.showFinalBody)
        assertTrue(classic.showErrors)
        assertTrue(classic.showApprovals)
        assertTrue(classic.showCitations)

        val (toggledPreset, preservedGranular) = toggleShowProcessPreference(
            currentShowProcess = true,
            granular = granular,
        )
        assertEquals(ReadingDensityPreset.QUIET, toggledPreset)
        assertEquals(granular, preservedGranular)
    }

    @Test
    fun `reduced motion disables loops enables solid fallback and keeps live status announcements`() {
        val reduced = resolveReducedMotionPolicy(systemAnimatorScale = 0f)
        assertTrue(reduced.reducedMotionEnabled)
        assertFalse(reduced.allowLoopingAnimations)
        assertTrue(reduced.useSolidSurfaceFallback)
        assertEquals(0, reduced.transitionDurationMs)
        assertTrue(reduced.keepLiveStatusAnnouncements)

        val normal = resolveReducedMotionPolicy(systemAnimatorScale = 1.0f, baseTransitionDurationMs = 200)
        assertFalse(normal.reducedMotionEnabled)
        assertTrue(normal.allowLoopingAnimations)
        assertFalse(normal.useSolidSurfaceFallback)
        assertEquals(200, normal.transitionDurationMs)
        assertTrue(normal.keepLiveStatusAnnouncements)
    }

    @Test
    fun `accessible status formatter pairs subject and status and modal stack restores focus anchor`() {
        assertEquals("附件 report.pdf：已就绪", formatAccessibleStatus("附件 report.pdf", "已就绪"))
        assertEquals("发送失败", formatAccessibleStatus("  ", "发送失败"))
        assertEquals("", formatAccessibleStatus("", " "))

        val errorAnnouncement = buildAccessibleStatusAnnouncement(
            subject = "工具调用",
            status = "等待批准",
            isErrorOrApproval = true,
        )
        assertEquals("工具调用：等待批准", errorAnnouncement.message)
        assertEquals(LiveRegionUrgency.ASSERTIVE, errorAnnouncement.urgency)

        val stack = ModalFocusAnchorStack()
        assertTrue(stack.isBackgroundFocusable())
        val composerAnchor = FocusAnchorKey(scopeId = "chat", elementId = "composer_input")
        val settingsAnchor = FocusAnchorKey(scopeId = "settings", elementId = "appearance_row")

        stack.pushAnchor("settings_sheet", composerAnchor)
        assertFalse(stack.isBackgroundFocusable())
        assertEquals("settings_sheet", stack.activeModalId())

        stack.pushAnchor("confirm_dialog", settingsAnchor)
        assertEquals("confirm_dialog", stack.activeModalId())

        assertEquals(settingsAnchor, stack.dismissAndRestore("confirm_dialog"))
        assertFalse(stack.isBackgroundFocusable())

        assertEquals(composerAnchor, stack.dismissAndRestore("settings_sheet"))
        assertTrue(stack.isBackgroundFocusable())
        assertNull(stack.dismissAndRestore("settings_sheet"))
    }

    @Test
    fun `responsive reading layout caps tablet width adapts 320dp margins and isolates reader font scale`() {
        val compact320 = computeResponsiveReadingLayout(viewportWidthDp = 320, systemFontScale = 1.0f)
        assertEquals(ReadingViewportTier.COMPACT, compact320.viewportTier)
        assertEquals(12, compact320.horizontalMarginDp)
        assertEquals(296, compact320.effectiveContentWidthDp)
        assertFalse(compact320.allowDualPane)
        assertTrue(compact320.enableHorizontalTableScroll)

        val tabletMedium = computeResponsiveReadingLayout(viewportWidthDp = 720, systemFontScale = 1.0f)
        assertEquals(ReadingViewportTier.MEDIUM, tabletMedium.viewportTier)
        assertEquals(680, tabletMedium.maxReadingWidthDp)
        assertEquals(672, tabletMedium.effectiveContentWidthDp)
        assertFalse(tabletMedium.enableHorizontalTableScroll)

        val tabletLargeFont = computeResponsiveReadingLayout(viewportWidthDp = 1200, systemFontScale = 2.4f)
        assertEquals(ReadingViewportTier.EXPANDED, tabletLargeFont.viewportTier)
        assertEquals(760, tabletLargeFont.maxReadingWidthDp)
        assertEquals(760, tabletLargeFont.effectiveContentWidthDp)
        assertTrue(tabletLargeFont.allowDualPane)
        assertTrue(tabletLargeFont.enableHorizontalTableScroll)

        val initialFonts = IndependentFontScaleState(chatFontScale = 1.0f, readerFontScale = 1.0f)
        val updatedReader = initialFonts.withReaderFontScale(1.8f)
        assertEquals(1.0f, updatedReader.chatFontScale, 0.001f)
        assertEquals(1.8f, updatedReader.readerFontScale, 0.001f)
        assertEquals(2.4f, updatedReader.effectiveScale(systemFontScale = 2.4f, inDocumentReader = false), 0.001f)
        assertEquals(4.32f, updatedReader.effectiveScale(systemFontScale = 2.4f, inDocumentReader = true), 0.001f)
    }

    @Test
    fun `explicit menu actions guarantee non gesture parity for copy continue and cancel`() {
        val capabilities = MessageActionCapabilities(
            hasCopyableText = true,
            canContinue = true,
            canCancel = true,
        )
        val menuItems = buildExplicitMessageMenuActions(capabilities)
        assertTrue(verifyExplicitActionParity(capabilities, menuItems))
        assertTrue(menuItems.none(ExplicitMenuActionItem::requiresGesture))

        val gestureOnlyCopy = menuItems.map { item ->
            if (item.action == MessageExplicitAction.COPY) item.copy(requiresGesture = true) else item
        }
        assertFalse(verifyExplicitActionParity(capabilities, gestureOnlyCopy))

        val missingCancel = menuItems.filterNot { it.action == MessageExplicitAction.CANCEL }
        assertFalse(verifyExplicitActionParity(capabilities, missingCancel))
    }
}
