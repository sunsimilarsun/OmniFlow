#!/usr/bin/env python3
"""No Android device needed: exercise B2 JavaScript in Node + static boundaries."""
import json
from pathlib import Path
import re
import shutil
import subprocess
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / "native/android"
SCRIPTS = (NATIVE / "BrowserContentScripts.kt").read_text(encoding="utf-8")
ACTIVITY = (NATIVE / "BrowserActivity.kt").read_text(encoding="utf-8")
FILTER = (NATIVE / "BrowserAdBlockPolicy.kt").read_text(encoding="utf-8")
SITES = (NATIVE / "BrowserSitePreferences.kt").read_text(encoding="utf-8")


def script_for(name):
    pattern = r"\bval " + re.escape(name) + r': String = """\n(.*?)\n    """\.trimIndent\(\)'
    match = re.search(pattern, SCRIPTS, flags=re.S)
    assert match, f"Missing {name}"
    return textwrap.dedent(match.group(1))


def node_evaluate(script, fixture):
    source = f"""
const vm = require('vm');
{fixture}
const value = vm.runInNewContext({json.dumps(script, ensure_ascii=False)}, {{document}});
console.log(JSON.stringify({{value, injected: globalThis.injected || []}}));
"""
    result = subprocess.run(["node", "-e", source], capture_output=True,
                            text=True, encoding="utf-8", check=True, timeout=10)
    return json.loads(result.stdout)


class BrowserB2Tests(unittest.TestCase):
    def test_router_never_initializes_b2_runtime(self):
        router = (NATIVE / "RouterEntryActivity.kt").read_text(encoding="utf-8")
        for name in ("BrowserAdBlockPolicy", "BrowserSitePreferences",
                     "BrowserContentScripts", "WebView("):
            self.assertNotIn(name, router)
        self.assertIn("shouldInterceptRequest", ACTIVITY)
        self.assertIn("sitePreferences.filteringEnabled", ACTIVITY)
        self.assertIn("request.isForMainFrame", ACTIVITY)
        self.assertIn("tab.blockedCount.incrementAndGet()", ACTIVITY)
        self.assertIn("BrowserAdBlockPolicy.shouldBlock", ACTIVITY)

    def test_no_generic_url_path_or_substring_blocking(self):
        self.assertIn('requestHost == it || requestHost.endsWith(".$it")', FILTER)
        self.assertIn("if (!enabled || isMainFrame) return false", FILTER)
        self.assertIn('requestHost == pageHost', FILTER)
        self.assertNotIn('contains("ads")', FILTER)
        self.assertIn("@Volatile private var disabledHosts", SITES)
        self.assertIn('setFilteringEnabled', SITES)

    def test_manual_text_extraction_and_plain_native_render(self):
        self.assertIn("extractReaderText()", ACTIVITY)
        self.assertIn("BrowserContentScripts.extractReaderText", ACTIVITY)
        self.assertIn("browser.evaluateJavascript(", ACTIVITY)
        self.assertIn("JSONTokener(raw).nextValue()", ACTIVITY)
        self.assertIn("setTextIsSelectable(true)", ACTIVITY)
        self.assertIn('setTextIsSelectable(true)', ACTIVITY)
        self.assertNotIn("loadDataWithBaseURL", ACTIVITY)
        for forbidden in ("addJavascriptInterface", "fetch(", "XMLHttpRequest("):
            self.assertNotIn(forbidden, SCRIPTS)

    @unittest.skipUnless(shutil.which("node"), "node is required for JS fixture")
    def test_cosmetic_script_hides_only_targeted_ad_slots(self):
        fixture = r"""
globalThis.injected = [];
const document = {
  head: {appendChild(style) { globalThis.injected.push(style); }},
  documentElement: null,
  getElementById(id) { return globalThis.injected.find(x => x.id === id); },
  createElement(tag) { return {tag}; }
};
"""
        result = node_evaluate(script_for("cosmeticCss"), fixture)
        self.assertEqual(len(result["injected"]), 1)
        css = result["injected"][0]["textContent"]
        self.assertIn("[data-ad-slot]", css)
        self.assertIn("doubleclick.net", css)
        self.assertNotIn("aside", css)
        self.assertNotIn("[class*=", css)

    @unittest.skipUnless(shutil.which("node"), "node is required for JS fixture")
    def test_reader_extracts_paragraphs_as_plain_text(self):
        fixture = r"""
const article = {
  innerText: "A".repeat(350),
  textContent: "A".repeat(350),
  querySelectorAll(selector) {
    if (selector === 'p,li,blockquote,pre') return [{}, {}, {}];
    return [];
  },
  cloneNode() { return {
    textContent: "文章内容",
    querySelectorAll(selector) {
      if (selector.startsWith("script,style")) return [];
      return [
        {textContent: "第一段：原生阅读模式可以清理网页广告和导航内容。"},
        {textContent: "第二段：独立文字阅读，不执行网页返回的 HTML 内容。"}
      ];
    }
  }; }
};
const document = {
  title: "正文测试",
  body: article,
  querySelectorAll(selector) { return [article]; }
};
"""
        value = node_evaluate(script_for("extractReaderText"), fixture)["value"]
        data = json.loads(value)
        self.assertEqual(data["title"], "正文测试")
        self.assertIn("第一段", data["text"])
        self.assertIn("第二段", data["text"])
        self.assertIn("\n\n", data["text"])

    @unittest.skipUnless(shutil.which("node"), "node is required for JS fixture")
    def test_reader_returns_error_for_empty_page(self):
        fixture = r"""
const document = {title: "空白页", body: null, querySelectorAll() { return []; }};
"""
        value = node_evaluate(script_for("extractReaderText"), fixture)["value"]
        self.assertIn("error", json.loads(value))


if __name__ == "__main__":
    unittest.main()
