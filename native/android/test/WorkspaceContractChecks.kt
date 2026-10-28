package dev.omniflow.omniflow

/** Assertions shared by the Gradle JUnit wrapper and the SDK-free smoke runner. */
internal object WorkspaceContractChecks {
    fun runAll(): List<String> {
        val passed = mutableListOf<String>()
        fun scenario(name: String, body: () -> Unit) {
            try { body() } catch (failure: Throwable) {
                throw AssertionError("Workspace contract: $name", failure)
            }
            passed.add(name)
        }
        scenario("default settings entry") {
            check(WorkspaceDestination.fromWire(null) == WorkspaceDestination.SETTINGS)
            check(WorkspaceDestination.fromWire("") == WorkspaceDestination.SETTINGS)
        }
        scenario("dedicated search configuration") {
            check(WorkspaceDestination.fromWire("search_config") == WorkspaceDestination.SEARCH_CONFIG)
        }
        scenario("RSS remains info_hub") {
            check(WorkspaceDestination.fromWire("info_hub") == WorkspaceDestination.INFO_HUB)
        }
        scenario("Action Hub uses dedicated workspace destination") {
            check(WorkspaceDestination.fromWire("action_hub") == WorkspaceDestination.ACTION_HUB)
        }
        scenario("content exact item destination requires UUID and serializes identity") {
            val id = "123e4567-e89b-12d3-a456-426614174000"
            val launch = WorkspaceLaunchMailbox("content").offer("content_detail", id)
            check(launch.destination == WorkspaceDestination.CONTENT_DETAIL)
            check(launch.toWire()["contentItemId"] == id)
            check(launch.toWire().keys == setOf("schemaVersion", "requestId",
                "destination", "contentItemId"))
            val bad = WorkspaceLaunchMailbox("bad").offer("content_detail", "../item")
            check(bad.destination == WorkspaceDestination.UNSUPPORTED)
            check("contentItemId" !in bad.toWire())
            check(WorkspaceLaunchMailbox("empty").offer("content_detail")
                .destination == WorkspaceDestination.UNSUPPORTED)
            check(WorkspaceLaunchMailbox("ignore").offer("info_hub", id).contentItemId == null)
        }
        scenario("AI handoff carries only bounded original user text") {
            val box = WorkspaceLaunchMailbox("ai")
            val launch = box.offer("ai_handoff", aiInput = "解释圆锥曲线切线")
            check(launch.destination == WorkspaceDestination.AI_HANDOFF)
            check(launch.aiInput == "解释圆锥曲线切线")
            check(launch.toWire().keys == setOf("schemaVersion", "requestId",
                "destination", "aiInput"))
            check(box.acknowledge(launch.requestId))
            check(box.peek() == null)
            check(WorkspaceLaunchMailbox("empty-ai").offer("ai_handoff")
                .destination == WorkspaceDestination.AI_HANDOFF)
        }
        scenario("todo exact identity survives replacement and stale acknowledgement") {
            val id = "123e4567-e89b-12d3-a456-426614174000"
            val nextId = "123e4567-e89b-12d3-a456-426614174001"
            val box = WorkspaceLaunchMailbox("home")
            val old = box.offer("todos", todoItemId = id)
            val next = box.offer("todos", todoItemId = nextId)
            check(!box.acknowledge(old.requestId))
            check(box.peek()?.toWire()?.get("todoItemId") == nextId)
            check(box.acknowledge(next.requestId))
            check(box.offer("todos").todoItemId == null)
            check(box.offer("todos", todoItemId = "../title").destination == WorkspaceDestination.UNSUPPORTED)
            check(box.offer("settings", todoItemId = id).destination == WorkspaceDestination.UNSUPPORTED)
        }
        scenario("AI envelope rejects cross-route or invalid text") {
            check(WorkspaceLaunchMailbox("wrong").offer("settings",
                aiInput = "打开微信").destination == WorkspaceDestination.UNSUPPORTED)
            check(WorkspaceLaunchMailbox("blank").offer("ai_handoff",
                aiInput = "  ").destination == WorkspaceDestination.UNSUPPORTED)
            check(WorkspaceLaunchMailbox("nul").offer("ai_handoff",
                aiInput = "abc\u0000def").destination == WorkspaceDestination.UNSUPPORTED)
            check(WorkspaceLaunchMailbox("oversize").offer("ai_handoff",
                aiInput = "x".repeat(16_001)).destination == WorkspaceDestination.UNSUPPORTED)
            val latest = WorkspaceLaunchMailbox("two-taps")
            val old = latest.offer("ai_handoff", aiInput = "第一个")
            val next = latest.offer("ai_handoff", aiInput = "第二个")
            check(!latest.acknowledge(old.requestId) && latest.peek() == next)
        }
        scenario("durable AI identity is separate from navigation and cannot cross routes") {
            val id = "router-ai-123e4567-e89b-12d3-a456-426614174000"
            val box = WorkspaceLaunchMailbox("draft")
            val fresh = box.offer("ai_handoff", aiInput = "为什么天空是蓝的？", aiRequestId = id, aiAutoSendAllowed = true)
            check(fresh.aiRequestId == id && fresh.aiAutoSendAllowed)
            check(fresh.toWire()["aiAutoSendAllowed"] == true)
            val restored = box.offer("ai_handoff", aiRequestId = id)
            check(restored.requestId != fresh.requestId && !restored.aiAutoSendAllowed)
            check(box.offer("settings", aiRequestId = id).destination == WorkspaceDestination.UNSUPPORTED)
            check(box.offer("ai_handoff", aiRequestId = "../bad").destination == WorkspaceDestination.UNSUPPORTED)
            check(box.offer("ai_handoff", aiAutoSendAllowed = true).destination == WorkspaceDestination.UNSUPPORTED)
            check(box.offer("ai_handoff", aiRequestId = id, aiAutoSendAllowed = true).destination == WorkspaceDestination.UNSUPPORTED)
        }
        scenario("mail is only a removal notice") {
            check(WorkspaceDestination.fromWire("mail") == WorkspaceDestination.RETIRED_MAIL)
        }
        scenario("unknown route rejected") {
            for (value in listOf("../info", "/settings", "https://example.org", "MAIL", "ai")) {
                check(WorkspaceDestination.fromWire(value) == WorkspaceDestination.UNSUPPORTED)
            }
        }
        scenario("empty mailbox") {
            check(WorkspaceLaunchMailbox("test").peek() == null)
        }
        scenario("retained until navigator ready") {
            val box = WorkspaceLaunchMailbox("test")
            val request = box.offer("search_config")
            check(box.peek() === request)
            check(box.peek() === request)
        }
        scenario("bounded latest-intent-wins") {
            val box = WorkspaceLaunchMailbox("test")
            repeat(1000) { box.offer("settings") }
            val latest = box.offer("info_hub")
            check(box.peek() === latest)
        }
        scenario("stale acknowledgement cannot erase latest") {
            val box = WorkspaceLaunchMailbox("test")
            val old = box.offer("settings")
            val latest = box.offer("search_config")
            check(!box.acknowledge(old.requestId))
            check(box.peek() === latest)
        }
        scenario("exact acknowledgement consumes once") {
            val box = WorkspaceLaunchMailbox("test")
            val request = box.offer("settings")
            check(box.acknowledge(request.requestId))
            check(box.peek() == null)
            check(!box.acknowledge(request.requestId))
        }
        scenario("repeated destination has distinct request ids") {
            val box = WorkspaceLaunchMailbox("test")
            check(box.offer("settings").requestId != box.offer("settings").requestId)
        }
        scenario("session isolation") {
            val old = WorkspaceLaunchMailbox("one").offer("settings")
            val current = WorkspaceLaunchMailbox("two")
            current.offer("settings")
            check(!current.acknowledge(old.requestId))
        }
        scenario("wire payload is bounded metadata only") {
            val value = WorkspaceLaunchMailbox("test").offer("search_config").toWire()
            check(value.keys == setOf("schemaVersion", "requestId", "destination"))
            check(value["schemaVersion"] == 1)
            check(value["requestId"] == "test:1")
            check(value["destination"] == "search_config")
        }
        scenario("invalid session id rejected") {
            for (id in listOf("", "../a", "a:b", "a b", "a".repeat(65), "中文")) {
                var rejected = false
                try { WorkspaceLaunchMailbox(id) } catch (_: IllegalArgumentException) { rejected = true }
                check(rejected)
            }
        }
        return passed
    }
}
