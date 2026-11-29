package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CompoundButton
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import java.lang.reflect.Proxy

internal data class AppPlaybackOptions(
    val filter: Filter = Filter.ALL,
    val sort: Sort = Sort.NAME,
    val showSystem: Boolean = false,
) {
    enum class Filter { ALL, INSTALLED, ENABLED, DISABLED }
    enum class Sort { NAME, LAST_USED, LAST_UPDATED }
}

/** Host menu and dialog resources also used in Settings > Apps. */
internal class AppPlaybackOptionsMenu(
    private val activity: Activity,
    private val selected: () -> AppPlaybackOptions,
    private val save: (AppPlaybackOptions) -> Unit,
    private val query: () -> String,
    private val updateQuery: (String) -> Unit,
) {
    private val itemId = id("filter_menu")
    private val searchId = id("search_app_list_menu")
    private val loader = activity.classLoader
    private val providerType = loader.loadClass("androidx.core.view.MenuProvider")
    private val builderType = loader.loadClass("androidx.appcompat.app.AlertDialog\$Builder")
    private var searchItem: MenuItem? = null
    private var dialog: Dialog? = null
    private val provider = Proxy.newProxyInstance(loader, arrayOf(providerType)) { proxy, method, args ->
        when (method.name) {
            "onCreateMenu" -> {
                val menu = args?.firstOrNull() as Menu
                val inflater = args[1] as MenuInflater
                if (menu.findItem(itemId) == null) addNativeActions(menu, inflater)
                null
            }
            "onMenuItemSelected" -> {
                val item = args?.firstOrNull() as? MenuItem
                if (item?.itemId != itemId) false else {
                    runCatching(::show).onFailure { HookEntry.log("APP_PLAYBACK_OPTIONS ${it.javaClass.simpleName}: ${it.message}") }
                    true
                }
            }
            "equals" -> proxy === args?.firstOrNull()
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "AppPlaybackOptionsMenu"
            else -> null
        }
    }

    fun attach() {
        activity.javaClass.getMethod("addMenuProvider", providerType).invoke(activity, provider)
    }

    fun close() {
        searchItem?.setOnActionExpandListener(null)
        searchItem = null
        dialog?.dismiss()
        dialog = null
        activity.javaClass.getMethod("removeMenuProvider", providerType).invoke(activity, provider)
    }

    private fun addNativeActions(menu: Menu, inflater: MenuInflater) {
        val previous = (0 until menu.size()).mapTo(HashSet()) { menu.getItem(it).itemId }
        inflater.inflate(id("sec_manage_apps", "menu"), menu)
        val unrelated = (0 until menu.size()).map { menu.getItem(it).itemId }
            .filter { it != itemId && it != searchId && it !in previous }
        unrelated.forEach(menu::removeItem)
        val action = checkNotNull(menu.findItem(searchId))
        val search = checkNotNull(action.actionView)
        val listenerType = loader.loadClass("androidx.appcompat.widget.SearchView\$OnQueryTextListener")
        val listener = Proxy.newProxyInstance(loader, arrayOf(listenerType)) { proxy, method, args ->
            when (method.name) {
                "onQueryTextChange", "onQueryTextSubmit" -> {
                    updateQuery(args?.firstOrNull()?.toString().orEmpty())
                    true
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "Audio app search"
                else -> null
            }
        }
        search.javaClass.getField("mOnQueryChangeListener").set(search, listener)
        search.javaClass.getMethod("setQueryHint", CharSequence::class.java)
            .invoke(search, text("sec_app_search_title"))
        action.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
        action.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                setExpanded(false)
                return true
            }
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                updateQuery("")
                return true
            }
        })
        searchItem = action
        val previousQuery = query()
        if (previousQuery.isNotEmpty()) {
            // Wait for the toolbar to attach the expanded action view.
            search.post {
                if (searchItem === action && action.expandActionView()) {
                    search.javaClass.getMethod("setQuery", CharSequence::class.java, Boolean::class.javaPrimitiveType)
                        .invoke(search, previousQuery, false)
                }
            }
        }
    }

    fun setExpanded(expanded: Boolean) {
        runCatching {
            val bar = activity.findViewById<View>(id("app_bar"))
            val bool = Boolean::class.javaPrimitiveType
            bar?.javaClass?.getMethod("setExpanded", bool, bool, bool)?.invoke(bar, expanded, false, true)
        }.onFailure { HookEntry.log("APP_PLAYBACK_APPBAR ${it.javaClass.simpleName}") }
    }

    fun showing(): Boolean = dialog?.isShowing == true

    private fun show() {
        if (showing()) return
        val body = activity.layoutInflater.inflate(id("sec_filter_order_dialog", "layout"), null)
        val filter = body.findViewById<RadioGroup>(id("group_filter"))
        val sort = body.findViewById<RadioGroup>(id("group_order"))
        val current = selected()
        val filters = buttonIds(body, listOf(
            "filter_all" to "sec_all_text_app",
            "filter_installed_by_user" to "sec_installed_by_user",
            "filter_enable" to "sec_enable_text_app",
            "filter_disable" to "sec_disable_text_app",
        ))
        val sorts = buttonIds(body, listOf(
            "order_name" to "sec_sort_by_name",
            "order_last_used" to "sec_sort_by_last_used",
            "order_last_updated" to "sec_sort_by_last_updated",
        ))
        filter.check(filters[current.filter.ordinal])
        body.findViewById<View>(id("order_size")).visibility = View.GONE
        sort.check(sorts[current.sort.ordinal])
        val system = body.findViewById<CompoundButton>(id("dialog_switch"))
        system.isChecked = current.showSystem
        body.findViewById<View>(id("dialog_switch_section")).apply {
            visibility = View.VISIBLE
            contentDescription = text("sec_menu_show_system")
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name
                    info.isCheckable = true
                    info.isChecked = system.isChecked
                }
            }
            setOnClickListener { system.isChecked = !system.isChecked }
        }
        val builder = builderType.getConstructor(Context::class.java).newInstance(activity)
        builderType.getMethod("setTitle", Int::class.javaPrimitiveType)
            .invoke(builder, id("sec_filter_and_sort_by", "string"))
        builderType.getMethod("setView", View::class.java).invoke(builder, body)
        val confirm = DialogInterface.OnClickListener { _, _ ->
            val picked = AppPlaybackOptions(
                AppPlaybackOptions.Filter.entries.getOrElse(filters.indexOf(filter.checkedRadioButtonId)) { current.filter },
                AppPlaybackOptions.Sort.entries.getOrElse(sorts.indexOf(sort.checkedRadioButtonId)) { current.sort },
                system.isChecked,
            )
            save(picked)
        }
        builderType.getMethod("setPositiveButton", Int::class.javaPrimitiveType, DialogInterface.OnClickListener::class.java)
            .invoke(builder, id("okay", "string"), confirm)
        dialog = (builderType.getMethod("create").invoke(builder) as Dialog).also {
            runCatching { it.javaClass.getMethod("seslSetBackgroundBlurEnabled").invoke(it) }
            it.setOnDismissListener { dialog = null }
            it.show()
        }
    }

    private fun buttonIds(body: View, labelById: List<Pair<String, String>>): List<Int> =
        labelById.map { (button, label) ->
            id(button).also { body.findViewById<RadioButton>(it).text = text(label) }
        }

    private fun text(name: String): CharSequence = activity.getText(id(name, "string"))
    private fun id(name: String, type: String = "id"): Int =
        activity.resources.getIdentifier(name, type, activity.packageName).also { check(it != 0) }
}
