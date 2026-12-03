package net.ryuya_dev.galaxysettingstools

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Resolves the reviewed configuration observer layout in the stock Edge panel. */
internal class EdgePanelConfigurationContract private constructor(
    val classifier: Method,
    val context: Method,
    val configurationChanged: Method,
    val event: Constructor<*>,
    val isSkip: Field,
    val isInit: Field,
    val isRemake: Field,
    val isOrientationChanged: Field,
    val isNightChanged: Field,
    val lastNight: Field,
) {
    companion object {
        fun resolve(loader: ClassLoader): EdgePanelConfigurationContract {
            val service = loader.loadClass(
                "com.samsung.app.honeyspace.edge.edgepanel.app.CocktailBarService",
            )
            val observerField = service.getDeclaredField("configurationObserver")
            check(!Modifier.isStatic(observerField.modifiers))
            val observer = observerField.type
            val classifier = observer.getDeclaredMethod("a", observer, Configuration::class.java)
            val context = observer.getDeclaredMethod("b")
            check(Modifier.isStatic(classifier.modifiers) &&
                !Modifier.isStatic(context.modifiers) && Modifier.isPublic(context.modifiers) &&
                context.returnType == Context::class.java)

            // R8 shifts the two namespaces between Home builds. Read them from the
            // actual observer and its classifier return type, then check their layouts.
            val resultType = classifier.returnType
            val event = sibling(loader, resultType, "a")
            val callback = sibling(loader, observer, "n")
            check(event.superclass == resultType)
            check(ComponentCallbacks::class.java.isAssignableFrom(callback))
            val producer = loader.loadClass("kotlinx.coroutines.channels.ProducerScope")
            callback.getDeclaredConstructor(observer, producer)
            field(callback, "a", observer, final = true)
            field(callback, "b", producer, final = true)
            val configurationChanged = callback.getDeclaredMethod(
                "onConfigurationChanged", Configuration::class.java,
            )
            check(configurationChanged.returnType == Void.TYPE &&
                !Modifier.isStatic(configurationChanged.modifiers))

            val boolean = Boolean::class.javaPrimitiveType!!
            val constructor = event.getConstructor(
                Configuration::class.java, boolean, boolean, boolean, boolean, boolean,
            )
            field(event, "a", Configuration::class.java, final = true)
            val lastNight = field(observer, "i", boolean)
            check(!Modifier.isFinal(lastNight.modifiers))
            return EdgePanelConfigurationContract(
                classifier, context, configurationChanged, constructor,
                field(event, "b", boolean, final = true),
                field(event, "c", boolean, final = true),
                field(event, "d", boolean, final = true),
                field(event, "e", boolean, final = true),
                field(event, "f", boolean, final = true),
                lastNight,
            )
        }

        private fun sibling(loader: ClassLoader, anchor: Class<*>, name: String): Class<*> {
            val namespace = anchor.name.substringBeforeLast('.', "")
            check(namespace.isNotEmpty() && anchor.classLoader === loader)
            return loader.loadClass("$namespace.$name").also { check(it.classLoader === loader) }
        }

        private fun field(owner: Class<*>, name: String, type: Class<*>, final: Boolean = false): Field =
            owner.getDeclaredField(name).also {
                check(it.type == type && !Modifier.isStatic(it.modifiers))
                check(!final || Modifier.isFinal(it.modifiers))
                it.isAccessible = true
            }
    }
}
