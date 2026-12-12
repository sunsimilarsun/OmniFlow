package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import dev.omniflow.browser.R

/** A single settings entrance with immediate, validated preference changes. */
internal class BrowserSettingsPanel(
    private val activity: Activity,
    private val preferences: BrowserPreferences,
    private val onCommand: (String) -> Unit,
    private val onChanged: () -> Unit,
) {
    private var dialog: AlertDialog? = null
    private fun dp(value: Int) = OmniNativeUi.dp(activity, value)
    private fun text(id: Int) = activity.getString(id)
    private fun builder(): AlertDialog.Builder = AlertDialog.Builder(activity,
        if (OmniPalette.current(activity).dark) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert)

    fun show() {
        if (activity.isFinishing || activity.isDestroyed) return
        dialog?.dismiss()
        val p = OmniPalette.current(activity)
        val panelBuilder = builder()
        val themedContext = panelBuilder.context
        val values = preferences.read()
        val body = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(16))
            setBackgroundColor(p.panel)
        }
        fun section(id: Int) {
            body.addView(OmniNativeUi.label(themedContext, text(id), 13f, p.secondary).apply {
                setPadding(0, dp(16), 0, dp(5))
            })
        }
        fun row(id: Int, detail: String? = null, action: () -> Unit) {
            body.addView(LinearLayout(themedContext).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52); setPadding(dp(8), dp(9), dp(8), dp(9)); isFocusable = true
                addView(OmniNativeUi.label(themedContext, text(id), 15f, p.text))
                if (detail != null) addView(OmniNativeUi.label(themedContext, detail, 12f, p.secondary).apply {
                    setPadding(0, dp(4), 0, 0)
                })
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun toggle(id: Int, checked: Boolean, transform: (BrowserPreferences.Values, Boolean) -> BrowserPreferences.Values) {
            body.addView(CheckBox(themedContext).apply {
                setText(id); textSize = 14f; setTextColor(p.text); minimumHeight = dp(48)
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(p.accent, p.secondary))
                isChecked = checked
                setOnCheckedChangeListener { _, enabled -> save(transform(preferences.read(), enabled), reopen = false) }
            })
        }
        fun note(id: Int) {
            body.addView(OmniNativeUi.label(themedContext, text(id), 12f, p.secondary)
                .apply { setPadding(dp(8), 0, dp(8), dp(6)) })
        }
        fun destination(id: Int, command: String) = row(id) {
            dialog?.dismiss(); onCommand(command)
        }
        section(R.string.browser_settings_general)
        row(R.string.browser_settings_homepage,
            if (values.homepageUrl == BrowserUrlPolicy.BLANK) text(R.string.browser_settings_builtin_home) else values.homepageUrl) { editHomepage() }
        toggle(R.string.browser_settings_restore_session, values.restoreSession) { old, checked -> old.copy(restoreSession = checked) }
        note(R.string.browser_settings_session_scope)
        toggle(R.string.browser_settings_recent, values.showRecent) { old, checked -> old.copy(showRecent = checked) }
        section(R.string.browser_settings_search)
        row(R.string.browser_settings_default_engine,
            BrowserSearchPolicy.engines.first { it.id == values.defaultEngine }.label) {
            val engines = BrowserSearchPolicy.engines
            builder().setTitle(R.string.browser_settings_default_engine)
                .setSingleChoiceItems(engines.map { it.label }.toTypedArray(), engines.indexOfFirst { it.id == preferences.defaultEngine }) { picker, which ->
                    save(preferences.read().copy(defaultEngine = engines[which].id)); picker.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        section(R.string.browser_settings_appearance)
        row(R.string.browser_settings_theme, themeLabel(values.theme)) {
            val labels = BrowserPreferences.THEMES.map(::themeLabel).toTypedArray()
            builder().setTitle(R.string.browser_settings_theme)
                .setSingleChoiceItems(labels, BrowserPreferences.THEMES.indexOf(preferences.theme)) { picker, which ->
                    save(preferences.read().copy(theme = BrowserPreferences.THEMES[which])); picker.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        note(R.string.browser_settings_theme_scope)
        destination(R.string.browser_settings_gestures, "gestures")
        section(R.string.browser_settings_privacy)
        toggle(R.string.browser_settings_record_history, values.recordHistory) { old, checked -> old.copy(recordHistory = checked) }
        note(R.string.browser_settings_history_scope)
        destination(R.string.browser_settings_history, "history")
        destination(R.string.browser_settings_site_access, "site")
        section(R.string.browser_settings_content)
        destination(R.string.browser_settings_subscriptions, "subscriptions")
        destination(R.string.browser_settings_scripts, "scripts")
        section(R.string.browser_settings_downloads)
        toggle(R.string.browser_settings_media_auto_verify, values.mediaAutoVerify) { old, checked -> old.copy(mediaAutoVerify = checked) }
        note(R.string.browser_settings_media_auto_scope)
        destination(R.string.browser_settings_media_detection, "sniffing")
        destination(R.string.browser_settings_download_management, "downloads")
        section(R.string.browser_settings_about_section)
        destination(R.string.browser_settings_about, "about")
        row(R.string.browser_settings_reset) {
            builder().setTitle(R.string.browser_settings_reset).setMessage(R.string.browser_settings_reset_scope)
                .setPositiveButton(R.string.browser_settings_reset_confirm) { _, _ ->
                    preferences.reset(); onChanged(); show()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        dialog = panelBuilder.setTitle(R.string.browser_settings_title)
            .setView(ScrollView(themedContext).apply { addView(body) })
            .setNegativeButton(R.string.browser_settings_done, null).create().also { it.show() }
    }

    private fun editHomepage() {
        val p = OmniPalette.current(activity)
        val editorBuilder = builder()
        val themedContext = editorBuilder.context
        val input = EditText(themedContext).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(preferences.homepageUrl.takeUnless { it == BrowserUrlPolicy.BLANK }.orEmpty())
            hint = text(R.string.browser_settings_homepage_hint)
            setTextColor(p.text)
            setHintTextColor(p.muted)
            setSelectAllOnFocus(true)
        }
        val wrapper = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8))
            setBackgroundColor(p.panel)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val edit = editorBuilder.setTitle(R.string.browser_settings_homepage).setView(wrapper)
            .setPositiveButton(R.string.browser_settings_save, null)
            .setNeutralButton(R.string.browser_settings_builtin_home) { _, _ ->
                save(preferences.read().copy(homepageUrl = BrowserUrlPolicy.BLANK))
            }.setNegativeButton(android.R.string.cancel, null).create()
        edit.setOnShowListener {
            edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = BrowserPreferences.normalizeHomepage(input.text.toString())
                if (value == null) input.error = text(R.string.browser_settings_homepage_error)
                else { save(preferences.read().copy(homepageUrl = value)); edit.dismiss() }
            }
        }
        edit.show()
    }

    private fun save(value: BrowserPreferences.Values, reopen: Boolean = true) {
        try {
            preferences.save(value); onChanged()
            if (reopen) show()
        } catch (_: IllegalArgumentException) {
            Toast.makeText(activity, R.string.browser_settings_save_error, Toast.LENGTH_LONG).show()
        }
    }

    private fun themeLabel(theme: String): String = text(when (theme) {
        "light" -> R.string.browser_settings_theme_light
        "dark" -> R.string.browser_settings_theme_dark
        else -> R.string.browser_settings_theme_system
    })
}
