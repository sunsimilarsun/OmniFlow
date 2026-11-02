package dev.omniflow.omniflow

import java.io.File
import java.io.StringReader
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants

/** Real JVM XML fixtures feeding the production streaming parser.
 * This does NOT simulate Android PackageManager, binary AXML, or its resource table.
 */
private class FixtureCursor(xml: String,
    private val values: Map<String, Any> = mapOf("@string/compose" to "新建消息",
        "@string/compose_long" to "新建一条消息", "@string/title" to "123",
        "@drawable/compose" to 1234, "@bool/yes" to true)) : StaticShortcutXml.Cursor {
    private val input = XMLInputFactory.newFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty("javax.xml.stream.isSupportingExternalEntities", false)
    }.createXMLStreamReader(StringReader(xml))
    private var level = 0
    private var eventDepth = 0
    override val depth get() = eventDepth
    override val name get() = if (event == StaticShortcutXml.Event.START || event == StaticShortcutXml.Event.END) input.localName else ""
    override val event get() = when (input.eventType) {
        XMLStreamConstants.START_ELEMENT -> StaticShortcutXml.Event.START
        XMLStreamConstants.END_ELEMENT -> StaticShortcutXml.Event.END
        XMLStreamConstants.END_DOCUMENT -> StaticShortcutXml.Event.FINISH
        else -> StaticShortcutXml.Event.OTHER
    }
    override fun next(): StaticShortcutXml.Event {
        input.next()
        when (input.eventType) {
            XMLStreamConstants.START_ELEMENT -> { level++; eventDepth = level }
            XMLStreamConstants.END_ELEMENT -> { eventDepth = level; level-- }
            else -> eventDepth = level
        }
        return event
    }
    private fun attr(name: String) = input.getAttributeValue("http://schemas.android.com/apk/res/android", name)
    override fun literal(attribute: String): String? = attr(attribute)?.also { require(!it.startsWith('@')) }
    override fun text(attribute: String): String? = attr(attribute)?.let {
        if (it.startsWith('@')) (values[it] as? String ?: throw IllegalArgumentException("missing string")) else it
    }
    override fun resource(attribute: String): Int = attr(attribute)?.let { values[it] as? Int ?: 0 } ?: 0
    override fun boolean(attribute: String, default: Boolean): Boolean = attr(attribute)?.let {
        if (it.startsWith('@')) values[it] as? Boolean ?: throw IllegalArgumentException("missing bool")
        else it.toBooleanStrict()
    } ?: default
    override fun extra(): Pair<String, StaticShortcutPolicy.Value> {
        val name = text("name") ?: throw IllegalArgumentException("no extra name")
        val raw = attr("value") ?: throw IllegalArgumentException("no extra value")
        val value: Any = if (raw.startsWith('@')) values[raw] ?: throw IllegalArgumentException("missing extra resource")
            else when {
                raw == "true" -> true
                raw == "false" -> false
                raw.toIntOrNull() != null -> raw.toInt()
                raw.toFloatOrNull() != null -> raw.toFloat()
                else -> raw
            }
        return name to when (value) {
            is String -> StaticShortcutPolicy.Value.Text(value)
            is Boolean -> StaticShortcutPolicy.Value.Bool(value)
            is Int -> StaticShortcutPolicy.Value.Integer(value)
            is Float -> StaticShortcutPolicy.Value.Decimal(value)
            else -> throw IllegalArgumentException("bad extra type")
        }
    }
}

fun main(args: Array<String>) {
    val fixtures = File(args.firstOrNull() ?: "tools/fixtures/static_shortcuts")
    var passed = 0
    fun test(name: String, body: () -> Unit) { body(); passed++; println("PASS $name") }
    fun parse(xml: String) = StaticShortcutXml.parse(FixtureCursor(xml))
    fun wrap(body: String) = "<shortcuts xmlns:android=\"http://schemas.android.com/apk/res/android\">$body</shortcuts>"
    fun row(id: String = "one", extra: String = "", intent: String = "<intent android:action=\"VIEW\" android:targetClass=\".Target\" />") =
        "<shortcut android:shortcutId=\"$id\" android:shortcutShortLabel=\"Title\" $extra>$intent</shortcut>"
    val first = parse(File(fixtures, "basic.xml").readText(Charsets.UTF_8))
    val spec = first.definitions.first()
    val owner = "dev.test.publisher"
    fun fingerprint(value: StaticShortcutPolicy.Definition = spec, stamp: String = "signature/version-1",
                    targets: List<String> = listOf("$owner/.Home", "$owner/.Editor")) =
        StaticShortcutPolicy.boundFingerprint(owner, "$owner.Main", stamp, value, targets)
    test("localized label and icon reference") { check(spec.label == "新建消息" && spec.iconResource == 1234) }
    test("long label resource") { check(spec.longLabel == "新建一条消息") }
    test("complete ordered stack") { check(spec.intents.size == 2 && spec.intents[0].targetClass == ".HomeActivity" && spec.intents[1].action.endsWith("COMPOSE")) }
    test("data and MIME preserved together") { check(spec.intents[1].data!!.contains("中文") && spec.intents[1].mimeType == "text/plain") }
    test("typed boolean integer float extras") { check(spec.intents[1].extras["draft"] == StaticShortcutPolicy.Value.Bool(true)); check(spec.intents[1].extras["count"] == StaticShortcutPolicy.Value.Integer(7)); check(spec.intents[1].extras["scale"] == StaticShortcutPolicy.Value.Decimal(1.5f)) }
    test("numeric string stays a string") { check(spec.intents[1].extras["title"] == StaticShortcutPolicy.Value.Text("123")) }
    test("Intent category preserved") { check(spec.intents[1].categories == listOf("android.intent.category.DEFAULT")) }
    test("capabilities and share targets not executed") { check(first.definitions.size == 2 && spec.intents.size == 2) }
    test("disabled remains visible but not runnable") { check(!first.definitions[1].enabled && StaticShortcutPolicy.problem(owner, first.definitions[1]) != null) }
    test("malformed row isolated from later row") { val r = parse(wrap(row("@string/compose") + row("next"))); check(r.rejected == 1 && r.definitions.single().id == "next") }
    test("duplicate IDs rejected") { val r = parse(wrap(row() + row())); check(r.rejected == 1 && r.definitions.size == 1) }
    test("missing label rejected") { check(parse(wrap("<shortcut android:shortcutId=\"x\" />")).rejected == 1) }
    test("unresolved resource isolated") { val r = parse(wrap(row().replace("Title", "@string/missing") + row("ok"))); check(r.rejected == 1 && r.definitions.size == 1) }
    test("missing action not runnable") { val r = parse(wrap(row(intent="<intent android:targetClass=\".A\" />"))); check(StaticShortcutPolicy.problem(owner,r.definitions.single()) != null) }
    test("empty stack not runnable") { val r = parse(wrap(row(intent=""))); check(StaticShortcutPolicy.problem(owner,r.definitions.single()) != null) }
    test("too many intents rejects only that shortcut") { val r = parse(wrap(row(intent="<intent android:action=\"VIEW\" />".repeat(9))+row("good"))); check(r.rejected == 1 && r.definitions.single().id == "good") }
    test("unknown Intent child fails closed") { val r = parse(wrap(row(intent="<intent android:action=\"VIEW\"><selector /></intent>")+row("good"))); check(r.rejected==1 && r.definitions.single().id=="good") }
    test("duplicate extra keys rejected") { check(parse(wrap(row(intent="<intent android:action=\"VIEW\"><extra android:name=\"x\" android:value=\"1\"/><extra android:name=\"x\" android:value=\"2\"/></intent>"))).rejected==1) }
    test("extra count bounded") { val extras=(0..64).joinToString(""){"<extra android:name=\"e$it\" android:value=\"$it\"/>"}; check(parse(wrap(row(intent="<intent android:action=\"VIEW\">$extras</intent>"))).rejected==1) }
    test("per-file row limit explicit") { val r=parse(wrap((0..128).joinToString(""){row("s$it")}));check(r.definitions.size==128 && r.truncated) }
    test("cancellation propagates") { class Cancel : RuntimeException(); check(runCatching { StaticShortcutXml.parse(FixtureCursor(wrap(row()))) { throw Cancel() } }.exceptionOrNull() is Cancel) }
    test("event budget terminates oversized XML") { check(runCatching { parse(wrap("<ignored/>".repeat(16000))) }.isFailure) }
    test("malformed XML is not a successful empty scan") { check(runCatching { parse("<shortcuts><shortcut>") }.isFailure) }
    test("foreign root rejected") { check(runCatching { parse("<manifest/>") }.isFailure) }
    test("cross-package declaration blocked not retargeted") { check(StaticShortcutPolicy.problem(owner, spec.copy(intents=listOf(spec.intents[0].copy(targetPackage="dev.foreign.app")))) != null) }
    test("unsafe URI schemes blocked") { for (uri in listOf("file:///etc/file","javascript:run()","intent:#Intent;end","data:text/plain,hi")) check(StaticShortcutPolicy.problem(owner, spec.copy(intents=listOf(spec.intents[0].copy(data=uri))))!=null) }
    test("relative class names normalized") { check(StaticShortcutPolicy.className(owner,".Home")=="$owner.Home");check(StaticShortcutPolicy.className(owner,"Home")=="$owner.Home") }
    test("stable fingerprint") { check(fingerprint()==fingerprint()) }
    test("intent order affects fingerprint") { check(fingerprint(spec.copy(intents=spec.intents.reversed()))!=fingerprint()) }
    test("typed value affects fingerprint") { val changed=spec.intents[1].copy(extras=spec.intents[1].extras + ("count" to StaticShortcutPolicy.Value.Text("7")));check(fingerprint(spec.copy(intents=listOf(spec.intents[0],changed)))!=fingerprint()) }
    test("package signature/version affects fingerprint") { check(fingerprint(stamp="signature/version-2")!=fingerprint()) }
    test("resolved target binding affects fingerprint") { check(fingerprint(targets=listOf("$owner/.Other","$owner/.Editor"))!=fingerprint()) }
    test("category ordering does not change identity") { val a=spec.copy(intents=listOf(spec.intents[0].copy(categories=listOf("a","b")))); val b=a.copy(intents=listOf(a.intents[0].copy(categories=listOf("b","a"))));check(fingerprint(a)==fingerprint(b)) }
    test("length-prefixed identity has no delimiter collision") { check(StaticShortcutPolicy.hashFields("a:b","c")!=StaticShortcutPolicy.hashFields("a","b:c")) }
    test("saved card changes cannot be reused") { val ref=StaticShortcutPolicy.Ref(owner,"$owner.Main","one",fingerprint(),"Title","App");check(StaticShortcutPolicy.validRef(ref));check(!StaticShortcutPolicy.sameSelection(ref,ref.copy(fingerprint="f".repeat(64))));check(!StaticShortcutPolicy.sameSelection(ref,ref.copy(label="Changed"))) }
    test("invalid reference rejected") { val ref=StaticShortcutPolicy.Ref("bad", "../evil", "id", "wrong", "Title", "App");check(!StaticShortcutPolicy.validRef(ref)) }
    test("NaN extras blocked") { check(StaticShortcutPolicy.problem(owner,spec.copy(intents=listOf(spec.intents[0].copy(extras=mapOf("x" to StaticShortcutPolicy.Value.Decimal(Float.NaN))))))!=null) }
    test("pagination reaches results beyond original eighty") { val window=SearchAccessPolicy.page((1..120).toList(),2); check(window.items.first()==81 && window.to==120 && window.total==120) }
    println("$passed/$passed Android-free parser/policy fixture cases PASS")
}
