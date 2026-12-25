package com.semanticunderstanding.testing

import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.ide.PasteProvider
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.actionSystem.EditorActionHandlerBean
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.JDOMUtil
import org.jdom.Element
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `plugin.xml` of the composed plugin. It is not loaded in the tests of its modules, which only register what they need.
 */
object PluginDescriptor {

    /** Located by walking up from the module directory. */
    private val root: Element by lazy {
        val file = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .map { it.resolve("src/main/resources/META-INF/plugin.xml") }
            .first { Files.isRegularFile(it) }
        JDOMUtil.load(file)
    }

    /** Ids of all editor actions the plugin registers a handler for. */
    fun handledEditorActions(): List<String> = extensions("editorActionHandler").map { it.getAttributeValue("action") }

    /** Registers the plugin's handlers for editor actions, pasted text, and typed characters until [parent] is disposed. */
    fun registerEditorHandlers(parent: Disposable) {
        val plugin = DefaultPluginDescriptor(PluginId.getId("com.semanticunderstanding"), javaClass.classLoader)
        val actionHandlers = ExtensionPointName<EditorActionHandlerBean>("com.intellij.editorActionHandler").point
        for (extension in extensions("editorActionHandler")) {
            val bean = EditorActionHandlerBean()
            bean.action = extension.getAttributeValue("action")
            bean.implementationClass = extension.getAttributeValue("implementationClass")
            bean.setPluginDescriptor(plugin)
            actionHandlers.registerExtension(bean, extension.loadingOrder(), parent)
        }
        for (extension in extensions("customPasteProvider")) {
            ExtensionPointName<PasteProvider>("com.intellij.customPasteProvider").point
                .registerExtension(extension.newInstance() as PasteProvider, extension.loadingOrder(), parent)
        }
        for (extension in extensions("typedHandler")) {
            TypedHandlerDelegate.EP_NAME.point
                .registerExtension(extension.newInstance() as TypedHandlerDelegate, extension.loadingOrder(), parent)
        }
    }

    private fun Element.newInstance(): Any =
        Class.forName(getAttributeValue("implementation")).getDeclaredConstructor().apply { isAccessible = true }.newInstance()

    private fun extensions(name: String): List<Element> =
        root.getChildren("extensions").filter { it.getAttributeValue("defaultExtensionNs") == "com.intellij" }.flatMap { it.getChildren(name) }

    private fun Element.loadingOrder(): LoadingOrder = LoadingOrder.readOrder(getAttributeValue("order"))
}
