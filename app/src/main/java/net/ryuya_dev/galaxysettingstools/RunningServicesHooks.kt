package net.ryuya_dev.galaxysettingstools

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.BidiFormatter
import android.text.format.Formatter
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import dev.ryuya.xposedkit.snapshotPairs
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import net.ryuya_dev.galaxysettingstools.compat.SettingsDexResolvers

/**
 * 開発者向けオプション「実行中のサービス」画面の 2 つの不具合を修正するフック。
 * 1. メモリ集計の不整合（Cached と背景 PSS の二重計上・負値・一覧合計とのズレ）を
 *    /proc/meminfo の MemTotal / MemAvailable と表示中リストの合計 PSS に基づく一貫した値へ補正。
 * 2. One UI の拡張 AppBarLayout と Edge-to-Edge 下部インセット未適用により
 *    ListView の末尾までスクロールしきれない不具合を、実測ジオメトリから動的判定して必要な場合のみ修正。
 */
internal class RunningServicesHooks(private val worker: Executor) {
    private val main = Handler(Looper.getMainLooper())
    private val hooks = mutableListOf<ModernHook.Handle>()
    @Volatile private var enabled = true
    private val fields = HashMap<Class<*>, MutableMap<String, Field?>>()
    private val headerTitles = WeakHashMap<TextView, CharSequence>()
    private val memory = RunningServicesMemoryCalculator.Snapshots<View>(
        worker, { main.post(it) }, SystemClock::uptimeMillis,
    )

    private fun cachedField(type: Class<*>, name: String): Field? {
        val resolved = fields.getOrPut(type) { hashMapOf() }
        if (name !in resolved) resolved[name] = findFieldInHierarchy(type, name)
        return resolved[name]
    }

    /** フラグメントごとに動的検知した状態（拡張 AppBar を無効化したか、元のパディング値など）。 */
    private class ScrollSession(
        val originalPaddingBottom: Int,
        val appBarAccess: AppBarAccess,
        var appBarBugDetected: Boolean = false,
        var lastAppBarOffset: Int = 0,
        var appBarOffsetListenerAttached: Boolean = false,
        var appBarRef: WeakReference<Any>? = null,
        var appBarOffsetListener: Any? = null,
        var removeAppBarOffsetListener: Method? = null,
        var windowInsetsListener: View.OnApplyWindowInsetsListener? = null,
        var layoutChangeListener: View.OnLayoutChangeListener? = null,
        var scrollListener: AbsListView.OnScrollListener? = null,
        var previousScrollListener: AbsListView.OnScrollListener? = null,
        var pendingEvaluate: Runnable? = null,
    ) {
        val location = IntArray(2)
        val changes = ScrollChanges()
        var paddingChanged = false
    }

    private val sessions = WeakHashMap<ListView, ScrollSession>()

    fun install(hostApp: Application, loader: ClassLoader) {
        val dex = SettingsDexResolvers.resolveRunningServices(hostApp)
        val runningServicesClassName = dex?.runningServicesClass ?: DEFAULT_RUNNING_SERVICES_CLASS
        val fragmentClass = runCatching {
            loader.loadClass(runningServicesClassName)
        }.getOrNull()
        val processesViewClass = runCatching {
            loader.loadClass(dex?.runningProcessesViewClass ?: DEFAULT_RUNNING_PROCESSES_VIEW_CLASS)
        }.getOrNull()
        val baseActivityClass = runCatching {
            loader.loadClass(dex?.baseActivityClass ?: DEFAULT_BASE_ACTIVITY_CLASS)
        }.getOrNull()
        val disableAppBarMethodName = dex?.disableExtendedAppBarMethod ?: "disableExtendedAppBar"
        val refreshUiMethodName = dex?.refreshUiMethod ?: "refreshUi"

        hookDirectLaunchRedirect(loader, runningServicesClassName)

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

    /**
     * GalaxySettingsTools の「実行中のサービスを開く」ボタンから起動された開発者向けオプションを
     * 非公開 SubSettings 上の RunningServices フラグメントへ直接転送する。
     * （One UI の Settings$RunningServicesActivity は通常アプリ一覧 ManageApplications に紐づくため）
     */
    private fun hookDirectLaunchRedirect(loader: ClassLoader, runningServicesClassName: String) {
        val settingsActivityClass = runCatching { loader.loadClass(SETTINGS_ACTIVITY_CLASS) }.getOrNull() ?: return
        val createUiFromIntent = findMethodInHierarchy(
            settingsActivityClass,
            "createUiFromIntent",
            Intent::class.java,
            Bundle::class.java,
        ) ?: return
        val getInitialCallingPackage = findMethodInHierarchy(settingsActivityClass, "getInitialCallingPackage")

        hooks += ModernHook.aroundMethod(createUiFromIntent, ModernHook.Around { chain ->
            if (chain.args.getOrNull(1) != null) return@Around chain.proceed()
            val intent = chain.args.getOrNull(0) as? Intent ?: return@Around chain.proceed()
            if (!intent.getBooleanExtra(EXTRA_OPEN_RUNNING_SERVICES, false)) return@Around chain.proceed()
            val activity = chain.thisObject as? Activity ?: return@Around chain.proceed()
            val caller = runCatching { getInitialCallingPackage?.invoke(activity) as? String }.getOrNull()
            if (caller != BuildConfig.APPLICATION_ID) return@Around chain.proceed()
            val devEnabled = runCatching {
                Settings.Global.getInt(
                    activity.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0,
                ) != 0
            }.getOrDefault(false)
            if (shouldRedirectToRunningServices(true, false, caller, devEnabled)) {
                val subIntent = Intent()
                    .setClassName(activity.packageName, NativeAppPlaybackList.SUB_SETTINGS)
                    .putExtra(NativeAppPlaybackList.SHOW_FRAGMENT, runningServicesClassName)
                    .putExtra(":settings:show_fragment_as_subsetting", true)
                if (runCatching { activity.startActivity(subIntent) }.isSuccess) {
                    activity.finish()
                    return@Around null
                }
            }
            chain.proceed()
        })
        ModernHook.deoptimize(createUiFromIntent)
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
                        wireDynamicScrollFix(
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
        if (onDestroyView != null) {
            hooks += ModernHook.hookMethod(onDestroyView, object : ModernHook.Callback() {
                override fun beforeHookedMethod(param: ModernHook.Param) {
                    val fragment = param.thisObject ?: return
                    if (!fragmentClass.isInstance(fragment)) return
                    runCatching {
                        val processesView = processesViewField?.get(fragment) as? ViewGroup ?: return@runCatching
                        val listView = findListView(processesView) ?: return@runCatching
                        val session = sessions.remove(listView) ?: return@runCatching
                        detachScrollSession(listView, session)
                    }
                }
            })
        }
    }

    /**
     * ListView の配置・WindowInsets・スクロール挙動を監視し、
     * 実際に最下部が見切れる不具合が検知された場合のみ動的に補正を適用する。
     */
    private fun wireDynamicScrollFix(
        fragment: Any,
        processesViewField: Field?,
        getActivityMethod: Method?,
        baseActivityClass: Class<*>?,
        disableAppBarMethod: Method?,
        appBarField: Field?,
    ) {
        val processesView = processesViewField?.get(fragment) as? ViewGroup ?: return
        val listView = findListView(processesView) ?: return
        val activity = getActivityMethod?.invoke(fragment) as? Activity
        val hostActivity = activity?.takeIf { baseActivityClass != null && baseActivityClass.isInstance(it) }
        val appBar = hostActivity?.let { runCatching { appBarField?.get(it) }.getOrNull() }

        val session = sessions.getOrPut(listView) {
            ScrollSession(
                listView.paddingBottom,
                AppBarAccess(appBar?.javaClass, hostActivity?.javaClass, disableAppBarMethod),
            )
        }

        // セッションに保存したリスナーから画面や WeakHashMap のキーを強参照しない。
        val processesViewRef = WeakReference(processesView)
        val listViewRef = WeakReference(listView)
        val activityRef = WeakReference(hostActivity)
        val appBarRef = WeakReference(appBar)
        fun evaluate(insets: WindowInsets? = null) {
            if (!enabled) return
            val currentList = listViewRef.get() ?: return
            if (sessions[currentList] !== session) return
            evaluateAndApplyScrollFix(
                processesView = processesViewRef.get() ?: return,
                listView = currentList,
                hostActivity = activityRef.get(),
                appBar = appBarRef.get(),
                session = session,
                explicitInsets = insets,
            )
        }

        if (appBar != null && !session.appBarOffsetListenerAttached) {
            attachAppBarOffsetObserver(appBar, session) { evaluate() }
        }

        if (listView.getTag(TAG_SCROLL_WIRED) != true) {
            listView.setTag(TAG_SCROLL_WIRED, true)
            val insetsListener = View.OnApplyWindowInsetsListener { _, insets ->
                evaluate(insets)
                insets
            }
            session.windowInsetsListener = insetsListener
            listView.setOnApplyWindowInsetsListener(insetsListener)
            val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> evaluate() }
            session.layoutChangeListener = layoutListener
            listView.addOnLayoutChangeListener(layoutListener)
            installScrollDetectorListener(listView, session) { evaluate() }
        }

        listView.requestApplyInsets()
        session.pendingEvaluate?.let { listView.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                if (session.pendingEvaluate !== this) return
                session.pendingEvaluate = null
                evaluate()
            }
        }
        session.pendingEvaluate = runnable
        if (!listView.post(runnable)) session.pendingEvaluate = null
    }

    private fun detachScrollSession(listView: ListView, session: ScrollSession) {
        session.pendingEvaluate?.let { listView.removeCallbacks(it) }
        session.pendingEvaluate = null

        val appBar = session.appBarRef?.get()
        val proxy = session.appBarOffsetListener
        val removeMethod = session.removeAppBarOffsetListener
        session.appBarRef = null
        session.appBarOffsetListener = null
        session.removeAppBarOffsetListener = null
        session.appBarOffsetListenerAttached = false
        if (appBar != null && proxy != null && removeMethod != null) {
            runCatching { removeMethod.invoke(appBar, proxy) }
        }

        session.layoutChangeListener?.let { listener ->
            session.layoutChangeListener = null
            runCatching { listView.removeOnLayoutChangeListener(listener) }
        }
        if (session.windowInsetsListener != null) {
            session.windowInsetsListener = null
            runCatching { listView.setOnApplyWindowInsetsListener(null) }
        }
        session.scrollListener?.let { installed ->
            val previous = session.previousScrollListener
            session.scrollListener = null
            session.previousScrollListener = null
            runCatching {
                val current = findFieldInHierarchy(AbsListView::class.java, "mOnScrollListener")?.get(listView)
                if (current === installed) listView.setOnScrollListener(previous)
            }
        }
        session.changes.restore()
        if (listView.getTag(TAG_SCROLL_WIRED) == true) listView.setTag(TAG_SCROLL_WIRED, null)
    }

    private fun evaluateAndApplyScrollFix(
        processesView: ViewGroup,
        listView: ListView,
        hostActivity: Activity?,
        appBar: Any?,
        session: ScrollSession,
        explicitInsets: WindowInsets? = null,
    ) {
        if (!listView.isAttachedToWindow || listView.height <= 0) return
        val rootHeight = listView.rootView?.height ?: 0
        if (rootHeight <= 0) return

        val insets = explicitInsets ?: listView.rootWindowInsets
        val systemBottom = insets?.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )?.bottom ?: 0

        val location = session.location
        listView.getLocationInWindow(location)
        val listBottomInWindow = location[1] + listView.height

        val totalScrollRange = session.appBarAccess.totalRange(appBar)
        val remainingCollapse = (totalScrollRange + session.lastAppBarOffset).coerceAtLeast(0)

        val extraBottom = (EXTRA_BOTTOM_DP * listView.resources.displayMetrics.density).roundToInt()
        val decision = RunningServicesScrollPolicy.evaluate(
            RunningServicesScrollPolicy.LayoutMetrics(
                windowHeight = rootHeight,
                systemBottomInset = systemBottom,
                listBottomInWindow = listBottomInWindow,
                currentPaddingBottom = session.originalPaddingBottom,
                appBarRemainingCollapse = remainingCollapse,
                listScrolledDown = listView.canScrollVertically(-1),
                canScrollDown = listView.canScrollVertically(1),
                alreadyDetectedAppBarBug = session.appBarBugDetected,
                extraBottomPx = extraBottom,
            ),
        )

        if (decision.needsDisableExtendedAppBar && !session.appBarBugDetected) {
            session.appBarBugDetected = true
            session.appBarAccess.collapse(
                session.changes, hostActivity, appBar, remainingCollapse.takeIf { totalScrollRange > 0 },
            )
            HookEntry.log(
                "RUNNING_SERVICES_SCROLL_BUG_DETECTED type=appbar_collapse " +
                    "listBottom=$listBottomInWindow rootH=$rootHeight remaining=$remainingCollapse",
            )
        }

        if (decision.needsPaddingFix) {
            if (!session.paddingChanged) {
                session.paddingChanged = true
                val bottom = session.originalPaddingBottom
                session.changes.remember(listView) {
                    it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, bottom)
                }
                for (group in listOfNotNull(processesView, listView.parent as? ViewGroup, listView).distinct()) {
                    val clip = group.clipToPadding
                    session.changes.remember(group) { it.clipToPadding = clip }
                    group.clipToPadding = false
                }
            }
            if (listView.paddingBottom != decision.desiredPaddingBottom) {
                listView.setPadding(
                    listView.paddingLeft,
                    listView.paddingTop,
                    listView.paddingRight,
                    decision.desiredPaddingBottom,
                )
            }
        }
    }

    /** 未検出のメソッドもセッション内で再探索しない。元値が不明な拡張設定には触れない。 */
    internal class AppBarAccess(bar: Class<*>?, host: Class<*>?, private val disable: Method?) {
        private val range = bar?.let { findMethodInHierarchy(it, "getTotalScrollRange") }
        private val expanded = bar?.let { findMethodInHierarchy(it, "isExpanded") }
        private val expand = bar?.let {
            val bool = Boolean::class.javaPrimitiveType!!
            findMethodInHierarchy(it, "setExpanded", bool, bool) ?: findMethodInHierarchy(it, "setExpanded", bool)
        }
        private val disabled = host?.let { findMethodInHierarchy(it, "isExtendedAppBarDisabled") }
        private val extended = host?.let { findMethodInHierarchy(it, "isExtendedAppBar") }
        private val disabledField = host?.takeIf { disabled == null && extended == null }?.let {
            findFieldInHierarchy(it, "mIsExtendedAppBarDisabled")
                ?: findFieldInHierarchy(it, "mDisableExtendedAppBar")
                ?: findFieldInHierarchy(it, "mIsDisableExtendedAppBar")
        }

        fun totalRange(bar: Any?): Int = runCatching { range?.invoke(bar) as? Int }.getOrNull() ?: 0

        fun collapse(changes: ScrollChanges, activity: Any?, bar: Any?, remaining: Int?) {
            val wasExpanded = runCatching { expanded?.invoke(bar) as? Boolean }.getOrNull()
                ?: remaining?.let { it > 0 }
            val wasDisabled = runCatching {
                disabled?.invoke(activity) as? Boolean ?: (extended?.invoke(activity) as? Boolean)?.not()
                    ?: disabledField?.getBoolean(activity)
            }.getOrNull()
            val toggle = disable?.takeIf { activity != null && wasDisabled == false }
            // 拡張機能の復帰で展開状態が変わる機種でも、最後に元の開閉状態へ戻す。
            if (bar != null && expand != null && wasExpanded != null && (wasExpanded || toggle != null)) {
                changes.remember(bar) { setExpanded(it, wasExpanded) }
            }
            if (toggle != null && activity != null) {
                changes.remember(activity) { toggle.invoke(it, false) }
                runCatching { toggle.invoke(activity, true) }
            }
            if (bar != null && wasExpanded == true) runCatching { setExpanded(bar, false) }
        }

        private fun setExpanded(bar: Any, value: Boolean) {
            val method = expand ?: return
            if (method.parameterCount == 2) method.invoke(bar, value, false) else method.invoke(bar, value)
        }
    }

    /** AppBarLayout の現在オフセットを動的プロキシで購読する。 */
    private fun attachAppBarOffsetObserver(
        appBar: Any,
        session: ScrollSession,
        onOffsetChanged: () -> Unit,
    ) {
        runCatching {
            val loader = appBar.javaClass.classLoader ?: return
            val listenerClass = loader.loadClass("com.google.android.material.appbar.AppBarLayout\$OnOffsetChangedListener")
            val addListener = findMethodInHierarchy(appBar.javaClass, "addOnOffsetChangedListener", listenerClass)
                ?: return
            val removeListener = findMethodInHierarchy(appBar.javaClass, "removeOnOffsetChangedListener", listenerClass)
                ?: findMethodInHierarchy(
                    appBar.javaClass,
                    "removeOnOffsetChangedListener",
                    loader.loadClass("com.google.android.material.appbar.AppBarLayout\$BaseOnOffsetChangedListener"),
                ) ?: return
            val proxy = createAppBarOffsetProxy(loader, listenerClass) { offset ->
                if (session.lastAppBarOffset != offset) {
                    session.lastAppBarOffset = offset
                    onOffsetChanged()
                }
            }
            addListener.invoke(appBar, proxy)
            session.appBarRef = WeakReference(appBar)
            session.appBarOffsetListener = proxy
            session.removeAppBarOffsetListener = removeListener
            session.appBarOffsetListenerAttached = true
        }
    }

    /** 既存の OnScrollListener を壊さずにスクロールイベントをラップする。 */
    private fun installScrollDetectorListener(listView: ListView, session: ScrollSession, onScrolled: () -> Unit) {
        // 既存のリスナーを取得できない場合は復元もできないため、差し替えを行わない。
        val field = findFieldInHierarchy(AbsListView::class.java, "mOnScrollListener") ?: return
        val existing = runCatching {
            field.get(listView) as? AbsListView.OnScrollListener
        }.getOrElse { return }
        val listener = object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {
                existing?.onScrollStateChanged(view, scrollState)
                if (scrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    onScrolled()
                }
            }

            override fun onScroll(
                view: AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int,
            ) {
                existing?.onScroll(view, firstVisibleItem, visibleItemCount, totalItemCount)
                if (firstVisibleItem > 0) {
                    onScrolled()
                }
            }
        }
        session.previousScrollListener = existing
        session.scrollListener = listener
        listView.setOnScrollListener(listener)
    }

    private fun findListView(processesView: ViewGroup): ListView? =
        cachedField(processesView.javaClass, "mListView")?.get(processesView) as? ListView
            ?: processesView.findViewById(android.R.id.list)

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
                memory.request(view) { target, snapshot ->
                    if (!enabled || !target.isAttachedToWindow) return@request
                    runCatching {
                        reconcileMemoryHeader(
                            view = target,
                            memInfo = snapshot,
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
            }
        })
    }

    /** /proc/meminfo と表示中アダプター項目の合計 PSS から整合性のあるヘッダー表示へ更新する。 */
    private fun reconcileMemoryHeader(
        view: View,
        memInfo: RunningServicesMemoryCalculator.ProcMemInfo,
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
        val state = stateField.get(view) ?: return
        val adapter = adapterField.get(view) ?: return
        val lock = cachedField(state.javaClass, "mLock")?.get(state) ?: state

        val breakdown = synchronized(lock) {
            val showCached = cachedField(adapter.javaClass, "mShowBackground")
                ?.getBoolean(adapter) ?: false
            val items = cachedField(adapter.javaClass, "mItems")?.get(adapter) as? List<*>
            val displayedBytes = sumItemSizes(items)
            val fallbackBytes = if (showCached) {
                cachedField(state.javaClass, "mBackgroundProcessMemory")?.getLong(state) ?: 0L
            } else {
                cachedField(state.javaClass, "mServiceProcessMemory")?.getLong(state) ?: 0L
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
            val baseTitle = headerTitles.getOrPut(titleView) { titleView.text.toString() }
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
        for (item in items) {
            if (item == null) continue
            val field = cachedField(item.javaClass, "mSize") ?: continue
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

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (enabled) return
        memory.clear()
        sessions.snapshotPairs().also { sessions.clear() }.forEach { (listView, session) ->
            runCatching { detachScrollSession(listView, session) }
        }
        headerTitles.snapshotPairs().forEach { (view, title) -> runCatching { view.text = title } }
        headerTitles.clear()
    }

    fun close() {
        setEnabled(false)
        main.removeCallbacksAndMessages(null)
        fields.clear()
        hooks.toList().also { hooks.clear() }.forEach { runCatching { it.unhook() } }
    }

    internal companion object {
        const val EXTRA_OPEN_RUNNING_SERVICES = "oneui_mods_open_running_services"
        private const val TAG = "GalaxySettingsTools"
        private const val EXTRA_BOTTOM_DP = 24f
        private const val TAG_SCROLL_WIRED = 0x5A170001
        private const val SETTINGS_ACTIVITY_CLASS = "com.android.settings.SettingsActivity"
        private const val DEFAULT_RUNNING_SERVICES_CLASS =
            "com.android.settings.applications.RunningServices"
        private const val DEFAULT_RUNNING_PROCESSES_VIEW_CLASS =
            "com.android.settings.applications.RunningProcessesView"
        private const val DEFAULT_BASE_ACTIVITY_CLASS =
            "com.samsung.android.settings.core.SecSettingsBaseActivity"

        /** AppBarLayout がリスナーの重複確認や削除に使う等価判定は参照の同一性で行う。 */
        internal fun createAppBarOffsetProxy(
            loader: ClassLoader,
            listenerClass: Class<*>,
            onOffsetChanged: (Int) -> Unit,
        ): Any = Proxy.newProxyInstance(loader, arrayOf(listenerClass)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "RunningServicesAppBarOffsetListener"
                "onOffsetChanged" -> {
                    if (args != null && args.size >= 2) onOffsetChanged(args[1] as? Int ?: 0)
                    null
                }
                else -> null
            }
        }

        /** 自アプリからの初回遷移かつ開発者向けオプション有効時のみ RunningServices へ直接転送する。 */
        internal fun shouldRedirectToRunningServices(
            hasExtra: Boolean,
            hasSavedState: Boolean,
            callerPackage: String?,
            developerOptionsEnabled: Boolean,
        ): Boolean = hasExtra &&
            !hasSavedState &&
            developerOptionsEnabled &&
            callerPackage == BuildConfig.APPLICATION_ID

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

/** 変更した画面を強参照せず、世代終了・無効化・画面破棄のどの経路でも一度だけ復元する。 */
internal class ScrollChanges {
    private val actions = ArrayList<() -> Unit>()

    fun <T : Any> remember(target: T, restore: (T) -> Unit) {
        val reference = WeakReference(target)
        actions += { reference.get()?.let(restore) }
    }

    fun restore() {
        val pending = actions.toList()
        actions.clear()
        for (action in pending.asReversed()) runCatching(action)
    }
}
