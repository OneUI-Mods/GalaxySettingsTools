package net.ryuya_dev.galaxysettingstools

import android.content.res.Configuration
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.os.Trace
import android.util.TypedValue
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

internal object NavigationPreviewResources {
    private data class BitmapResource(
        val id: Int,
        val source: String,
        val name: String,
        val density: Int,
        val data: Int,
    )

    private data class BoundPreview(
        val resource: BitmapResource,
        val bitmap: WeakReference<BitmapDrawable>,
        val configuration: Configuration,
    ) {
        fun matches(next: BitmapResource, image: ImageView): Boolean {
            val previous = bitmap.get() ?: return false
            val changes = configuration.diff(image.resources.configuration)
            val allowedChanges = NavigationOverlayAssets.CONFIG_ASSETS_PATHS or
                NavigationOverlayAssets.CONFIG_WINDOW_CONFIGURATION
            return resource == next && image.drawable === previous && changes and allowedChanges.inv() == 0
        }
    }

    fun install(loader: ClassLoader, selector: Class<*>): Boolean = runCatching {
        val update = selector.getDeclaredMethod("updatePreviewResources")
        val preview = selector.getDeclaredField("mShowNavigationBarImg").apply { isAccessible = true }
        val assets = NavigationOverlayAssets(loader)
        val bound = WeakHashMap<ImageView, BoundPreview>()
        val main = Looper.getMainLooper()
        val hookedClasses = HashSet<Class<*>>()
        val hookedMethods = HashSet<Method>()
        var active: ImageView? = null

        val reuse = ModernHook.Around { chain ->
            val image = active
            if (image == null || chain.thisObject !== image || Looper.myLooper() !== main) {
                return@Around chain.proceed()
            }
            val id = chain.args[0] as Int
            val bitmapResource = runCatching {
                val resources = image.resources
                val value = TypedValue()
                resources.getValue(id, value, true)
                val name = value.string?.toString() ?: return@runCatching null
                if (!name.endsWith(".webp")) return@runCatching null
                val source = assets.sourceForCookie(resources.assets, value.assetCookie)
                    ?: return@runCatching null
                BitmapResource(id, source, name, value.density, value.data)
            }.getOrNull()
            if (bitmapResource != null && bound[image]?.matches(bitmapResource, image) == true) {
                Trace.beginSection("SettingsTools#reuseNavigationPreview")
                Trace.endSection()
                return@Around null
            }
            val result = chain.proceed()
            val drawable = image.drawable as? BitmapDrawable
            if (bitmapResource == null || drawable == null) {
                bound.remove(image)
            } else {
                bound[image] = BoundPreview(
                    bitmapResource, WeakReference(drawable), Configuration(image.resources.configuration)
                )
            }
            result
        }
        ModernHook.aroundMethod(update) { chain ->
            if (Looper.myLooper() !== main) return@aroundMethod chain.proceed()
            val image = chain.thisObject?.let { preview.get(it) as? ImageView }
            if (image != null && hookedClasses.add(image.javaClass)) {
                // AppCompat may override the method without delegating to ImageView.
                runCatching {
                    val method = image.javaClass.getMethod("setImageResource", Int::class.javaPrimitiveType)
                    if (hookedMethods.add(method)) ModernHook.aroundMethod(method, reuse)
                }.onFailure {
                    HookEntry.log("NAVIGATION_PREVIEW_IMAGE_HOOK " + it.javaClass.simpleName)
                }
            }
            val outer = active
            active = image
            try {
                chain.proceed()
            } finally {
                active = outer
            }
        }
        ModernHook.deoptimize(update)
        true
    }.onFailure {
        HookEntry.log("NAVIGATION_PREVIEW_REUSE_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(false)
}
