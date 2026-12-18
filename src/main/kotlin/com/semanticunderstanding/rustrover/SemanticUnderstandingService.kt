package com.semanticunderstanding.rustrover

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project

/**
 * Project-level service coordinating Semantic Understanding features for a RustRover project.
 *
 * @property project The IntelliJ/RustRover project this service is bound to.
 */
@Service(Service.Level.PROJECT)
class SemanticUnderstandingService(private val project: Project) : Disposable {

    /**
     * Returns the display name of the associated project.
     */
    fun projectName(): String = project.name

    override fun dispose() = Unit
}
