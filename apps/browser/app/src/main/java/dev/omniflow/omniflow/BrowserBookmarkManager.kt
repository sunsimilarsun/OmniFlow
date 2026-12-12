package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.omniflow.browser.R

/** Browser-owned bookmark editing. The native list recycles rows even at the 300-item limit. */
internal class BrowserBookmarkManager(
    private val activity:Activity,
    private val store:BrowserBookmarkStore,
    private val onOpen:(String)->Unit,
    private val onChanged:()->Unit,
) {
    private var folder:String?=null
    private var folderKeys=listOf<String?>(null, "")
    private var entries=emptyList<BrowserBookmarkStore.Entry>()
    private var emptyText=R.string.browser_bookmarks_empty
    private var changingFilters=false
    private lateinit var search:EditText
    private lateinit var filter:Spinner
    private lateinit var status:TextView
    private lateinit var dialog:AlertDialog
    private val palette get()=OmniPalette.current(activity)
    private fun builder()=AlertDialog.Builder(activity,
        if(palette.dark)android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert)
    private val themedContext by lazy { builder().context }
    private val adapter=BookmarkAdapter()
    private fun dp(value:Int)=OmniNativeUi.dp(activity,value)
    private fun text(id:Int)=activity.getString(id)
    private fun alive()=!activity.isFinishing&&!activity.isDestroyed

    fun show() {
        if(!alive())return
        val header=LinearLayout(themedContext).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(20),dp(14),dp(20),dp(4))
            setBackgroundColor(palette.panel)
        }
        header.addView(OmniNativeUi.label(themedContext,text(R.string.browser_bookmarks_title),20f,palette.text))
        search=EditText(themedContext).apply {
            setSingleLine(true)
            hint=text(R.string.browser_bookmarks_search)
            contentDescription=hint
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setTextColor(palette.text);setHintTextColor(palette.muted)
        }
        header.addView(search,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(52)))
        filter=Spinner(themedContext).apply { contentDescription=text(R.string.browser_bookmarks_filter) }
        header.addView(filter,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(48)))
        status=OmniNativeUi.label(themedContext,"",12f,palette.secondary)
        header.addView(status)
        dialog=builder().setCustomTitle(header).setAdapter(adapter,null)
            .setPositiveButton(R.string.browser_bookmarks_close,null)
            .setNeutralButton(R.string.browser_bookmarks_folder_manager,null).create()
        dialog.setOwnerActivity(activity)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showFolders() }
        }
        search.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { render() }
            override fun afterTextChanged(s:Editable?) {}
        })
        filter.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                if(changingFilters)return
                folder=folderKeys.getOrNull(position)
                render()
            }
            override fun onNothingSelected(parent:AdapterView<*>?) {}
        }
        refresh()
        dialog.show()
    }

    private fun refresh() {
        try {
            val folders=store.folders()
            if(folder!=null&&folder!=""&&folder !in folders)folder=null
            folderKeys=listOf<String?>(null,"")+folders
            changingFilters=true
            filter.adapter=ArrayAdapter(themedContext,android.R.layout.simple_spinner_dropdown_item,
                listOf(text(R.string.browser_bookmarks_all),text(R.string.browser_bookmarks_unfiled))+folders)
            filter.setSelection(folderKeys.indexOf(folder).coerceAtLeast(0))
            changingFilters=false
            render()
        } catch (_:Exception) { changingFilters=false;showLoadError() }
    }

    private fun render() {
        try {
            entries=store.search(search.text.toString(),folder)
            emptyText=if(search.text.isEmpty()&&folder==null) R.string.browser_bookmarks_empty
                else R.string.browser_bookmarks_no_matches
            status.text=activity.getString(R.string.browser_bookmarks_count,entries.size)
            adapter.notifyDataSetChanged()
        } catch (_:Exception) { showLoadError() }
    }

    private fun showLoadError() {
        entries=emptyList()
        emptyText=R.string.browser_bookmarks_load_error
        status.setText(R.string.browser_bookmarks_load_error)
        adapter.notifyDataSetChanged()
    }

    private fun error(problem:Exception) {
        if(!alive())return
        builder().setTitle(R.string.browser_bookmarks_error_title)
            .setMessage(activity.getString(R.string.browser_bookmarks_error,
                problem.message?:text(R.string.browser_bookmarks_unknown_error)))
            .setPositiveButton(android.R.string.ok,null).show()
    }

    private fun change(action:()->Unit):Boolean {
        try { action() } catch(problem:Exception) { error(problem);return false }
        refresh()
        onChanged()
        return true
    }

    private inner class BookmarkAdapter:BaseAdapter() {
        override fun getCount()=entries.size.coerceAtLeast(1)
        override fun getItem(position:Int)=entries.getOrNull(position)
        override fun getItemId(position:Int)=position.toLong()
        override fun isEnabled(position:Int)=entries.isNotEmpty()
        override fun getViewTypeCount()=2
        override fun getItemViewType(position:Int)=if(entries.isEmpty())0 else 1
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View {
            if(entries.isEmpty())return (convertView as? TextView?:TextView(themedContext).apply {
                textSize=14f;setPadding(dp(20),dp(20),dp(20),dp(20));setTextColor(palette.secondary)
                setBackgroundColor(palette.panel)
            }).apply { setText(emptyText) }
            val row=convertView as? LinearLayout?:LinearLayout(themedContext).apply {
                orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))
                setBackgroundColor(palette.panel)
                val open=LinearLayout(themedContext).apply { orientation=LinearLayout.VERTICAL;minimumHeight=dp(64) }
                open.addView(OmniNativeUi.label(themedContext,"",16f,palette.text).apply { maxLines=2 })
                open.addView(OmniNativeUi.label(themedContext,"",12f,palette.secondary).apply {
                    maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                })
                open.addView(OmniNativeUi.label(themedContext,"",12f,palette.secondary))
                addView(open)
                val actions=LinearLayout(themedContext).apply { gravity=Gravity.END }
                actions.addView(Button(themedContext).apply { setText(R.string.browser_bookmarks_edit);minimumHeight=dp(48) })
                actions.addView(Button(themedContext).apply { setText(R.string.browser_bookmarks_more);minimumHeight=dp(48) })
                addView(actions)
            }
            val entry=entries[position]
            val name=entry.title.ifBlank { entry.url }
            val open=row.getChildAt(0) as LinearLayout
            (open.getChildAt(0) as TextView).text=name
            (open.getChildAt(1) as TextView).text=entry.url
            (open.getChildAt(2) as TextView).text=activity.getString(R.string.browser_bookmarks_meta,
                entry.folder.ifEmpty { text(R.string.browser_bookmarks_unfiled) },
                text(if(entry.pinned)R.string.browser_bookmarks_pinned else R.string.browser_bookmarks_not_pinned))
            open.contentDescription=activity.getString(R.string.browser_bookmarks_open_description,name)
            open.isFocusable=true
            open.setOnClickListener { dialog.dismiss();onOpen(entry.url) }
            val actions=row.getChildAt(1) as LinearLayout
            actions.getChildAt(0).apply {
                contentDescription=activity.getString(R.string.browser_bookmarks_edit_description,name)
                setOnClickListener { edit(entry) }
            }
            actions.getChildAt(1).apply {
                contentDescription=activity.getString(R.string.browser_bookmarks_more_description,name)
                setOnClickListener { more(entry) }
            }
            return row
        }
    }

    private fun edit(entry:BrowserBookmarkStore.Entry) {
        if(!alive())return
        val form=LinearLayout(themedContext).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(20),0,dp(20),0);setBackgroundColor(palette.panel)
        }
        fun input(label:Int,value:String,type:Int=InputType.TYPE_CLASS_TEXT):EditText {
            form.addView(OmniNativeUi.label(themedContext,text(label),13f,palette.secondary))
            return EditText(themedContext).apply {
                setSingleLine(true);inputType=type;setText(value);contentDescription=text(label)
                setTextColor(palette.text);setHintTextColor(palette.muted)
                form.addView(this,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(52)))
            }
        }
        val name=input(R.string.browser_bookmarks_name,entry.title)
        val url=input(R.string.browser_bookmarks_url,entry.url,InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        form.addView(OmniNativeUi.label(themedContext,text(R.string.browser_bookmarks_folder),13f,palette.secondary))
        val folderInput=AutoCompleteTextView(themedContext).apply {
            setSingleLine(true);setText(entry.folder);threshold=1
            setTextColor(palette.text);setHintTextColor(palette.muted)
            contentDescription=text(R.string.browser_bookmarks_folder)
            val folders=try { store.folders() } catch (_:Exception) { emptyList() }
            setAdapter(ArrayAdapter(themedContext,android.R.layout.simple_dropdown_item_1line,folders))
        }
        form.addView(folderInput,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(52)))
        form.addView(OmniNativeUi.label(themedContext,text(R.string.browser_bookmarks_folder_help),12f,palette.secondary))
        val pin=CheckBox(themedContext).apply {
            setText(R.string.browser_bookmarks_pin);isChecked=entry.pinned;minimumHeight=dp(48);setTextColor(palette.text)
        }
        form.addView(pin)
        val editor=builder().setTitle(R.string.browser_bookmarks_edit)
            .setView(ScrollView(themedContext).apply { setBackgroundColor(palette.panel);addView(form) })
            .setPositiveButton(R.string.browser_bookmarks_save,null)
            .setNegativeButton(R.string.browser_bookmarks_cancel,null).create()
        editor.setOwnerActivity(activity)
        editor.setOnShowListener {
            editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address=BrowserUrlPolicy.normalize(url.text.toString())
                if(address==null||!BrowserUrlPolicy.isNetworkUrl(address)) {
                    url.error=text(R.string.browser_bookmarks_invalid_url);return@setOnClickListener
                }
                if(change { store.update(entry.url,address,name.text.toString(),folderInput.text.toString(),pin.isChecked) })editor.dismiss()
            }
        }
        editor.show()
    }

    private fun more(entry:BrowserBookmarkStore.Entry) {
        if(!alive())return
        val labels=intArrayOf(if(entry.pinned)R.string.browser_bookmarks_unpin else R.string.browser_bookmarks_pin,
            R.string.browser_bookmarks_move_up,R.string.browser_bookmarks_move_down,R.string.browser_bookmarks_remove)
        builder().setTitle(entry.title.ifBlank { entry.url })
            .setItems(labels.map(::text).toTypedArray()) { _,which ->
                when(which) {
                    0 -> change { store.update(entry.url,entry.url,entry.title,entry.folder,!entry.pinned) }
                    1,2 -> {
                        val visible=entries.map { it.url }
                        val delta=if(which==1)-1 else 1
                        change {
                            if(!store.move(entry.url,delta,visible))Toast.makeText(activity,
                                if(delta<0)R.string.browser_bookmarks_first else R.string.browser_bookmarks_last,
                                Toast.LENGTH_SHORT).show()
                        }
                    }
                    3 -> builder().setTitle(R.string.browser_bookmarks_remove)
                        .setMessage(activity.getString(R.string.browser_bookmarks_remove_message,entry.title.ifBlank { entry.url }))
                        .setNegativeButton(R.string.browser_bookmarks_cancel,null)
                        .setPositiveButton(R.string.browser_bookmarks_remove_confirm) { _,_ -> change { store.remove(entry.url) } }.show()
                }
            }.show()
    }

    private fun showFolders() {
        if(!alive())return
        val folders=try { store.folders() } catch(problem:Exception) { error(problem);return }
        if(folders.isEmpty()) {
            builder().setTitle(R.string.browser_bookmarks_folder_manager)
                .setMessage(R.string.browser_bookmarks_folder_empty).setPositiveButton(android.R.string.ok,null).show()
            return
        }
        builder().setTitle(R.string.browser_bookmarks_folder_manager)
            .setItems(folders.toTypedArray()) { _,position -> folderActions(folders[position]) }.show()
    }

    private fun folderActions(name:String) {
        if(!alive())return
        builder().setTitle(name).setItems(arrayOf(text(R.string.browser_bookmarks_folder_rename),
            text(R.string.browser_bookmarks_folder_remove))) { _,which ->
            if(which==0) {
                val input=EditText(themedContext).apply {
                    setSingleLine(true);setText(name);contentDescription=text(R.string.browser_bookmarks_folder_label)
                    setTextColor(palette.text);setHintTextColor(palette.muted)
                }
                val holder=LinearLayout(themedContext).apply { setPadding(dp(20),0,dp(20),0);setBackgroundColor(palette.panel);addView(input,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(52))) }
                val rename=builder().setTitle(R.string.browser_bookmarks_folder_rename).setView(holder)
                    .setNegativeButton(R.string.browser_bookmarks_cancel,null).setPositiveButton(R.string.browser_bookmarks_save,null).create()
                rename.setOnShowListener {
                    rename.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val target=input.text.toString().trim()
                        val wasSelected=folder==name
                        if(change { store.renameFolder(name,target) }) {
                            if(wasSelected) { folder=target;refresh() }
                            rename.dismiss()
                        }
                    }
                }
                rename.show()
            } else builder().setTitle(R.string.browser_bookmarks_folder_remove)
                .setMessage(activity.getString(R.string.browser_bookmarks_folder_remove_message,name))
                .setNegativeButton(R.string.browser_bookmarks_cancel,null)
                .setPositiveButton(R.string.browser_bookmarks_remove_confirm) { _,_ -> change { store.deleteFolder(name) } }.show()
        }.show()
    }
}
