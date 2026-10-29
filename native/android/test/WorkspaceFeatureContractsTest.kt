package dev.omniflow.omniflow

import android.content.Context
import io.flutter.plugin.common.BinaryMessenger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requires the real full Android Host; never run as a fake pure-JVM check. */
class WorkspaceFeatureContractsTest {
    @Test fun noDuplicateNativeFeatureChannelOwnership() {
        val all = WorkspaceFeatureContracts.specs
        assertEquals(5, all.size)
        assertEquals(all.size, all.map { it.moduleId }.toSet().size)
        val channels = all.mapNotNull { it.channelName }
        assertEquals(channels.size, channels.toSet().size)
        assertEquals(setOf("notes", "todo", "actions", "ai", "media"),
            all.map { it.moduleId }.toSet())
        assertEquals(null, WorkspaceFeatureContracts.forModule("unknown"))
        assertNotNull(WorkspaceFeatureContracts.forChannel("dev.omniflow/todos.v1"))
    }

    @Test fun allAllowlistedFeatureBridgesHaveLazyConstructorAndInterface() {
        for (spec in WorkspaceFeatureContracts.specs) {
            val klass = Class.forName(spec.className)
            assertTrue(spec.className,
                WorkspaceFeatureBridge::class.java.isAssignableFrom(klass))
            val type = when {
                spec.genericActivityConstructor -> android.app.Activity::class.java
                spec.activityConstructor -> MainActivity::class.java
                else -> Context::class.java
            }
            assertNotNull(
                klass.getDeclaredConstructor(
                    type,
                    BinaryMessenger::class.java,
                    java.lang.Boolean.TYPE
                )
            )
        }
    }
}
