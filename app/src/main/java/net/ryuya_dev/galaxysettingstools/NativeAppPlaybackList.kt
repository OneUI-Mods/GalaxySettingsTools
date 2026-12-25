package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import io.github.libxposed.api.XposedInterface
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotPairs
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** 専用の SubSettings 内で標準のアプリ一覧に音声再生の設定を追加する。 */
internal class NativeAppPlaybackList(
    private val app: Application,
    private val matches: (Activity?) -> Boolean,
) {
    private val strings = app.createPackageContext(BuildConfig.APPLICATION_ID, 0)
    private val modes = AppPlaybackModes(AppPlaybackOps(app))
    private val adapters = WeakHashMap<Any, Unit>()
    private val headerRows = WeakHashMap<View, WeakReference<Any>>()
    private val headerCards = WeakHashMap<View, WeakReference<View.OnClickListener>>()
    private var closed = false
    private val hooks = mutableListOf<ModernHook.Handle>()
    private var lifecycle: Application.ActivityLifecycleCallbacks? = null
    private val preferences = app.getSharedPreferences(
        "net.ryuya_dev.oneuihometweaks.audio_list", Context.MODE_PRIVATE,
    )
    private var resumeAdapter: ((Any) -> Unit)? = null
    private var isDialogShowing: ((Any) -> Boolean)? = null
    private var confirmDialog: WeakReference<Dialog>? = null

    fun install(loader: ClassLoader) {
        val dex = SettingsDexResolvers.resolveSoundPlaybackList(app)
        val screen = loader.loadClass("com.android.settings.applications.manageapplications.ManageApplications")
        val adapter = loader.loadClass(ADAPTER)
        val filterConfirm = loader.loadClass(dex?.filterConfirmClass ?: (adapter.name + "\$6"))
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
        val storage = AppListStorageRequests(loader, adapter)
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
        // mItemViewType は ApplicationViewHolder ではなく基底の RecyclerView.ViewHolder に宣言されている。
        val itemViewTypeField = runCatching { viewHolder.field("mItemViewType") }.getOrNull()
        val getItemViewType = runCatching { viewHolder.getMethod("getItemViewType") }.getOrNull()
        check(itemViewTypeField != null || getItemViewType != null)
        val switch = holder.field("mSwitch")
        val label = entry.field("labelDescription")
        val info = entry.field("info")
        val entriesField = adapter.field("mEntries")
        val originalEntriesField = runCatching { adapter.field("mOriginalEntries") }.getOrNull()
        val notifyData = adapter.getMethod("notifyDataSetChanged")
        val ids = listOf(
            "search_app_list_menu", "filter_menu", "order_size", "group_filter", "app_list_type", "app_bar",
            "switch_widget", "default_app_settings_layout", "default_app_settings", "default_app_settings_title",
        ).associateWith { name -> app.resources.getIdentifier(name, "id", app.packageName).also { check(it != 0) } }
        val searchId = ids.getValue("search_app_list_menu")
        val filterId = ids.getValue("filter_menu")
        val defaultLayoutId = ids.getValue("default_app_settings_layout")
        val defaultCardId = ids.getValue("default_app_settings")
        val defaultTitleId = ids.getValue("default_app_settings_title")
        fun marked(value: Any?) = value != null && matches(activity.invoke(value) as? Activity)
        fun markedAdapter(value: Any?) = value != null && adapters.containsKey(value)
        val applyingFilterMenu = ThreadLocal<Boolean>()

        fun collectApps(adapterObj: Any): List<ApplicationInfo> {
            val raw = (originalEntriesField?.get(adapterObj) as? List<*>)
                ?.takeIf { it.isNotEmpty() }
                ?: (entriesField.get(adapterObj) as? List<*>)
                ?: return emptyList()
            val result = ArrayList<ApplicationInfo>(raw.size)
            for (item in raw) {
                if (item == null) continue
                val ai = info.get(item) as? ApplicationInfo ?: continue
                result.add(ai)
            }
            return result
        }

        fun ensureSummaryView(titleView: TextView): TextView? {
            val container = titleView.parent as? LinearLayout ?: return null
            val existing = container.findViewWithTag<TextView>(SUMMARY_TAG)
            if (existing != null) return existing
            val summary = TextView(titleView.context).apply {
                tag = SUMMARY_TAG
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                val typed = TypedValue()
                if (context.theme.resolveAttribute(android.R.attr.textColorSecondary, typed, true)) {
                    if (typed.resourceId != 0) setTextColor(context.getColorStateList(typed.resourceId))
                    else setTextColor(typed.data)
                }
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics,
                    ).toInt()
                }
                layoutParams = lp
            }
            container.addView(summary)
            return summary
        }

        fun renderEnableAllHeader(rowView: View, adapterObj: Any) {
            val container = rowView.findViewById<View>(defaultLayoutId) ?: return
            val card = rowView.findViewById<View>(defaultCardId) ?: return
            val titleView = rowView.findViewById<TextView>(defaultTitleId) ?: return
            val allApps = collectApps(adapterObj)
            container.visibility = if (allApps.isEmpty()) View.GONE else View.VISIBLE
            titleView.text = strings.getText(R.string.app_playback_enable_all)
            val summaryView = ensureSummaryView(titleView)
            val mutedCount = modes.enableTargets(allApps).size
            val busy = modes.isBulkWriting()
            summaryView?.text = when {
                busy -> strings.getText(R.string.app_playback_enabling_all)
                mutedCount > 0 -> strings.getString(R.string.app_playback_muted_count, mutedCount)
                else -> strings.getText(R.string.app_playback_all_enabled)
            }
            card.isEnabled = !busy
            card.alpha = if (busy) 0.5f else 1.0f
            val adapterRef = WeakReference(adapterObj)
            val listener = View.OnClickListener {
                if (closed || modes.isBulkWriting()) return@OnClickListener
                val currentAdapter = adapterRef.get() ?: return@OnClickListener
                val hostActivity = parent.get(currentAdapter)?.let { activity.invoke(it) as? Activity } ?: return@OnClickListener
                if (hostActivity.isFinishing || hostActivity.isDestroyed) return@OnClickListener
                val currentApps = collectApps(currentAdapter)
                if (currentApps.isEmpty()) return@OnClickListener
                val targets = modes.enableTargets(currentApps)
                val muted = targets.size
                if (muted == 0) {
                    Toast.makeText(hostActivity, strings.getText(R.string.app_playback_all_already_enabled), Toast.LENGTH_SHORT).show()
                    return@OnClickListener
                }
                runCatching {
                    // SecSettings 側の AppCompat AlertDialog.Builder は R8 で CharSequence 版メソッドが削除されうるため、
                    // フレームワーク標準の AlertDialog.Builder を hostActivity の One UI テーマで表示する。
                    val shown = AlertDialog.Builder(hostActivity)
                        .setTitle(strings.getText(R.string.app_playback_enable_all))
                        .setMessage(strings.getString(R.string.app_playback_enable_all_confirm, muted))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(strings.getText(R.string.app_playback_enable_all_action)) { _, _ ->
                            modes.enableAll(targets) { result ->
                                if (hostActivity.isFinishing || hostActivity.isDestroyed) return@enableAll
                                val toastText = when {
                                    result.failedCount > 0 -> strings.getString(
                                        R.string.app_playback_enable_all_partial,
                                        result.enabledCount,
                                        result.failedCount,
                                    )
                                    result.enabledCount > 0 -> strings.getString(
                                        R.string.app_playback_enable_all_done,
                                        result.enabledCount,
                                    )
                                    else -> strings.getText(R.string.app_playback_all_already_enabled)
                                }
                                Toast.makeText(hostActivity, toastText, Toast.LENGTH_SHORT).show()
                            }
                        }
                        .show()
                    confirmDialog = WeakReference(shown)
                }.onFailure {
                    HookEntry.log("APP_PLAYBACK_BULK_DIALOG ${it.javaClass.simpleName}: ${it.message}")
                }
            }
            headerCards[card] = WeakReference(listener)
            card.setOnClickListener(listener)
        }

        modes.onStateChanged = {
            headerRows.snapshotPairs().forEach { (rowView, adapterObj) ->
                if (!closed && rowView.isAttachedToWindow) {
                    runCatching { adapterObj.get()?.let { renderEnableAllHeader(rowView, it) } }
                        .onFailure { HookEntry.log("APP_PLAYBACK_HEADER ${it.javaClass.simpleName}") }
                }
            }
        }

        fun skipStorageSizes(value: Any) {
            if (storage.setRequested(value, false) == true) HookEntry.log("APP_PLAYBACK_STORAGE_SCAN_SKIPPED")
        }

        val getTitle = screen.method("getTitleResId", Intent::class.java, Bundle::class.java)
        val create = screen.method("onCreate", Bundle::class.java)
        val createView = screen.method("onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java)
        val profilePage = loader.loadClass(PROFILE_FRAGMENT)
        val getFragments = profilePage.method("getFragments")
        val tabsView = requireNotNull(profilePage.superclass).method(
            "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        )
        val bool = Boolean::class.javaPrimitiveType!!
        val expandBar = runCatching {
            loader.loadClass("com.google.android.material.appbar.AppBarLayout").method("setExpanded", bool, bool, bool)
        }.getOrNull()
        val createHolder = adapter.method("onCreateViewHolder", ViewGroup::class.java, Int::class.javaPrimitiveType!!)
        val bindHolder = adapter.method("onBindViewHolder", viewHolder, Int::class.javaPrimitiveType!!)
        val rebuildComplete = adapter.method("onRebuildComplete", java.util.ArrayList::class.java)
        val bindSwitch = adapter.method("updateSwitch", holder, entry)
        val setPrefVisible = adapter.method("setUnvisiblePrefs", Boolean::class.javaPrimitiveType!!)
        val updateMenu = screen.method(dex?.updateOptionsMenuMethod ?: "updateOptionsMenu\$1")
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
            if (expandBar == null) return@after
            content.post {
                if (!closed && content.isAttachedToWindow && !host.isFinishing && !host.isDestroyed) {
                    runCatching {
                        host.findViewById<View>(ids.getValue("app_bar"))?.let { expandBar.invoke(it, true, false, true) }
                    }.onFailure { HookEntry.log("APP_PLAYBACK_EXPAND_SKIPPED ${it.javaClass.simpleName}") }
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
            // この画面では名前順と日付順のみを提供し、ストレージ使用量順は除外する。
            skipStorageSizes(hostAdapter)
            adapters[hostAdapter] = Unit
            val existingApps = collectApps(hostAdapter)
            if (existingApps.isNotEmpty()) modes.preload(existingApps)
        }
        around(setPrefVisible) { chain ->
            if (markedAdapter(chain.thisObject)) chain.proceed(arrayOf(false)) else chain.proceed()
        }
        after(rebuildComplete) { call ->
            val targetAdapter = call.thisObject ?: return@after
            if (!markedAdapter(targetAdapter)) return@after
            val allApps = collectApps(targetAdapter)
            if (allApps.isNotEmpty()) modes.preload(allApps)
            headerRows.snapshotPairs().forEach { (rowView, adapterObj) ->
                if (adapterObj.get() === targetAdapter && rowView.isAttachedToWindow) {
                    renderEnableAllHeader(rowView, targetAdapter)
                }
            }
        }
        after(createHolder) { call ->
            val type = call.args[1] as Int
            val targetAdapter = call.thisObject ?: return@after
            if (!markedAdapter(targetAdapter)) return@after
            val row = call.getResult()?.let { itemView.get(it) as? View } ?: return@after
            when (type) {
                4 -> {
                    headerRows[row] = WeakReference(targetAdapter)
                    renderEnableAllHeader(row, targetAdapter)
                }
                5, 9 -> Unit
                else -> row.setTag(ids.getValue("app_list_type"), "switch")
            }
        }
        after(bindHolder) { call ->
            val targetAdapter = call.thisObject ?: return@after
            if (!markedAdapter(targetAdapter)) return@after
            val vh = call.args[0] ?: return@after
            val viewType = itemViewTypeField?.getInt(vh) ?: (getItemViewType?.invoke(vh) as? Int)
            if (holder.isInstance(vh) && viewType == 4) {
                val row = itemView.get(vh) as? View ?: return@after
                headerRows[row] = WeakReference(targetAdapter)
                renderEnableAllHeader(row, targetAdapter)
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
        listOf(getTitle, getFragments, tabsView, create, createView, createHolder, bindHolder, rebuildComplete,
            bindSwitch, setPrefVisible, rowClick, updateMenu, menuClick, dialogView, confirm).forEach(ModernHook::deoptimize)
        // 標準ファームウェアではビューやタイトルを扱う短いメソッドが呼び出し元にインライン化される場合がある。
        listOf(
            screen.method("onPrepareOptionsMenu", Menu::class.java),
        ).forEach(ModernHook::deoptimize)

        isDialogShowing = { value ->
            (sortDialog.get(value) as? Dialog)?.isShowing == true ||
                confirmDialog?.get()?.isShowing == true
        }
        resumeAdapter = { value ->
            if (adapter.isInstance(value) && marked(parent.get(value))) {
                skipStorageSizes(value)
                adapters[value] = Unit
                val allApps = collectApps(value)
                if (allApps.isNotEmpty()) modes.preload(allApps)
                notifyData.invoke(value)
            }
        }
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) {
                if (matches(activity)) {
                    val allApps = adapters.snapshotKeys().flatMap(::collectApps)
                    modes.refresh(allApps)
                }
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(lifecycle)
        this.lifecycle = lifecycle
    }

    fun readyForHotReload(): Boolean =
        modes.readyForHotReload() && adapters.snapshotKeys().none { isDialogShowing?.invoke(it) == true }

    fun liveState(): List<WeakReference<Any>> = adapters.snapshotKeys().map(::WeakReference)

    fun reattach(value: Any?) {
        if (value != null) resumeAdapter?.invoke(value)
    }

    fun close() {
        closed = true
        headerCards.snapshotPairs().forEach { (card, listener) ->
            if (listener.get() != null) card.setOnClickListener(null)
        }
        headerCards.clear()
        hooks.asReversed().forEach { runCatching { it.unhook() } }
        hooks.clear()
        lifecycle?.let(app::unregisterActivityLifecycleCallbacks)
        lifecycle = null
        modes.close()
        headerRows.clear()
        adapters.clear()
        confirmDialog = null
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

        private val FILTERS = mapOf("ALL" to 4, "ENABLED" to 5, "DISABLED" to 7, "INSTALLED" to 31)
        private val SORTS = mapOf("NAME" to 0, "LAST_USED" to 2, "LAST_UPDATED" to 3)
        private const val SUMMARY_TAG = "oneui_mods_enable_all_summary"
    }
}
