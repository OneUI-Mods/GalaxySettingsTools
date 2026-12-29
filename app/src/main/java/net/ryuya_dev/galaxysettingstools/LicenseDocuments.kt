package net.ryuya_dev.galaxysettingstools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.R as M
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.snackbar.Snackbar
import java.io.IOException

internal data class LicenseEntry(
    val id: String,
    val title: String,
    val license: String,
    val version: String = "",
    val project: Boolean = false,
    val note: String = "",
    val read: () -> String,
)

internal object LicenseDocuments {
    fun button(context: Context): MaterialButton =
        MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            setText(R.string.license_documents_title)
            minHeight = (48 * resources.displayMetrics.density).toInt()
            setOnClickListener { show(context) }
        }

    fun show(context: Context) {
        context.startActivity(Intent(context, LicenseDocumentsActivity::class.java))
    }

    fun catalog(packageName: String, appName: String, readAsset: (String) -> String) = listOf(
        LicenseEntry(packageName, appName, "MIT", project = true) {
            readAsset("ui-licenses/project.txt")
        },
        LicenseEntry("androidx", "AndroidX", "Apache-2.0") { readAsset("ui-licenses/apache.txt") },
        LicenseEntry("com.google.android.material:material", "Material Components", "Apache-2.0") {
            readAsset("ui-licenses/apache.txt")
        },
        LicenseEntry("org.luckypray:dexkit", "DexKit", "LGPL-3.0 / Apache-2.0", "2.3.1") {
            readAsset("ui-licenses/dexkit.txt")
        },
        LicenseEntry("dev.rikka.ndk.thirdparty:cxx", "LLVM libc++", "Apache-2.0 WITH LLVM-exception", "1.2.0") {
            readAsset("ui-licenses/libcxx.txt")
        },
        LicenseEntry("com.google.flatbuffers:flatbuffers-java", "FlatBuffers", "Apache-2.0", "23.5.26") {
            readAsset("ui-licenses/apache.txt")
        },
        LicenseEntry("org.jetbrains.kotlin:kotlin-stdlib", "Kotlin", "Apache-2.0", "2.5.0") {
            readAsset("ui-licenses/kotlin.txt")
        },
        LicenseEntry("dev.ryuya.xposedkit:xposed-runtime-kit", "xposed-runtime-kit", "MIT", "0.2.2") {
            readAsset("ui-licenses/project.txt")
        },
    )
}

class LicenseDocumentsActivity : AppCompatActivity() {
    private lateinit var toolbar: MaterialToolbar
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var query = ""

    override fun onCreate(state: Bundle?) {
        if (isMaterialYouEnabled(this)) DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.license_screen)
        toolbar = requireViewById(R.id.catalog_toolbar)
        content = requireViewById(R.id.catalog_content)
        scroll = requireViewById(R.id.catalog_scroll)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setTitle(R.string.license_documents_title)
        val root = toolbar.parent as View
        val darkIcons = ColorUtils.calculateLuminance(color(M.attr.colorSurface)) > 0.5
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = darkIcons
            isAppearanceLightNavigationBars = darkIcons
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            val margin = ((view.width - safe.left - safe.right - dp(704)) / 2).coerceAtLeast(0)
            view.setPadding(safe.left + margin, safe.top, safe.right + margin, safe.bottom)
            insets
        }
        root.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) ViewCompat.requestApplyInsets(view)
        }
        ViewCompat.requestApplyInsets(root)
        query = state?.getString("query").orEmpty()
        val entries = try {
            LicenseDocuments.catalog(packageName, getString(R.string.app_name), ::readAsset)
        } catch (_: IOException) {
            emptyList()
        }
        val selected = intent.getStringExtra("license_id")
        val item = entries.find { it.id == selected }
        when {
            item != null -> reader(item)
            entries.isEmpty() || selected != null -> content.addView(label(getString(R.string.license_cannot_read)))
            else -> index(entries)
        }
        if (state != null) scroll.post { scroll.scrollTo(0, state.getInt("offset")) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("query", query)
        outState.putInt("offset", scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    private fun index(entries: List<LicenseEntry>) {
        content.addView(label(getString(R.string.catalog_summary, entries.size)))
        val results = column()
        val empty = label(getString(R.string.catalog_empty)).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(120)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val (app, libraries) = entries.partition { it.project }
        val filterApp = section(results, R.string.catalog_app, app)
        val filterLibraries = section(results, R.string.catalog_libraries, libraries)
        fun filter() {
            val term = query.trim()
            val hasApp = filterApp(term)
            val hasLibraries = filterLibraries(term)
            empty.isVisible = !hasApp && !hasLibraries
        }
        if (entries.size >= 3) {
            layoutInflater.inflate(R.layout.license_search, content, true)
            val search = content.requireViewById<EditText>(R.id.license_search)
            search.setText(query)
            search.doAfterTextChanged {
                query = it.toString()
                scroll.scrollTo(0, 0)
                filter()
            }
        }
        content.addView(results)
        content.addView(empty, LinearLayout.LayoutParams(-1, -2, 1f))
        filter()
    }

    // 入力のたびにカードを作り直さず、該当行と区切り線の表示だけを更新する。
    private fun section(
        parent: LinearLayout,
        heading: Int,
        items: List<LicenseEntry>,
    ): (String) -> Boolean {
        val section = column()
        parent.addView(section)
        section.addView(label(getString(heading)).apply {
            setTextAppearance(M.style.TextAppearance_Material3_TitleSmall)
            setTextColor(color(androidx.appcompat.R.attr.colorPrimary))
            isAccessibilityHeading = true
            setPadding(dp(8), dp(20), dp(8), dp(8))
        })
        val group = card(section)
        val rows = items.map { item ->
            val divider = MaterialDivider(this).apply {
                dividerInsetStart = dp(16)
                dividerInsetEnd = dp(16)
            }
            group.addView(divider)
            val view = row(group, item, false)
            view.setOnClickListener {
                WindowCompat.getInsetsController(window, content).hide(WindowInsetsCompat.Type.ime())
                startActivity(Intent(this, LicenseDocumentsActivity::class.java).putExtra("license_id", item.id))
            }
            Triple(item, divider, view)
        }
        return { term ->
            var visible = false
            for ((item, divider, view) in rows) {
                val matches = item.title.contains(term, true) || item.id.contains(term, true) ||
                    item.license.contains(term, true) || item.version.contains(term, true)
                divider.isVisible = matches && visible
                view.isVisible = matches
                visible = visible || matches
            }
            section.isVisible = visible
            visible
        }
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val card = MaterialCardView(this).apply {
            radius = dp(20).toFloat()
            strokeWidth = 0
            cardElevation = 0f
            clipToOutline = true
            setCardBackgroundColor(color(M.attr.colorSurfaceContainerLow))
        }
        parent.addView(card, -1, -2)
        return column().also { card.addView(it, -1, -2) }
    }

    private fun row(parent: LinearLayout, item: LicenseEntry, detail: Boolean): View {
        val row = layoutInflater.inflate(R.layout.license_row, parent, false)
        val title = row.requireViewById<TextView>(R.id.catalog_name)
        title.text = item.title
        val badge = row.requireViewById<TextView>(R.id.catalog_badge)
        badge.text = item.license
        val version = row.requireViewById<TextView>(R.id.catalog_version)
        version.text = item.version
        version.isVisible = item.version.isNotBlank()
        val note = row.requireViewById<TextView>(R.id.catalog_note)
        note.text = listOfNotNull(
            item.id.takeIf { detail && !item.project && it != item.title },
            item.note.takeIf { it.isNotBlank() },
        ).joinToString("\n")
        note.isVisible = note.text.isNotEmpty()
        if (detail) {
            row.background = null
            row.setPadding(dp(16), dp(16), dp(16), dp(16))
            row.requireViewById<View>(R.id.catalog_next).isVisible = false
            title.setTextAppearance(M.style.TextAppearance_Material3_TitleLarge)
            title.setTextColor(color(M.attr.colorOnSurface))
            badge.backgroundTintList = android.content.res.ColorStateList.valueOf(color(M.attr.colorPrimaryContainer))
            badge.setTextColor(color(M.attr.colorOnPrimaryContainer))
        }
        parent.addView(row)
        return row
    }

    private fun reader(item: LicenseEntry) {
        toolbar.title = item.title
        val meta = card(content)
        row(meta, item, true)
        val body = layoutInflater.inflate(R.layout.license_body, content, false)
        val text = body.requireViewById<TextView>(R.id.license_text)
        val copy = toolbar.menu.add(android.R.string.copy)
        copy.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        copy.setOnMenuItemClickListener {
            getSystemService(ClipboardManager::class.java)?.let { clipboard ->
                clipboard.setPrimaryClip(ClipData.newPlainText(item.title, text.text.toString()))
                Snackbar.make(content, R.string.catalog_copied, Snackbar.LENGTH_SHORT).show()
            }
            true
        }
        fun display() {
            val original = try {
                item.read()
            } catch (_: IOException) {
                null
            }
            copy.isEnabled = original != null
            text.text = original ?: getString(R.string.license_cannot_read)
        }
        content.addView(body)
        display()
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun label(value: String) = TextView(this).apply {
        setTextAppearance(M.style.TextAppearance_Material3_BodyMedium)
        setTextColor(color(M.attr.colorOnSurfaceVariant))
        text = value
    }

    private fun color(attribute: Int) = MaterialColors.getColor(this, attribute, "Licenses")

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun readAsset(path: String) = assets.open(path).bufferedReader().use { it.readText() }
}
