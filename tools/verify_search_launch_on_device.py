#!/usr/bin/env python3
"""Exercise real Search launch/task behavior on an explicitly selected Android device.

Usage: python3 tools/verify_search_launch_on_device.py --serial SERIAL

Requires an already installed candidate APK and an unlocked device. This changes
only transient Search input/filter/navigation state; it does not install APKs,
clear app data, change permissions, submit a search or run GitHub Actions.
It is a device smoke check, not a substitute for the manual picker/permission
return, process-death, OEM Recents-screen and IME acceptance matrix.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path


PACKAGE = "dev.omniflow.search"
COMPONENT = PACKAGE + "/dev.omniflow.omniflow.SearchMainActivity"
INPUT_DESCRIPTION = "搜索内容"
EMPTY_HINT = "应用、联系人、快捷入口…"
EXCLUDE_FROM_RECENTS = 0x00800000


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb device serial; never guess a device")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--output", type=Path, default=Path("build/search-launch-device"))
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    results: list[dict[str, str]] = []
    remote_dump = "/data/local/tmp/omniflow-launch-smoke.xml"

    def adb(*command: str) -> str:
        return subprocess.run(
            [args.adb, "-s", args.serial, *command], check=True,
            text=True, encoding="utf-8", capture_output=True, timeout=30,
        ).stdout

    def hierarchy() -> ET.Element:
        # Some OEM uiautomator failures return exit 0. Never read an older dump.
        adb("shell", "rm", "-f", remote_dump)
        adb("shell", "uiautomator", "dump", remote_dump)
        return ET.fromstring(adb("shell", "cat", remote_dump))

    def find_node(root: ET.Element, *, description: str | None = None,
                  text: str | None = None) -> ET.Element | None:
        for node in root.iter("node"):
            if node.get("package") != PACKAGE:
                continue
            if description is not None and node.get("content-desc") == description:
                return node
            if text is not None and node.get("text") == text:
                return node
        return None

    def wait_search() -> ET.Element:
        last_error: Exception | None = None
        for _ in range(5):
            try:
                root = hierarchy()
                if find_node(root, description=INPUT_DESCRIPTION) is not None:
                    return root
            except (subprocess.SubprocessError, ET.ParseError) as error:
                last_error = error
            time.sleep(0.2)
        raise AssertionError("Search input did not become visible") from last_error

    def assert_search(expected: str = "") -> None:
        root = wait_search()
        entry = find_node(root, description=INPUT_DESCRIPTION)
        assert entry is not None
        visible_text = entry.get("text", "")
        accepted = {expected} if expected else {"", EMPTY_HINT}
        assert visible_text in accepted, "Search input differs from the expected test query"
        assert entry.get("focused") == "true", "Search input did not regain focus"
        all_scope = find_node(root, description="分类：全部")
        assert all_scope is not None and all_scope.get("selected") == "true", \
            "Fresh entry did not reset result scope to 全部"
        assert find_node(root, text="Search") is None, "Old menu survived a new entry"

    def launch() -> None:
        # Standard launcher flags, deliberately without CLEAR_TOP/SINGLE_TOP.
        # The Activity manifest must handle the already-open settings stack.
        adb("shell", "am", "start", "-W", "-n", COMPONENT,
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
            "-f", "0x10200000")

    def tap(*, description: str | None = None, text: str | None = None) -> None:
        node = find_node(hierarchy(), description=description, text=text)
        assert node is not None, f"Control not visible: {description or text}"
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        assert match is not None, "Control has no usable screen bounds"
        left, top, right, bottom = map(int, match.groups())
        adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def record(name: str) -> None:
        results.append({"case": name, "status": "PASS"})
        print("PASS:", name)

    try:
        assert adb("get-state").strip() == "device", "Selected device is unavailable"
        launch()
        assert_search()
        record("launcher enters focused empty Search")

        adb("shell", "input", "text", "launchprobe")
        assert find_node(wait_search(), description=INPUT_DESCRIPTION).get("text") == \
            "launchprobe"
        tap(description="分类：应用")
        selected_scope = find_node(hierarchy(), description="分类：应用")
        assert selected_scope is not None and selected_scope.get("selected") == "true", \
            "Application scope was not selected; reset test would be invalid"
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        launch()
        assert_search()
        record("Home plus launcher clears old query and result filter")

        tap(description="搜索菜单")
        assert find_node(hierarchy(), text="Search") is not None
        launch()
        assert_search()
        record("new launcher entry dismisses an open menu")

        tap(description="搜索菜单")
        tap(description="来源与快捷入口，管理搜索来源与已保存动作")
        settings_visible = False
        for _ in range(5):
            settings_tree = hierarchy()
            if (find_node(settings_tree, text="来源与快捷入口") is not None and
                    find_node(settings_tree, description=INPUT_DESCRIPTION) is None):
                settings_visible = True
                break
            time.sleep(0.2)
        assert settings_visible, \
            "Source manager was not positively identified; settings-stack test would be invalid"
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        launch()
        assert_search()
        record("settings plus Home plus launcher returns to Search")

        for action, extra, query in (
            ("android.intent.action.SEND", "android.intent.extra.TEXT", "omniflow_share_probe"),
            ("android.intent.action.PROCESS_TEXT", "android.intent.extra.PROCESS_TEXT",
             "omniflow_process_text_probe"),
        ):
            adb("shell", "am", "start", "-W", "-n", COMPONENT,
                "-a", action, "-t", "text/plain", "--es", extra, query)
            assert_search(query)
            record(action.rsplit(".", 1)[-1] + " prefills without leaving Search")
            launch()
            assert_search()
            record("launcher does not replay " + action.rsplit(".", 1)[-1] + " text")

        # The hidden task can remain in system bookkeeping. Check its root flag,
        # not absence from dumpsys; visual Recents inspection remains manual.
        recents = adb("shell", "dumpsys", "activity", "recents")
        blocks = re.findall(
            r"(?ms)^[ \t]*\* Recent #\d+:.*?(?=^[ \t]*\* Recent #\d+:|\Z)", recents)
        owned_blocks = [block for block in blocks if "cmp=" + COMPONENT in block]
        assert owned_blocks, "Cannot locate Search root task in this OEM dumpsys format"
        root_evidence: list[str] = []
        for block in owned_blocks:
            root_intents = [line for line in block.splitlines()
                            if re.search(r"(?:baseIntent|intent)=", line)
                            and "cmp=" + COMPONENT in line]
            assert root_intents, "No Search root Intent found; inspect the task manually"
            for line in root_intents:
                flag = re.search(r"flg=0x([0-9a-fA-F]+)", line)
                assert flag and int(flag.group(1), 16) & EXCLUDE_FROM_RECENTS, \
                    "Search root task lacks FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS"
                root_evidence.append(f"cmp={COMPONENT} flg=0x{flag.group(1)}")
        # Save only Search-owned task records, not other apps' task/Intent data.
        (args.output / "search-task-records.txt").write_text(
            "\n".join(root_evidence) + "\n", encoding="utf-8")
        record("Search root task has the exclude-from-recents flag")
    except Exception as error:
        results.append({"case": "device smoke", "status": "FAIL", "error": str(error)})
        raise
    finally:
        (args.output / "results.json").write_text(json.dumps({
            "checks": results,
            "not_covered": ["visual OEM Recents screen", "IME actually visible",
                            "permission and file/shortcut result return", "process recreation",
                            "rotation and configuration recreation",
                            "system assistant gesture/session entry"],
        }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        try:
            subprocess.run([args.adb, "-s", args.serial, "shell", "rm", "-f", remote_dump],
                           capture_output=True, timeout=10, check=False)
        except (OSError, subprocess.SubprocessError):
            pass


if __name__ == "__main__":
    main()
