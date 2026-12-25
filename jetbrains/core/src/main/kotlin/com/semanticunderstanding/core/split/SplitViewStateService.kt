package com.semanticunderstanding.core.split

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.semanticunderstanding.core.freshness.FileRenames
import java.nio.file.Path

/**
 * Project-level persisted state for Split-View Line Comments, storing which files have
 * Split-View enabled and the user's preferred companion pane width across IDE restarts.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "SemanticUnderstandingSplitViewState",
    storages = [Storage("semantic-understanding-split.xml")],
)
class SplitViewStateService : PersistentStateComponent<SplitViewStateService.State> {

    /**
     * Serializable project state persisted by the IntelliJ Platform.
     */
    data class State(
        var enabledFiles: MutableList<String> = mutableListOf(),
        var paneWidth: Int = DEFAULT_PANE_WIDTH,
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    /**
     * Preferred pixel width of the docked Split-View comment pane.
     */
    var paneWidth: Int
        get() = myState.paneWidth.coerceIn(MIN_PANE_WIDTH, MAX_PANE_WIDTH)
        set(value) {
            myState.paneWidth = value.coerceIn(MIN_PANE_WIDTH, MAX_PANE_WIDTH)
        }

    /**
     * Returns `true` if Split-View was previously enabled for [fileKey].
     */
    fun isEnabledForFile(fileKey: String): Boolean = fileKey in myState.enabledFiles

    /**
     * Records whether Split-View is enabled for [fileKey].
     */
    fun setEnabledForFile(fileKey: String, enabled: Boolean) {
        if (enabled) {
            if (fileKey !in myState.enabledFiles) {
                myState.enabledFiles.add(fileKey)
            }
        } else {
            myState.enabledFiles.remove(fileKey)
        }
    }

    /**
     * Lets the file or directory with the key [from] keep its panes after it was renamed or moved to [to]. What is known
     * about files that were there before does not count.
     */
    fun rename(from: String, to: String) {
        val files = myState.enabledFiles
        val moved = files.filter { FileRenames.isWithin(it, from) }
        files.removeIf { FileRenames.isWithin(it, from) || FileRenames.isWithin(it, to) }
        moved.mapTo(files) { to + it.substring(from.length) }
    }

    companion object {
        const val DEFAULT_PANE_WIDTH = 320
        const val MIN_PANE_WIDTH = 160
        const val MAX_PANE_WIDTH = 900

        /**
         * Returns the project-level [SplitViewStateService] instance.
         */
        fun getInstance(project: Project): SplitViewStateService =
            project.getService(SplitViewStateService::class.java)

        /**
         * Computes a stable project-relative (or absolute fallback) file key for [editor].
         */
        fun resolveFileKey(project: Project, editor: Editor): String? {
            val vFile = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
            val basePath = project.basePath
            return if (basePath != null) {
                try {
                    Path.of(basePath).relativize(Path.of(vFile.path)).toString().replace('\\', '/')
                } catch (_: Exception) {
                    vFile.path
                }
            } else {
                vFile.path
            }
        }
    }
}
