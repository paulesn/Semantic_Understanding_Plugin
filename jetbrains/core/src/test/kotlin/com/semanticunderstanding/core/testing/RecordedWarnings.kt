package com.semanticunderstanding.core.testing

import com.intellij.notification.Notification
import com.intellij.notification.NotificationDisplayType
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.Notifications
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.testFramework.replaceService

/** Returns a list that every notification shown in [project] is added to until [parent] is disposed. */
fun recordWarnings(project: Project, parent: Disposable): MutableList<String> {
    val warnings = mutableListOf<String>()
    ApplicationManager.getApplication().replaceService(NotificationGroupManager::class.java, FakeNotificationGroups, parent)
    project.messageBus.connect(parent).subscribe(Notifications.TOPIC, object : Notifications {
        override fun notify(notification: Notification) {
            warnings += notification.content
        }
    })
    return warnings
}

/** Stands in for the group declared in `plugin.xml`, which is not part of this module. */
private object FakeNotificationGroups : NotificationGroupManager {
    private val group = NotificationGroup("test", NotificationDisplayType.BALLOON)
    override fun getNotificationGroup(groupId: String): NotificationGroup = group
    override fun isGroupRegistered(groupId: String): Boolean = true
    override fun getRegisteredNotificationGroups(): Collection<NotificationGroup> = listOf(group)
    override fun isRegisteredNotificationId(notificationId: String): Boolean = true
}
