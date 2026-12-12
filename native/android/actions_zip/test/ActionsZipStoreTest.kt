package dev.omniflow.actions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ActionsZipStoreTest {
    private lateinit var context: Context
    private lateinit var store: ActionsZipStore
    private fun draft(name: String) = ActionDraft(
        ActionsZipPolicy.newId(), ActionKind.COPY_TEXT, name,
        mapOf("text" to name)
    )

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("omniflow.actions.zip.v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = ActionsZipStore(context)
    }

    private fun reject(code: String, block: () -> Unit) {
        try { block(); fail("Expected rejection $code") }
        catch (error: ActionRejected) { assertEquals(code, error.code) }
    }

    @Test fun oneShotIdentityPersistsAcrossStoreInstances() {
        val action = draft("copy")
        store.saveDraft(action)
        val runId = ActionsZipPolicy.newId()
        val hash = ActionsZipPolicy.fingerprint(action)
        store.reserve(runId, action, hash)
        reject("ALREADY_CONSUMED") {
            ActionsZipStore(context).reserve(runId, action, hash)
        }
        assertEquals(RunStatus.EXECUTING, store.snapshot().runs.single().status)
    }

    @Test fun oneShotOperationIsAtomicAgainstConcurrentReconcile() {
        val action = draft("A")
        store.saveDraft(action)
        val id = ActionsZipPolicy.newId()
        val entered = java.util.concurrent.CountDownLatch(1)
        val completed = java.util.concurrent.CountDownLatch(1)
        var reconciled = -1
        val worker = Thread {
            entered.countDown()
            reconciled = store.reconcile()
            completed.countDown()
        }
        val result = store.performOnce(id, action, ActionsZipPolicy.fingerprint(action)) {
            worker.start()
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(completed.await(100, java.util.concurrent.TimeUnit.MILLISECONDS))
            assertEquals(RunStatus.EXECUTING, store.snapshot().runs.single().status)
            ActionExecution(RunStatus.CONFIRMED, "CLIPBOARD_WRITE_RETURNED", "locally accepted")
        }
        assertEquals(RunStatus.CONFIRMED, result.status)
        assertTrue(completed.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(0, reconciled)
        assertEquals(RunStatus.CONFIRMED, store.snapshot().runs.single().status)
        reject("ALREADY_CONSUMED") {
            store.performOnce(id, action, ActionsZipPolicy.fingerprint(action)) {
                fail("Duplicate operation must never run")
                ActionExecution(RunStatus.CONFIRMED, "INVALID", "")
            }
        }
    }

    @Test fun interruptedRunIsUnknownAndNeverReplayed() {
        val action = draft("local")
        store.saveDraft(action)
        val id = ActionsZipPolicy.newId()
        store.reserve(id, action, ActionsZipPolicy.fingerprint(action))
        assertEquals(1, ActionsZipStore(context).reconcile())
        val run = store.snapshot().runs.single()
        assertEquals(RunStatus.UNKNOWN, run.status)
        assertEquals("RESERVED_NO_REPLY", run.receipt)
        assertEquals(0, store.reconcile())
        reject("ALREADY_CONSUMED") {
            store.reserve(id, action, ActionsZipPolicy.fingerprint(action))
        }
        reject("ALREADY_SETTLED") {
            store.finish(id, RunStatus.CONFIRMED, "LATE", "must not overwrite")
        }
    }

    @Test fun changedDraftInvalidatesReviewFingerprint() {
        val original = draft("old")
        store.saveDraft(original)
        val older = ActionsZipPolicy.fingerprint(original)
        store.saveDraft(original.copy(label = "new", revision = 2))
        reject("STALE_PLAN") { store.reserve(ActionsZipPolicy.newId(), original, older) }
        assertTrue(store.snapshot().runs.isEmpty())
    }

    @Test fun externalHandoffIsNotProgramCompletion() {
        val action = draft("A")
        store.saveDraft(action)
        val runId = ActionsZipPolicy.newId()
        store.reserve(runId, action, ActionsZipPolicy.fingerprint(action))
        store.finish(runId, RunStatus.LAUNCHED_EXTERNAL,
            "ACTIVITY_START_RETURNED", "目标操作结果待确认")
        assertEquals(RunStatus.LAUNCHED_EXTERNAL, store.snapshot().runs.single().status)
        store.userMarkCompleted(runId)
        val after = store.snapshot().runs.single()
        assertEquals(RunStatus.USER_MARKED_COMPLETED, after.status)
        assertEquals("ACTIVITY_START_RETURNED", after.receipt)
    }

    @Test fun flowRequiresEachStepToBeSettledAndExplicitlyAdvanced() {
        val a = draft("first")
        val b = draft("second")
        store.saveDraft(a); store.saveDraft(b)
        val f = store.saveFlow("two steps", listOf(a.id, b.id))
        val session = store.startFlow(f.id)
        assertEquals(a.id, store.expectedStep(store.snapshot(), session.id).id)
        val id1 = ActionsZipPolicy.newId()
        store.reserve(id1, a, ActionsZipPolicy.fingerprint(a), session.id)
        reject("FLOW_AWAITING_RECEIPT") {
            store.expectedStep(store.snapshot(), session.id)
        }
        reject("FLOW_AWAITING_RECEIPT") { store.advanceFlow(session.id) }
        store.finish(id1, RunStatus.CONFIRMED, "LOCAL_RETURNED", "completed")
        store.advanceFlow(session.id)
        assertEquals(b.id, store.expectedStep(store.snapshot(), session.id).id)
        val id2 = ActionsZipPolicy.newId()
        store.reserve(id2, b, ActionsZipPolicy.fingerprint(b), session.id)
        store.finish(id2, RunStatus.LAUNCHED_EXTERNAL, "ACTIVITY_START_RETURNED", "handoff")
        reject("FLOW_AWAITING_RECEIPT") { store.advanceFlow(session.id) }
        store.userMarkCompleted(id2)
        store.advanceFlow(session.id)
        reject("FLOW_COMPLETE") { store.expectedStep(store.snapshot(), session.id) }
    }

    @Test fun corruptStateDisablesActionsWithoutErasingEvidence() {
        context.getSharedPreferences("omniflow.actions.zip.v1", Context.MODE_PRIVATE)
            .edit().putString("state", "{broken").commit()
        reject("STORE_CORRUPT") { store.snapshot() }
        reject("STORE_CORRUPT") { store.saveDraft(draft("new")) }
        assertEquals("{broken", context.getSharedPreferences(
            "omniflow.actions.zip.v1", Context.MODE_PRIVATE).getString("state", null))
    }

    @Test fun cancelDoesNotCauseSideEffectOrPersistApproval() {
        val action = draft("cancel")
        store.saveDraft(action)
        store.cancel(action)
        assertEquals(RunStatus.CANCELLED, store.snapshot().runs.single().status)
        assertEquals("USER_CANCELLED", store.snapshot().runs.single().receipt)
    }

    @Test fun cannotDeleteAnActiveFlowStep() {
        val a = draft("A"); val b = draft("B")
        store.saveDraft(a); store.saveDraft(b)
        val flow = store.saveFlow("flow", listOf(a.id, b.id))
        store.startFlow(flow.id)
        reject("FLOW_IN_PROGRESS") { store.deleteDraft(a.id) }
        reject("FLOW_IN_PROGRESS") { store.deleteFlow(flow.id) }
        val first = ActionsZipPolicy.newId()
        store.reserve(first, a, ActionsZipPolicy.fingerprint(a),
            store.snapshot().sessions.single().id)
        store.finish(first, RunStatus.CONFIRMED, "LOCAL_RETURNED", "completed")
        store.advanceFlow(store.snapshot().sessions.single().id)
        // Previously completed steps also remain attached to a live flow.
        reject("FLOW_IN_PROGRESS") { store.deleteDraft(a.id) }
    }
}
