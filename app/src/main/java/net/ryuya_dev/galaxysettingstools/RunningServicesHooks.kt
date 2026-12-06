package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.text.BidiFormatter
import android.text.format.Formatter
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.math.roundToInt
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers

/**
 * 開発者向けオプション「実行中のサービス」画面の 2 つの不具合を修正するフック。
 * 1. メモリ集計の不整合（Cached と背景 PSS の二重計上・負値・一覧合計とのズレ）を
 *    /proc/meminfo の MemTotal / MemAvailable と表示中リストの合計 PSS に基づく一貫した値へ補正。
 * 2. One UI の拡張 AppBarLayout と Edge-to-Edge 下部インセット未適用により
 *    ListView の末尾までスクロールしきれない不具合を修正。
 */
internal class RunningServicesHooks {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableListOf<ModernHook.Handle>()
    @Volatile private var app: Application? = null
    @Volatile private var enabled = true
    private var observer: ContentObserver? = null

    fun install(hostApp: Application, loader: ClassLoader) {
        app = hostApp
        enabled = ConfigProvider.runningServicesFixEnabled(hostApp)
        registerObserver(hostApp)

        val dex = SettingsDexResolvers.resolveRunningServices(hostApp)
        val fragmentClass = runCatching {
            loader.loadClass(dex?.runningServicesClass ?: DEFAULT_RUNNING_SERVICES_CLASS)
        }.getOrNull()
        val processesViewClass = runCatching {
            loader.loadClass(dex?.runningProcessesViewClass ?: DEFAULT_RUNNING_PROCESSES_VIEW_CLASS)
        }.getOrNull()
        val baseActivityClass = runCatching {
            loader.loadClass(dex?.baseActivityClass ?: DEFAULT_BASE_ACTIVITY_CLASS)
        }.getOrNull()
        val disableAppBarMethodName = dex?.disableExtendedAppBarMethod ?: "disableExtendedAppBar"
        val refreshUiMethodName = dex?.refreshUiMethod ?: "refreshUi"

        if (fragmentClass != null) {
            hookFragmentScroll(fragmentClass, baseActivityClass, disableAppBarMethodName)
        } else {
            HookEntry.log("RUNNING_SERVICES_FRAGMENT_UNAVAILABLE")
        }

        if (processesViewClass != null) {
            hookMemoryRefresh(processesViewClass, refreshUiMethodName)
        } else {
            HookEntry.log("RUNNING_SERVICES_VIEW_UNAVAILABLE")
        }

        HookEntry.log("RUNNING_SERVICES_HOOK_READY hooks=${hooks.size} enabled=$enabled")
    }

    private fun hookFragmentScroll(
        fragmentClass: Class<*>,
        baseActivityClass: Class<*>?,
        disableAppBarMethodName: String,
    ) {
        val processesViewField = findFieldInHierarchy(fragmentClass, "mRunningProcessesView")
        val getActivityMethod = findMethodInHierarchy(fragmentClass, "getActivity")
        val disableAppBarMethod = baseActivityClass?.let {
            findMethodInHierarchy(it, disableAppBarMethodName, Boolean::class.javaPrimitiveType!!)
        }
        val appBarField = baseActivityClass?.let { findFieldInHierarchy(it, "mAppBarLayout") }

        val onResume = findMethodInHierarchy(fragmentClass, "onResume")
        if (onResume != null) {
            hooks += ModernHook.hookMethod(onResume, object : ModernHook.Callback() {
                override fun afterHookedMethod(param: ModernHook.Param) {
                    if (!enabled || param.hasThrowable()) return
                    val fragment = param.thisObject ?: return
                    if (!fragmentClass.isInstance(fragment)) return
                    runCatching {
                        applyScrollFix(
                            fragment = fragment,
                            processesViewField = processesViewField,
                            getActivityMethod = getActivityMethod,
                            baseActivityClass = baseActivityClass,
                            disableAppBarMethod = disableAppBarMethod,
                            appBarField = appBarField,
                        )
                    }.onFailure {
                        Log.w(TAG, "RunningServices scroll fix skipped: ${it.javaClass.simpleName}")
                    }
                }
            })
        }

        val onDestroyView = findMethodInHierarchy(fragmentClass, "onDestroyView")
        if (onDestroyView != null && baseActivityClass != null && disableAppBarMethod != null) {
            hooks += ModernHook.hookMethod(onDestroyView, object : ModernHook.Callback() {
                override fun beforeHookedMethod(param: ModernHook.Param) {
                    val fragment = param.thisObject ?: return
                    if (!fragmentClass.isInstance(fragment)) return
                    runCatching {
                        val activity = getActivityMethod?.invoke(fragment) as? Activity ?: return@runCatching
                        if (baseActivityClass.isInstance(activity)) {
                            disableAppBarMethod.invoke(activity, false)
                        }
                    }
                }
            })
        }
    }

    /** 拡張 AppBar の押し出しを解消し、ListView にナビバー＋幾何オーバーハング分の下部余白を適用する。 */
    private fun applyScrollFix(
        fragment: Any,
        processesViewField: Field?,
        getActivityMethod: Method?,
        baseActivityClass: Class<*>?,
        disableAppBarMethod: Method?,
        appBarField: Field?,
    ) {
        val activity = getActivityMethod?.invoke(fragment) as? Activity
        if (activity != null && baseActivityClass != null && baseActivityClass.isInstance(activity)) {
            runCatching { disableAppBarMethod?.invoke(activity, true) }
            runCatching {
                val appBar = appBarField?.get(activity)
                if (appBar != null) {
                    val setExpanded2 = findMethodInHierarchy(
                        appBar.javaClass,
                        "setExpanded",
                        Boolean::class.javaPrimitiveType!!,
                        Boolean::class.javaPrimitiveType!!,
                    )
                    if (setExpanded2 != null) {
                        setExpanded2.invoke(appBar, false, false)
                    } else {
                        findMethodInHierarchy(appBar.javaClass, "setExpanded", Boolean::class.javaPrimitiveType!!)
                            ?.invoke(appBar, false)
                    }
                }
            }
        }

        val processesView = processesViewField?.get(fragment) as? ViewGroup ?: return
        val listView = findFieldInHierarchy(processesView.javaClass, "mListView")?.get(processesView) as? ListView
            ?: processesView.findViewById(android.R.id.list)
            ?: return

        processesView.clipToPadding = false
        (listView.parent as? ViewGroup)?.clipToPadding = false
        listView.clipToPadding = false
        listView.isNestedScrollingEnabled = true

        val updatePadding = {
            applyBottomPadding(listView)
        }

        if (listView.getTag(TAG_SCROLL_WIRED) != true) {
            listView.setTag(TAG_SCROLL_WIRED, true)
            listView.setOnApplyWindowInsetsListener { view, insets ->
                applyBottomPadding(view as ListView, insets)
                insets
            }
            listView.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                if (enabled) applyBottomPadding(view as ListView)
            }
        }

        listView.requestApplyInsets()
        listView.post(updatePadding)
    }

    private fun applyBottomPadding(listView: ListView, explicitInsets: WindowInsets? = null) {
        val insets = explicitInsets ?: listView.rootWindowInsets
        val systemBottom = insets?.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )?.bottom ?: 0

        // CoordinatorLayout 等によって ListView の下端が画面外へ押し出されている場合も吸収する。
        val rootHeight = listView.rootView?.height ?: 0
        var overhang = 0
        if (rootHeight > 0 && listView.height > 0 && listView.isAttachedToWindow) {
            val location = IntArray(2)
            listView.getLocationInWindow(location)
            val listBottomInWindow = location[1] + listView.height
            overhang = (listBottomInWindow - rootHeight).coerceAtLeast(0)
        }

        val extraBottom = (EXTRA_BOTTOM_DP * listView.resources.displayMetrics.density).roundToInt()
        val desiredBottom = systemBottom + overhang + extraBottom
        if (listView.paddingBottom != desiredBottom) {
            listView.setPadding(
                listView.paddingLeft,
                listView.paddingTop,
                listView.paddingRight,
                desiredBottom,
            )
        }
    }

    private fun hookMemoryRefresh(processesViewClass: Class<*>, refreshUiMethodName: String) {
        val refreshUi = findMethodInHierarchy(
            processesViewClass,
            refreshUiMethodName,
            Boolean::class.javaPrimitiveType!!,
        ) ?: return

        val stateField = findFieldInHierarchy(processesViewClass, "mState") ?: return
        val adapterField = findFieldInHierarchy(processesViewClass, "mAdapter") ?: return
        val headerField = findFieldInHierarchy(processesViewClass, "mHeader")
        val colorBarField = findFieldInHierarchy(processesViewClass, "mColorBar") ?: return
        val fgTextField = findFieldInHierarchy(processesViewClass, "mForegroundProcessText") ?: return
        val appsTextField = findFieldInHierarchy(processesViewClass, "mAppsProcessText") ?: return
        val bgTextField = findFieldInHierarchy(processesViewClass, "mBackgroundProcessText") ?: return
        val curTotalField = findFieldInHierarchy(processesViewClass, "mCurTotalRam")
        val curHighField = findFieldInHierarchy(processesViewClass, "mCurHighRam")
        val curMedField = findFieldInHierarchy(processesViewClass, "mCurMedRam")
        val curLowField = findFieldInHierarchy(processesViewClass, "mCurLowRam")

        hooks += ModernHook.hookMethod(refreshUi, object : ModernHook.Callback() {
            override fun afterHookedMethod(param: ModernHook.Param) {
                if (!enabled || param.hasThrowable()) return
                val view = param.thisObject as? View ?: return
                if (!processesViewClass.isInstance(view)) return
                runCatching {
                    reconcileMemoryHeader(
                        view = view,
                        stateField = stateField,
                        adapterField = adapterField,
                        headerField = headerField,
                        colorBarField = colorBarField,
                        fgTextField = fgTextField,
                        appsTextField = appsTextField,
                        bgTextField = bgTextField,
                        curTotalField = curTotalField,
                        curHighField = curHighField,
                        curMedField = curMedField,
                        curLowField = curLowField,
                    )
                }.onFailure {
                    Log.w(TAG, "RunningServices memory reconcile skipped: ${it.javaClass.simpleName}")
                }
            }
        })
    }

    /** /proc/meminfo と表示中アダプター項目の合計 PSS から整合性のあるヘッダー表示へ更新する。 */
    private fun reconcileMemoryHeader(
        view: View,
        stateField: Field,
        adapterField: Field,
        headerField: Field?,
        colorBarField: Field,
        fgTextField: Field,
        appsTextField: Field,
        bgTextField: Field,
        curTotalField: Field?,
        curHighField: Field?,
        curMedField: Field?,
        curLowField: Field?,
    ) {
        val memInfo = RunningServicesMemoryCalculator.readProcMemInfo() ?: return
        val state = stateField.get(view) ?: return
        val adapter = adapterField.get(view) ?: return
        val lock = findFieldInHierarchy(state.javaClass, "mLock")?.get(state) ?: state

        val breakdown = synchronized(lock) {
            val showCached = findFieldInHierarchy(adapter.javaClass, "mShowBackground")
                ?.getBoolean(adapter) ?: false
            val items = findFieldInHierarchy(adapter.javaClass, "mItems")?.get(adapter) as? List<*>
            val displayedBytes = sumItemSizes(items)
            val fallbackBytes = if (showCached) {
                findFieldInHierarchy(state.javaClass, "mBackgroundProcessMemory")?.getLong(state) ?: 0L
            } else {
                findFieldInHierarchy(state.javaClass, "mServiceProcessMemory")?.getLong(state) ?: 0L
            }
            RunningServicesMemoryCalculator.compute(
                memInfo = memInfo,
                displayedListBytes = displayedBytes,
                fallbackCategoryBytes = fallbackBytes,
            )
        }

        curTotalField?.setLong(view, breakdown.totalBytes)
        curHighField?.setLong(view, breakdown.highBytes)
        curMedField?.setLong(view, breakdown.medBytes)
        curLowField?.setLong(view, breakdown.lowBytes)

        val context = view.context
        val bidi = BidiFormatter.getInstance()
        (fgTextField.get(view) as? TextView)?.text =
            bidi.unicodeWrap(Formatter.formatShortFileSize(context, breakdown.highBytes))
        (appsTextField.get(view) as? TextView)?.text =
            bidi.unicodeWrap(Formatter.formatShortFileSize(context, breakdown.medBytes))
        (bgTextField.get(view) as? TextView)?.text =
            bidi.unicodeWrap(Formatter.formatShortFileSize(context, breakdown.lowBytes))

        (colorBarField.get(view) as? ProgressBar)?.apply {
            progress = breakdown.primaryPercent
            secondaryProgress = breakdown.secondaryPercent
        }

        // ヘッダー見出しに合計 RAM を併記し、3 項目の合計と一致することを一目で確認できるようにする。
        val header = headerField?.get(view) as? ViewGroup
        val titleView = header?.let { findHeaderTitleTextView(it) }
        if (titleView != null) {
            val baseTitle = (titleView.getTag(TAG_BASE_HEADER_TITLE) as? CharSequence)
                ?: titleView.text.also { titleView.setTag(TAG_BASE_HEADER_TITLE, it) }
            val totalText = bidi.unicodeWrap(Formatter.formatShortFileSize(context, breakdown.totalBytes))
            val desired = "$baseTitle ($totalText)"
            if (titleView.text.toString() != desired) {
                titleView.text = desired
            }
        }
    }

    private fun sumItemSizes(items: List<*>?): Long {
        if (items.isNullOrEmpty()) return 0L
        var sum = 0L
        var sizeField: Field? = null
        for (item in items) {
            if (item == null) continue
            val field = sizeField ?: findFieldInHierarchy(item.javaClass, "mSize")?.also { sizeField = it }
                ?: continue
            val bytes = runCatching { field.getLong(item) }.getOrDefault(0L)
            if (bytes > 0L) sum += bytes
        }
        return sum
    }

    private fun findHeaderTitleTextView(header: ViewGroup): TextView? {
        for (i in 0 until header.childCount) {
            val child = header.getChildAt(i)
            if (child is TextView) return child
        }
        return null
    }

    private fun registerObserver(hostApp: Application) {
        val contentObserver = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                enabled = ConfigProvider.runningServicesFixEnabled(hostApp)
            }
        }
        runCatching {
            hostApp.contentResolver.registerContentObserver(ConfigProvider.URI, false, contentObserver)
            observer = contentObserver
        }
    }

    fun close() {
        observer?.let { obs ->
            runCatching { app?.contentResolver?.unregisterContentObserver(obs) }
        }
        observer = null
        hooks.forEach { runCatching { it.unhook() } }
        hooks.clear()
        app = null
    }

    private companion object {
        const val TAG = "GalaxySettingsTools"
        const val EXTRA_BOTTOM_DP = 24f
        const val TAG_SCROLL_WIRED = 0x5A170001
        const val TAG_BASE_HEADER_TITLE = 0x5A170002
        const val DEFAULT_RUNNING_SERVICES_CLASS =
            "com.android.settings.applications.RunningServices"
        const val DEFAULT_RUNNING_PROCESSES_VIEW_CLASS =
            "com.android.settings.applications.RunningProcessesView"
        const val DEFAULT_BASE_ACTIVITY_CLASS =
            "com.samsung.android.settings.core.SecSettingsBaseActivity"

        fun findMethodInHierarchy(
            start: Class<*>,
            name: String,
            vararg params: Class<*>,
        ): Method? {
            var current: Class<*>? = start
            while (current != null) {
                runCatching {
                    return current.getDeclaredMethod(name, *params).apply { isAccessible = true }
                }
                current = current.superclass
            }
            return null
        }

        fun findFieldInHierarchy(start: Class<*>, name: String): Field? {
            var current: Class<*>? = start
            while (current != null) {
                runCatching {
                    return current.getDeclaredField(name).apply { isAccessible = true }
                }
                current = current.superclass
            }
            return null
        }
    }
}
