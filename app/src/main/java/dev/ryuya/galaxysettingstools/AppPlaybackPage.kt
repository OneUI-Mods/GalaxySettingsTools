package dev.ryuya.galaxysettingstools

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.graphics.Bitmap
import android.icu.text.AlphabeticIndex
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.Normalizer
import java.util.Locale
import dev.ryuya.galaxysettingstools.AppPlaybackOptions.Filter
import dev.ryuya.galaxysettingstools.AppPlaybackOptions.Sort
import java.util.concurrent.Executors

/** Content of the native Settings subpage. All package work is scoped to this screen. */
internal class AppPlaybackPage(
    private val activity: Activity,
    private val strings: Context,
    private val ops: AppPlaybackOps,
    initialQuery: String,
    private var initialPosition: Int,
    private var initialOffset: Int,
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val writing = mutableSetOf<String>()
    private var closed = false
    private var loading = false
    private var stopped = false
    private var loadedOptions: AppPlaybackOptions? = null
    private val preferences = activity.getSharedPreferences(
        "dev.ryuya.oneuihometweaks.audio_list", Context.MODE_PRIVATE,
    )
    private var options = AppPlaybackOptions(
        Filter.entries.firstOrNull { it.name == preferences.getString("filter", null) } ?: Filter.ALL,
        Sort.entries.firstOrNull { it.name == preferences.getString("sort", null) } ?: Sort.NAME,
        preferences.getBoolean("system", false),
    )
    private var searchQuery = initialQuery
    private val optionsMenu = AppPlaybackOptionsMenu(activity, { options }, ::selectOptions,
        { searchQuery }, ::onQuery)
    private var apps = emptyList<AppPlaybackOps.App>()
    private val style = AppPlaybackStyle(activity)
    private val index = AlphabeticIndex<String>(activity.resources.configuration.locales[0])
        .addLabels(Locale.ENGLISH).buildImmutableIndex()
    private val icons = AppPlaybackIcons(activity.packageManager, dp(28).coerceIn(1, 128), ::showIcon)
    private var previousFirst = 0
    private var scrollingDown = true
    private val defaultIcon = activity.packageManager.defaultActivityIcon.constantState
    private var visible = emptyList<Item>()
    private var duplicates = emptySet<String>()
    private var searchKeys = emptyMap<String, String>()

    private val status = TextView(activity).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(dp(24), dp(24), dp(24), dp(24))
    }

    private sealed interface Item {
        data class Heading(val title: String) : Item
        data class Row(val app: AppPlaybackOps.App, val first: Boolean, val last: Boolean) : Item
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (getItem(position) is Item.Heading) 0 else 1
        override fun isEnabled(position: Int) = false
        override fun areAllItemsEnabled() = false
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View =
            when (val item = getItem(position)) {
                is Item.Heading -> ((recycled as? TextView) ?: sectionHeader()).apply { text = item.title }
                is Item.Row -> ((recycled as? AppRow) ?: AppRow()).apply { bind(item) }
            }

        private fun sectionHeader() = TextView(activity).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Caption)
            setTextColor(style.secondary)
            setPaddingRelative(dp(24), dp(14), dp(24), dp(6))
            isAccessibilityHeading = true
        }
    }

    private val list = ListView(activity).apply {
        adapter = this@AppPlaybackPage.adapter
        visibility = View.INVISIBLE
        itemsCanFocus = true
        isNestedScrollingEnabled = true
        divider = null
        setSelector(android.R.color.transparent)
        setPadding(0, 0, 0, dp(8))
        clipToPadding = false
    }

    private val content = FrameLayout(activity).apply {
        addView(list, FrameLayout.LayoutParams(-1, -1))
        addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
    }
    private val progress = style.loadingView(content).apply { visibility = View.INVISIBLE }

    val view = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        isFocusableInTouchMode = true
        setBackgroundColor(style.background)
        content.addView(progress, FrameLayout.LayoutParams(-1, -1))
        addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        requestFocus()
    }

    init {
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) = Unit
            override fun onScroll(view: AbsListView?, first: Int, count: Int, total: Int) {
                if (first != previousFirst) scrollingDown = first > previousFirst
                previousFirst = first
                targetIcons(first, count)
            }
        })
        optionsMenu.attach()
        if (initialQuery.isEmpty() && initialPosition == 0) {
            view.post { if (!closed) optionsMenu.setExpanded(true) }
        }
        refresh()
    }

    fun resume() {
        stopped = false
        targetIcons(list.firstVisiblePosition, list.childCount)
        refresh()
    }

    fun stop() {
        stopped = true
        icons.target(emptyList())
    }

    private fun selectOptions(picked: AppPlaybackOptions) {
        if (picked == options) return
        options = picked
        preferences.edit().putString("filter", picked.filter.name).putString("sort", picked.sort.name)
            .putBoolean("system", picked.showSystem).apply()
        initialPosition = 0
        initialOffset = 0
        list.setSelection(0)
        list.visibility = View.INVISIBLE
        status.visibility = View.GONE
        progress.visibility = View.VISIBLE
        icons.target(emptyList())
        refresh()
    }

    private fun refresh() {
        if (loading || writing.isNotEmpty() || closed) return
        val requested = options
        loading = true
        if (loadedOptions != requested) {
            progress.visibility = View.VISIBLE
            status.visibility = View.GONE
        }
        background({
            val installed = ops.list(requested)
            val keys = installed.associate { app ->
                app.info.packageName to normalize(app.label + " " + app.info.packageName)
            }
            val repeated = installed.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys
            Triple(installed, keys, repeated)
        }) { result ->
            loading = false
            if (requested != options) {
                refresh()
                return@background
            }
            progress.visibility = View.INVISIBLE
            result.onSuccess { (installed, keys, repeated) ->
                loadedOptions = requested
                apps = installed
                searchKeys = keys
                duplicates = repeated
                filter()
                if (initialPosition != 0 || initialOffset != 0) {
                    list.setSelectionFromTop(initialPosition, initialOffset)
                    initialPosition = 0
                    initialOffset = 0
                }
            }.onFailure {
                HookEntry.log("APP_PLAYBACK_LIST " + it.javaClass.simpleName)
                if (loadedOptions != requested) {
                    status.text = strings.getText(R.string.app_playback_failed)
                    status.visibility = View.VISIBLE
                }
            }
        }
    }

    fun readyForHotReload(): Boolean = writing.isEmpty() && !optionsMenu.showing()

    fun state(): Array<Any> = arrayOf(
        searchQuery,
        if (loading && apps.isEmpty()) initialPosition else list.firstVisiblePosition,
        if (loading && apps.isEmpty()) initialOffset else list.getChildAt(0)?.top ?: 0,
    )

    private fun onQuery(value: String) {
        if (value == searchQuery) return
        searchQuery = value
        filter()
        list.setSelection(0)
    }

    private fun filter() {
        if (loadedOptions != options) return
        val query = normalize(searchQuery).trim()
        val matches = apps.filter { searchKeys.getValue(it.info.packageName).contains(query) }
        val groups = if (query.isEmpty() && options.sort == Sort.NAME) matches.groupBy { section(it.label) }
            else mapOf("" to matches)
        visible = buildList {
            for ((heading, group) in groups) {
                if (heading.isNotEmpty()) add(Item.Heading(heading))
                group.forEachIndexed { i, app -> add(Item.Row(app, i == 0, i == group.lastIndex)) }
            }
        }
        status.text = strings.getText(R.string.app_playback_empty)
        status.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (visible.isEmpty()) View.INVISIBLE else View.VISIBLE
        adapter.notifyDataSetChanged()
        if (visible.isEmpty()) icons.target(emptyList())
        else targetIcons(list.firstVisiblePosition, list.childCount)
    }

    private fun targetIcons(first: Int, count: Int) {
        if (closed || stopped || visible.isEmpty() || loadedOptions != options) return
        val start = first.coerceIn(0, visible.lastIndex)
        val screen = count.takeIf { it > 0 } ?: 12
        val end = (start + screen).coerceAtMost(visible.size)
        val ahead = (screen * 2).coerceIn(12, 32)
        val leading = if (scrollingDown) end until minOf(end + ahead, visible.size)
            else start - 1 downTo maxOf(0, start - ahead)
        val trailing = if (scrollingDown) start - 1 downTo maxOf(0, start - 4)
            else end until minOf(end + 4, visible.size)
        val targets = buildList {
            for (range in listOf(start until end, leading, trailing)) {
                for (position in range) {
                    (visible[position] as? Item.Row)?.let { add(it.app.info) }
                }
            }
        }
        icons.target(targets)
    }

    private fun showIcon(key: AppPlaybackIcons.Key, bitmap: Bitmap) {
        for (i in 0 until list.childCount) (list.getChildAt(i) as? AppRow)?.showIcon(key, bitmap)
    }

    private fun section(name: String): String {
        val first = name.trim().firstOrNull() ?: return "#"
        if (first.isDigit()) return "#"
        if (!first.isLetter()) return "&"
        return index.getBucket(index.getBucketIndex(name)).label
    }

    private fun change(app: AppPlaybackOps.App, enabled: Boolean) {
        if (loading || loadedOptions != options) {
            adapter.notifyDataSetChanged()
            return
        }
        val pkg = app.info.packageName
        if (!writing.add(pkg)) return
        adapter.notifyDataSetChanged()
        val mode = if (enabled) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED
        background({ ops.set(app, mode) }) { result ->
            writing.remove(pkg)
            val actual = result.getOrNull()
            if (actual != null) apps = apps.map {
                if (it.info.packageName == pkg) it.copy(mode = actual) else it
            }
            if (loadedOptions == options) filter() else refresh()
            if (actual != mode) {
                Toast.makeText(activity, strings.getText(R.string.app_playback_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun modeLabel(mode: Int): CharSequence = strings.getText(when (mode) {
        AppOpsManager.MODE_DEFAULT -> R.string.app_playback_default
        AppOpsManager.MODE_FOREGROUND -> R.string.app_playback_foreground
        else -> R.string.app_playback_unknown
    })

    private inner class AppRow : FrameLayout(activity) {
        private val icon = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val label = TextView(activity).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Subhead)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        private val detail = TextView(activity).apply {
            setTextAppearance(android.R.style.TextAppearance_Material_Caption)
            setTextColor(style.secondary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val toggle = Switch(activity).apply { minHeight = dp(48) }
        private val separator = View(activity).apply { setBackgroundColor(style.divider) }
        private val card = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPaddingRelative(dp(14), dp(4), dp(16), dp(4))
            addView(icon, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
            val textColumn = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label)
                addView(detail)
            }
            addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(14) })
        }
        private var iconKey: AppPlaybackIcons.Key? = null

        init {
            addView(card, LayoutParams(-1, -2).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            })
            addView(separator, LayoutParams(-1, 1, Gravity.BOTTOM).apply {
                marginStart = dp(64)
                marginEnd = dp(22)
            })
        }

        fun bind(item: Item.Row) {
            val app = item.app
            val pkg = app.info.packageName
            card.background = style.row(item.first, item.last)
            separator.visibility = if (item.last) INVISIBLE else VISIBLE
            label.text = app.label
            detail.text = listOfNotNull(
                if (app.label in duplicates) pkg else null,
                when (app.mode) {
                    AppOpsManager.MODE_ALLOWED, AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> null
                    else -> modeLabel(app.mode)
                },
            ).joinToString(" · ")
            detail.visibility = if (detail.text.isNotEmpty()) VISIBLE else GONE
            bindIcon(app)
            toggle.setOnCheckedChangeListener(null)
            toggle.contentDescription = app.label
            toggle.stateDescription = when (app.mode) {
                AppOpsManager.MODE_ALLOWED -> strings.getText(R.string.app_playback_allow)
                AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> strings.getText(R.string.app_playback_mute)
                else -> modeLabel(app.mode)
            }
            toggle.isChecked = app.mode == AppOpsManager.MODE_ALLOWED
            toggle.isEnabled = pkg !in writing
            toggle.setOnCheckedChangeListener { _, checked -> change(app, checked) }
        }

        private fun bindIcon(app: AppPlaybackOps.App) {
            val key = icons.key(app.info)
            if (iconKey == key) {
                icons.cached(key)?.let { icon.setImageBitmap(it) }
                return
            }
            iconKey = key
            val bitmap = icons.cached(key)
            if (bitmap == null) icon.setImageDrawable(defaultIcon?.newDrawable(activity.resources))
            else icon.setImageBitmap(bitmap)
        }

        fun showIcon(key: AppPlaybackIcons.Key, bitmap: Bitmap) {
            if (iconKey == key) icon.setImageBitmap(bitmap)
        }
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    private fun dp(value: Int) = style.dp(value)

    private fun <T> background(action: () -> T, deliver: (Result<T>) -> Unit) {
        if (closed) return
        worker.execute {
            val result = runCatching(action)
            main.post { if (!closed) deliver(result) }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        if (writing.isEmpty()) worker.shutdownNow() else worker.shutdown()
        main.removeCallbacksAndMessages(null)
        optionsMenu.close()
        icons.close()
        (view.parent as? ViewGroup)?.removeView(view)
    }
}
