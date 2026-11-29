package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.app.Application
import io.github.libxposed.api.XposedInterface
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Add audio controls to the real Settings Apps fragment in the private SubSettings activity. */
internal class NativeAppPlaybackList(
    private val app: Application,
    private val matches: (Activity?) -> Boolean,
) {
    private val strings = app.createPackageContext(BuildConfig.APPLICATION_ID, 0)
    private val modes = AppPlaybackModes(AppPlaybackOps(app))
    private val adapters = WeakHashMap<Any, Unit>()
    private val hooks = mutableListOf<ModernHook.Handle>()
    private var lifecycle: Application.ActivityLifecycleCallbacks? = null
    private val preferences = app.getSharedPreferences(
        "dev.ryuya.oneuihometweaks.audio_list", Context.MODE_PRIVATE,
    )
    private var resumeAdapter: ((Any) -> Unit)? = null
    private var isDialogShowing: ((Any) -> Boolean)? = null

    fun install(loader: ClassLoader) {
        val screen = loader.loadClass("com.android.settings.applications.manageapplications.ManageApplications")
        val adapter = loader.loadClass(ADAPTER)
        val filterConfirm = loader.loadClass(adapter.name + "\$6")
        val holder = loader.loadClass("com.android.settings.applications.manageapplications.ApplicationViewHolder")
        val viewHolder = loader.loadClass("androidx.recyclerview.widget.RecyclerView\$ViewHolder")
        val applicationsState = loader.loadClass("com.android.settingslib.applications.ApplicationsState")
        val entry = loader.loadClass(applicationsState.name + "\$AppEntry")
        val builder = loader.loadClass("androidx.appcompat.app.AlertDialog\$Builder")
        val fragment = loader.loadClass("androidx.fragment.app.Fragment")
        val registry = loader.loadClass("com.android.settings.applications.manageapplications.AppFilterRegistry")
        val activity = fragment.getMethod("getActivity")
        val arguments = fragment.getMethod("getArguments")
        val parent = adapter.field("mManageApplications")
        val apps = screen.field("mApplications")
        val sessionField = adapter.field("mSession")
        val inventoryField = adapter.field("mState")
        val inventoryLock = applicationsState.field("mEntriesMap")
        val sessionFlags = sessionField.type.field("mFlags")
        val menu = screen.field("mOptionsMenu")
        val showPref = adapter.field("mPrefVisible")
        val filter = screen.field("mFilter")
        val filterType = filter.type.field("mFilterType")
        val sort = screen.field("mSortOrder")
        val showSystem = screen.field("mShowSystem")
        val filters = registry.field("mFilters")
        val registryInstance = registry.method("getInstance")
        val sourceAdapter = filterConfirm.field("this\$0")
        val sortDialog = adapter.field("mSortByDialog")
        val itemView = viewHolder.field("itemView")
        val switch = holder.field("mSwitch")
        val label = entry.field("labelDescription")
        val info = entry.field("info")
        val notifyData = adapter.getMethod("notifyDataSetChanged")
        val ids = listOf(
            "search_app_list_menu", "filter_menu", "order_size", "group_filter", "app_list_type", "app_bar",
            "switch_widget", "default_app_settings_layout",
        ).associateWith { name -> app.resources.getIdentifier(name, "id", app.packageName).also { check(it != 0) } }
        val searchId = ids.getValue("search_app_list_menu")
        val filterId = ids.getValue("filter_menu")
        fun marked(value: Any?) = value != null && matches(activity.invoke(value) as? Activity)
        fun markedAdapter(value: Any?) = value != null && adapters.containsKey(value)
        val applyingFilterMenu = ThreadLocal<Boolean>()

        fun skipStorageSizes(value: Any) {
            val session = sessionField.get(value) ?: return
            val inventory = inventoryField.get(value) ?: return
            val lock = inventoryLock.get(inventory) ?: return
            val changed = synchronized(lock) {
                val flags = sessionFlags.getInt(session)
                val updated = flags and REQUEST_STORAGE_SIZES.inv()
                if (updated == flags) false else {
                    sessionFlags.setInt(session, updated)
                    true
                }
            }
            if (changed) HookEntry.log("APP_PLAYBACK_STORAGE_SCAN_SKIPPED")
        }


        val getTitle = screen.method("getTitleResId", Intent::class.java, Bundle::class.java)
        val create = screen.method("onCreate", Bundle::class.java)
        val createView = screen.method("onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java)
        val profilePage = loader.loadClass(PROFILE_FRAGMENT)
        val getFragments = profilePage.method("getFragments")
        val tabsView = profilePage.superclass.method(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val bool = Boolean::class.javaPrimitiveType!!
        val expandBar = loader.loadClass("com.google.android.material.appbar.AppBarLayout")
            .method("setExpanded", bool, bool, bool)
        val createHolder = adapter.method("onCreateViewHolder", ViewGroup::class.java, Int::class.javaPrimitiveType!!)
        val bindSwitch = adapter.method("updateSwitch", holder, entry)
        val setPrefVisible = adapter.method("setUnvisiblePrefs", Boolean::class.javaPrimitiveType!!)
        val updateMenu = screen.method("updateOptionsMenu\$1")
        val menuClick = screen.method("onOptionsItemSelected", MenuItem::class.java)
        val dialogView = builder.method("setView", View::class.java)
        val confirm = filterConfirm.method("onClick", DialogInterface::class.java, Int::class.javaPrimitiveType!!)
        val rowClick = screen.method("onClick", View::class.java)

        around(getTitle) { chain ->
            val intent = chain.args[0] as Intent
            if (isAudioIntent(intent)) 0 else chain.proceed()
        }
        around(getFragments) { chain ->
            val result = chain.proceed()
            if (!marked(chain.thisObject)) return@around result
            val original = result as Array<*>
            val included = original.filter { item -> (arguments.invoke(item) as? Bundle)?.getInt("profile") != 4 }
            if (included.size == original.size || included.isEmpty()) return@around result
            java.lang.reflect.Array.newInstance(fragment, included.size).also { kept ->
                included.forEachIndexed { index, item -> java.lang.reflect.Array.set(kept, index, item) }
            }
        }
        after(tabsView) { call ->
            val target = call.thisObject ?: return@after
            if (!profilePage.isInstance(target) || call.args[2] != null) return@after
            val host = activity.invoke(target) as? Activity ?: return@after
            if (!matches(host)) return@after
            val content = call.getResult() as? View ?: return@after
            content.post {
                if (content.isAttachedToWindow && !host.isFinishing && !host.isDestroyed) {
                    host.findViewById<View>(ids.getValue("app_bar"))?.let { expandBar.invoke(it, true, false, true) }
                }
            }
        }
        after(create) { call ->
            val target = call.thisObject ?: return@after
            if (!marked(target) || call.args[0] != null) return@after
            val savedFilter = FILTERS[preferences.getString("filter", "ALL")] ?: 4
            val entries = filters.get(registryInstance.invoke(null)) as Array<*>
            filter.set(target, entries[savedFilter])
            val savedSort = SORTS[preferences.getString("sort", "NAME")] ?: 0
            sort.setInt(target, savedSort)
            showSystem.setBoolean(target, preferences.getBoolean("system", false))
        }
        after(createView) { call ->
            val target = call.thisObject ?: return@after
            if (!marked(target)) return@after
            val hostAdapter = apps.get(target) ?: return@after
            showPref.setBoolean(hostAdapter, false)
            // This screen exposes name and date sorting, without the storage-size sort.
            skipStorageSizes(hostAdapter)
            adapters[hostAdapter] = Unit
        }
        around(setPrefVisible) { chain ->
            if (markedAdapter(chain.thisObject)) chain.proceed(arrayOf(false)) else chain.proceed()
        }
        after(createHolder) { call ->
            val type = call.args[1] as Int
            if (!markedAdapter(call.thisObject)) return@after
            val row = call.getResult()?.let { itemView.get(it) as? View } ?: return@after
            when (type) {
                4 -> row.findViewById<View>(ids.getValue("default_app_settings_layout"))?.visibility = View.GONE
                5, 9 -> Unit
                else -> row.setTag(ids.getValue("app_list_type"), "switch")
            }
        }
        after(bindSwitch) { call ->
            if (!markedAdapter(call.thisObject)) return@after
            val row = call.args[0] ?: return@after
            val appEntry = call.args[1] ?: return@after
            val button = switch.get(row) as? CompoundButton ?: return@after
            val application = info.get(appEntry) as? ApplicationInfo ?: return@after
            val name = label.get(appEntry) as? CharSequence ?: application.packageName
            button.isClickable = true
            button.isFocusable = true
            modes.bind(button, application, name, strings)
        }
        around(rowClick) { chain ->
            if (!marked(chain.thisObject)) return@around chain.proceed()
            val row = chain.args[0] as View
            val button = sequenceOf(
                row.findViewById<CompoundButton>(android.R.id.switch_widget),
                row.findViewById<CompoundButton>(ids.getValue("switch_widget")),
            ).filterNotNull().firstOrNull { it.isShown && it.isEnabled }
            button?.performClick()
            null
        }
        after(updateMenu) { call ->
            val target = call.thisObject ?: return@after
            if (!marked(target)) return@after
            val options = menu.get(target) as? Menu ?: return@after
            for (index in 0 until options.size()) {
                val item = options.getItem(index)
                if (item.itemId != searchId && item.itemId != filterId) item.isVisible = false
            }
        }
        around(menuClick) { chain ->
            if (!marked(chain.thisObject)) return@around chain.proceed()
            when ((chain.args[0] as MenuItem).itemId) {
                searchId -> chain.proceed()
                filterId -> {
                    applyingFilterMenu.set(true)
                    try { chain.proceed() } finally { applyingFilterMenu.remove() }
                }
                else -> true
            }
        }
        around(dialogView) { chain ->
            if (applyingFilterMenu.get() == true) {
                val view = chain.args[0] as View
                if (view.findViewById<View>(ids.getValue("group_filter")) != null) {
                    view.findViewById<View>(ids.getValue("order_size"))?.visibility = View.GONE
                }
            }
            chain.proceed()
        }
        after(confirm) { call ->
            val target = call.thisObject?.let(sourceAdapter::get) ?: return@after
            if (!markedAdapter(target)) return@after
            val owner = parent.get(target)
            val selectedFilter = filterType.getInt(filter.get(owner))
            val selectedSort = sort.getInt(owner)
            preferences.edit()
                .putString("filter", FILTERS.entries.firstOrNull { it.value == selectedFilter }?.key ?: "ALL")
                .putString("sort", SORTS.entries.firstOrNull { it.value == selectedSort }?.key ?: "NAME")
                .putBoolean("system", showSystem.getBoolean(owner)).apply()
        }
        listOf(getTitle, getFragments, tabsView, create, createView, createHolder, bindSwitch, setPrefVisible,
            rowClick, updateMenu, menuClick, dialogView, confirm).forEach(ModernHook::deoptimize)
        // These callers can inline the small view/title methods on the stock firmware.
        listOf(
            adapter.method("onBindViewHolder", viewHolder, Int::class.javaPrimitiveType!!),
            screen.method("onPrepareOptionsMenu", Menu::class.java),
        ).forEach(ModernHook::deoptimize)

        isDialogShowing = { value -> (sortDialog.get(value) as? Dialog)?.isShowing == true }
        resumeAdapter = { value ->
            if (adapter.isInstance(value) && marked(parent.get(value))) {
                skipStorageSizes(value)
                adapters[value] = Unit
                notifyData.invoke(value)
            }
        }
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) { if (matches(activity)) modes.refresh() }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(lifecycle)
        this.lifecycle = lifecycle
    }

    fun readyForHotReload(): Boolean =
        modes.readyForHotReload() && adapters.keys.none { isDialogShowing?.invoke(it) == true }

    fun liveState(): List<WeakReference<Any>> = adapters.keys.map(::WeakReference)

    fun reattach(value: Any?) {
        if (value != null) resumeAdapter?.invoke(value)
    }

    fun close() {
        hooks.asReversed().forEach(ModernHook.Handle::unhook)
        hooks.clear()
        lifecycle?.let(app::unregisterActivityLifecycleCallbacks)
        lifecycle = null
        modes.close()
        adapters.clear()
        resumeAdapter = null
        isDialogShowing = null
    }

    private fun Class<*>.method(name: String, vararg params: Class<*>) =
        getDeclaredMethod(name, *params).apply { isAccessible = true }

    private fun Class<*>.field(name: String) = getDeclaredField(name).apply { isAccessible = true }

    private fun around(method: Method, action: (XposedInterface.Chain) -> Any?) {
        hooks += ModernHook.aroundMethod(method, ModernHook.Around(action))
    }

    private fun after(method: Method, action: (ModernHook.Param) -> Unit) {
        hooks += ModernHook.hookMethod(method, object : ModernHook.Callback() {
            override fun afterHookedMethod(param: ModernHook.Param) {
                if (!param.hasThrowable()) action(param)
            }
        })
    }

    companion object {
        const val ADAPTER = "com.android.settings.applications.manageapplications.ManageApplications\$ApplicationsAdapter"
        const val PROFILE_FRAGMENT = "com.android.settings.dashboard.profileselector.ProfileSelectManageApplications"
        const val SHOW_FRAGMENT = ":settings:show_fragment"
        const val KEY = "oneui_mods_app_playback"
        const val SUB_SETTINGS = "com.android.settings.SubSettings"

        fun isAudioIntent(intent: Intent): Boolean =
            intent.component?.className == SUB_SETTINGS && intent.getBooleanExtra(KEY, false) &&
                intent.getStringExtra(SHOW_FRAGMENT) == PROFILE_FRAGMENT

        private const val REQUEST_STORAGE_SIZES = 4
        private val FILTERS = mapOf("ALL" to 4, "ENABLED" to 5, "DISABLED" to 7, "INSTALLED" to 31)
        private val SORTS = mapOf("NAME" to 0, "LAST_USED" to 2, "LAST_UPDATED" to 3)
    }
}
