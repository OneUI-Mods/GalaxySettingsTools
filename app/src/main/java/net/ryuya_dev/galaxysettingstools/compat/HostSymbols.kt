package net.ryuya_dev.galaxysettingstools.compat

internal object DexSymbols {
    fun findClass(name: String, initialize: Boolean, loader: ClassLoader?): Class<*> =
        Class.forName(name, initialize, loader)

    fun findClass(name: String) = findClass(name, false, null)

    fun findClass(name: String, loader: ClassLoader?): Class<*> = findClass(name, false, loader)
}

internal fun Class<*>.compatibleMethod(name: String?, vararg types: Class<*>?) =
    getMethod(requireNotNull(name), *types.map(::requireNotNull).toTypedArray())

internal fun Class<*>.compatibleDeclaredMethod(name: String?, vararg types: Class<*>?) =
    getDeclaredMethod(requireNotNull(name), *types.map(::requireNotNull).toTypedArray())

internal fun Class<*>.compatibleDeclaredField(name: String?) = getDeclaredField(requireNotNull(name))
internal fun Class<*>.compatibleField(name: String) = getField(name)
internal fun Class<*>.compatibleName() = name
