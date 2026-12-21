package com.semanticunderstanding.core.editor

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.freshness.BlockContentHasher
import java.nio.file.Path

/**
 * Project-level persistent store remembering which semantic blocks are collapsed per file
 * across IDE restarts.
 *
 * Blocks are stored using line-number-independent identity keys from [BlockContentHasher]
 * (`relativeFilePath::scopeHint::summaryHash::occurrenceIndex`), so fold state survives
 * external edits, imports, and line shifts between sessions.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "SemanticUnderstandingFoldState",
    storages = [Storage("semantic-understanding-folds.xml")],
)
class FoldStatePersistenceService : PersistentStateComponent<FoldStatePersistenceService.State> {

    /**
     * Serializable project state persisted by the IntelliJ Platform.
     */
    data class State(
        var collapsedKeysByFile: MutableMap<String, MutableList<String>> = mutableMapOf(),
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    /**
     * Returns the set of persisted collapsed block identity keys for [relativeFilePath].
     */
    fun getCollapsedKeys(relativeFilePath: String): Set<String> =
        myState.collapsedKeysByFile[relativeFilePath]?.toSet() ?: emptySet()

    /**
     * Persists [keys] as the collapsed semantic blocks for [relativeFilePath].
     * Removes the file entry when [keys] is empty to keep the state file clean.
     */
    fun setCollapsedKeys(relativeFilePath: String, keys: Set<String>) {
        if (keys.isEmpty()) {
            myState.collapsedKeysByFile.remove(relativeFilePath)
        } else {
            myState.collapsedKeysByFile[relativeFilePath] = keys.toMutableList()
        }
    }

    companion object {
        /**
         * Returns the project-level [FoldStatePersistenceService] instance.
         */
        fun getInstance(project: Project): FoldStatePersistenceService =
            project.getService(FoldStatePersistenceService::class.java)

        /**
         * Resolves a stable project-relative path key for [editor], or `null` if unavailable.
         */
        fun resolveFileKey(project: Project, editor: Editor): String? {
            val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
            return resolveRelativePath(project.basePath, file.path)
        }

        /**
         * Computes a normalized project-relative path (forward slashes), falling back to
         * [absoluteFilePath] when outside [projectBasePath].
         */
        fun resolveRelativePath(projectBasePath: String?, absoluteFilePath: String): String {
            if (projectBasePath == null) return absoluteFilePath
            return runCatching {
                Path.of(projectBasePath).relativize(Path.of(absoluteFilePath)).toString().replace('\\', '/')
            }.getOrDefault(absoluteFilePath)
        }

        /**
         * Pure helper resolving which `(startLine, endLine)` ranges from [blocks] should be
         * collapsed based on [savedKeys].
         */
        fun resolveCollapsedRanges(
            relativeFilePath: String,
            blocks: List<SemanticBlock>,
            savedKeys: Set<String>,
        ): Set<Pair<Int, Int>> {
            if (blocks.isEmpty() || savedKeys.isEmpty()) return emptySet()
            val keys = BlockContentHasher.computeIdentityKeys(relativeFilePath, blocks)
            val result = mutableSetOf<Pair<Int, Int>>()
            blocks.forEachIndexed { idx, block ->
                if (keys[idx].toStorageKey() in savedKeys) {
                    result.add(block.startLine to block.endLine)
                }
            }
            return result
        }

        /**
         * Pure helper computing the storage keys for all blocks in [blocks] whose
         * `(startLine, endLine)` is present in [collapsedRanges].
         */
        fun computeCollapsedKeys(
            relativeFilePath: String,
            blocks: List<SemanticBlock>,
            collapsedRanges: Set<Pair<Int, Int>>,
        ): Set<String> {
            if (blocks.isEmpty() || collapsedRanges.isEmpty()) return emptySet()
            val keys = BlockContentHasher.computeIdentityKeys(relativeFilePath, blocks)
            val result = mutableSetOf<String>()
            blocks.forEachIndexed { idx, block ->
                if ((block.startLine to block.endLine) in collapsedRanges) {
                    result.add(keys[idx].toStorageKey())
                }
            }
            return result
        }
    }
}
