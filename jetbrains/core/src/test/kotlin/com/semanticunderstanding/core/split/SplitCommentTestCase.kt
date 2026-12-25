package com.semanticunderstanding.core.split

import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.notification.Notification
import com.intellij.notification.NotificationDisplayType
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import com.semanticunderstanding.core.editor.FakeLanguageTestCase
import java.awt.event.FocusEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent

/** Uses the split view like a user: through the mouse, the keyboard, and the main editor. */
abstract class SplitCommentTestCase : FakeLanguageTestCase() {

    protected val warnings = mutableListOf<Notification>()

    /** Texts of the hints shown in the editor. */
    protected val hints = mutableListOf<String>()

    protected val editor: Editor get() = myFixture.editor
    protected val document: Document get() = editor.document
    protected val text: String get() = document.text

    override fun setUp() {
        super.setUp()
        ApplicationManager.getApplication()
            .replaceService(NotificationGroupManager::class.java, FakeNotificationGroups, testRootDisposable)
        // The platform does not show information hints in tests
        val hintManager = object : HintManagerImpl() {
            override fun showInformationHint(editor: Editor, text: String) {
                hints += text
            }
        }
        ApplicationManager.getApplication().replaceService(HintManager::class.java, hintManager, testRootDisposable)
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                warnings += notification
            }
        })
    }

    override fun tearDown() {
        try {
            SplitCommentController.disable(editor, persist = false)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** Opens a file with [lines] next to the comment pane. */
    protected fun openWithPane(vararg lines: String) {
        openWithController(lines.joinToString("\n"))
        SplitCommentController.enable(editor, persist = false)
    }

    protected fun assertLines(vararg lines: String) = assertEquals(lines.joinToString("\n"), text)

    protected fun assertWarnings(vararg messages: String) = assertEquals(messages.toList(), warnings.map { it.content })

    /** Changes the document like another tool would, without moving the focus. */
    protected fun change(change: (Document) -> Unit) = WriteCommandAction.runWriteCommandAction(project) { change(document) }

    /** Waits until the pane and the folds have caught up with the last edit. */
    protected fun waitForRefresh() {
        val end = System.currentTimeMillis() + 300
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    /** The text of [line] as displayed, i.e. with placeholders in place of collapsed text. */
    protected fun displayed(line: Int): String {
        val end = document.getLineEndOffset(line)
        var offset = document.getLineStartOffset(line)
        return buildString {
            while (offset < end) {
                val fold = editor.foldingModel.getCollapsedRegionAtOffset(offset)
                append(fold?.placeholderText ?: document.charsSequence[offset])
                offset = fold?.endOffset ?: (offset + 1)
            }
        }
    }

    protected fun commentFold(line: Int): FoldRegion = editor.foldingModel.allFoldRegions.single {
        it.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) == true && document.getLineNumber(it.startOffset) == line
    }

    protected fun unfoldComment(line: Int) =
        editor.foldingModel.runBatchFoldingOperation { commentFold(line).isExpanded = true }

    protected val canvas: SplitCommentCanvas
        get() = checkNotNull(UIUtil.findComponentOfType(editor.component, SplitCommentCanvas::class.java))

    /** The text field in the pane, if a comment is being edited. */
    protected val field: JBTextField? get() = UIUtil.findComponentOfType(canvas, JBTextField::class.java)

    protected fun clickInPane(line: Int, count: Int = 1) {
        val y = editor.logicalPositionToXY(LogicalPosition(line, 0)).y + editor.lineHeight / 2
        val event = MouseEvent(canvas, MouseEvent.MOUSE_CLICKED, 0L, 0, 20, y, count, false)
        canvas.mouseListeners.forEach { it.mouseClicked(event) }
    }

    /** Clicks the comment on [line] in the pane and replaces it in the text field, which stays open. */
    protected fun startEditing(line: Int, newText: String): JBTextField {
        clickInPane(line)
        return checkNotNull(field) { "No text field was opened" }.apply { text = newText }
    }

    /** Double-clicks next to [line], which has no comment, and types one into the text field. */
    protected fun startAdding(line: Int, newText: String): JBTextField {
        clickInPane(line, count = 2)
        return checkNotNull(field) { "No text field was opened" }.apply { text = newText }
    }

    protected fun JBTextField.press(keyCode: Int) {
        val event = KeyEvent(this, KeyEvent.KEY_PRESSED, 0L, 0, keyCode, KeyEvent.CHAR_UNDEFINED)
        keyListeners.forEach { it.keyPressed(event) }
    }

    protected fun JBTextField.gainFocus() {
        val event = FocusEvent(this, FocusEvent.FOCUS_GAINED)
        focusListeners.forEach { it.focusGained(event) }
    }

    protected fun JBTextField.loseFocus(isTemporary: Boolean = false) {
        val event = FocusEvent(this, FocusEvent.FOCUS_LOST, isTemporary)
        focusListeners.forEach { it.focusLost(event) }
    }

    /** Stands in for the group declared in `plugin.xml`, which is not part of this module. */
    private object FakeNotificationGroups : NotificationGroupManager {
        private val group = NotificationGroup("test", NotificationDisplayType.BALLOON)
        override fun getNotificationGroup(groupId: String): NotificationGroup = group
        override fun isGroupRegistered(groupId: String): Boolean = true
        override fun getRegisteredNotificationGroups(): Collection<NotificationGroup> = listOf(group)
        override fun isRegisteredNotificationId(notificationId: String): Boolean = true
    }
}
