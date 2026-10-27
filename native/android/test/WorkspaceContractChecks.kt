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
