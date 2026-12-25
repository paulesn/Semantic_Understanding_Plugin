package com.semanticunderstanding.core

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service

/**
 * Parent disposable of everything the plugin registers for one project: disposed when the project is closed or the
 * plugin is unloaded.
 */
@Service(Service.Level.PROJECT)
class SemanticUnderstandingService : Disposable {

    override fun dispose() = Unit
}
