package io.github.mangi.flyna.platform.coloros

import android.annotation.SuppressLint
import android.view.View
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod

/** 只保存已经校验的成员；宿主单例与模糊实例在创建内容时才在主线程取得。 */
internal data class ColorOsSidebarVisualTarget(
    val panelGap: Method,
    val resource: Field,
    val landscape: Method,
    val portrait: Method,
    val hover: Method,
    val shadow: Shadow?,
    val unit: Field,
    val blur: Blur?,
    val host: HostBridge?,
) {
    enum class BlurKind { LEGACY, PLATFORM, PLATFORM_DEFAULT, PLATFORM_STATIC5 }

    data class Shadow(val setup: Method, val update: Method)

    data class Blur(
        val kind: BlurKind,
        val attachOwner: Class<*>,
        val attach: Method,
        val update: Method,
        val close: Method?,
        val supports: Method?,
    )

    data class HostBridge(
        val allAppInflate: Method,
        val allAppCancelSearch: Method,
        val allAppClickField: Field,
        val searchCurrentList: Method,
        val searchRouterLazy: Field,
        val searchStateField: Field,
        val searchDataLoadedField: Field,
        val entryAliasField: Field,
        val entryLabelField: Field,
        val entryIconResField: Field,
        val entryTypeField: Field,
        val entryPkgField: Field,
        val entryActivityField: Field,
        val entryCategoryField: Field,
        val entryDisplayedField: Field,
        val entryHiddenField: Field,
        val entryUserIdField: Field,
        val isClonedMethod: Method,
        val shownToolsMethod: Method,
        val proxyDataMethod: Method,
        val launchAppMethod: Method,
        val launchToolShortcutMethod: Method,
        val recentAppsMethod: Method?,
    )

    companion object {
        fun resolve(loader: ClassLoader, apk: File, cache: File, report: (String, Throwable?) -> Unit): ColorOsSidebarVisualTarget {
            val identity = DexApkIdentity.compute(apk, SidebarDexQuery.RULE_VERSION)
            ensureActive()
            // 描述符绑定在 Java 反射失败时也可能走 DexKit native 回退。
            System.loadLibrary("dexkit")
            val cached = try { SidebarSymbolCache.read(cache, identity) } catch (e: IOException) {
                report("SIDEBAR_DEX_CACHE_READ_FAILED", e)
                null
            }
            if (cached != null) {
                try {
                    return bind(loader, cached).also { report("SIDEBAR_DEX_CACHE_HIT", null) }
                } catch (e: ReflectiveOperationException) {
                    report("SIDEBAR_DEX_CACHE_REJECTED", e)
                } catch (e: IllegalArgumentException) {
                    report("SIDEBAR_DEX_CACHE_REJECTED", e)
                }
            }
            // 仅缓存失效时解析一次，use 负责释放；桌面进程的同名 apk.path 并非同一实例。
            @SuppressLint("DuplicateCreateDexKit")
            val symbols = DexKitBridge.create(apk.path).use { bridge ->
                bridge.setThreadNum(1)
                SidebarDexQuery.find(bridge, report)
            }
            ensureActive()
            val target = bind(loader, symbols)
            ensureActive()
            try { SidebarSymbolCache.write(cache, identity, symbols) } catch (e: IOException) {
                report("SIDEBAR_DEX_CACHE_WRITE_FAILED", e)
            }
            report("SIDEBAR_DEX_RESOLVED", null)
            return target
        }

        private fun bind(loader: ClassLoader, symbols: Map<String, String>): ColorOsSidebarVisualTarget {
            fun staticField(key: String): Field = DexField(symbols.getValue(key)).getFieldInstance(loader).apply {
                require(Modifier.isStatic(modifiers))
                isAccessible = true
            }
            fun instanceField(key: String): Field = DexField(symbols.getValue(key)).getFieldInstance(loader).apply {
                require(!Modifier.isStatic(modifiers))
                isAccessible = true
            }
            fun method(key: String, static: Boolean, result: Class<*>, vararg parameters: Class<*>): Method =
                DexMethod(symbols.getValue(key)).getMethodInstance(loader).apply {
                    require(Modifier.isStatic(modifiers) == static && returnType == result && parameterTypes.contentEquals(parameters))
                    isAccessible = true
                }
            fun anyMethod(key: String): Method = DexMethod(symbols.getValue(key)).getMethodInstance(loader).apply {
                isAccessible = true
            }

            val bool = java.lang.Boolean.TYPE
            val intType = Integer.TYPE
            val floatType = java.lang.Float.TYPE

            val panelGap = method("panelGap", true, intType)
            val resource = staticField("resource")
            val landscape = anyMethod("landscape").also {
                require(it.declaringClass == resource.type && it.returnType == bool && it.parameterCount == 0)
            }
            val predicateStatic = Modifier.isStatic(landscape.modifiers)
            val portrait = method("portrait", predicateStatic, bool).also { require(it.declaringClass == resource.type) }
            val hover = method("hover", predicateStatic, bool, bool).also { require(it.declaringClass == resource.type) }

            val shadow = when (symbols.getValue("shadowKind")) {
                "available" -> {
                    val setup = method("shadowSetup", true, Void.TYPE, View::class.java)
                    val update = method("shadowUpdate", true, Void.TYPE, View::class.java, floatType)
                    require(setup.declaringClass == update.declaringClass)
                    Shadow(setup, update)
                }
                "unavailable" -> null
                else -> throw IllegalArgumentException("SIDEBAR_DEX_SHADOW_KIND_INVALID")
            }
            val unit = staticField("unit")
            require(unit.type == unit.declaringClass)

            val blur = when (symbols.getValue("blurKind")) {
                "unavailable" -> null
                "legacy" -> {
                    val attach = anyMethod("blurAttach").also {
                        require(Modifier.isStatic(it.modifiers) &&
                            it.parameterTypes.contentEquals(arrayOf(View::class.java, bool, bool)) &&
                            it.returnType.name == "com.oplus.view.ViewRootManager")
                    }
                    val update = method("blurUpdate", true, Void.TYPE, View::class.java, attach.returnType, floatType)
                    val supports = method("blurSupports", true, bool)
                    require(update.declaringClass == attach.declaringClass && supports.declaringClass == attach.declaringClass)
                    Blur(BlurKind.LEGACY, attach.declaringClass, attach, update, null, supports)
                }
                "platform" -> {
                    val attach = method("blurAttach", false, bool, View::class.java, bool, bool)
                    val update = method("blurUpdate", false, Void.TYPE, floatType)
                    val close = method("blurClose", false, Void.TYPE)
                    val owner = attach.declaringClass
                    require(update.declaringClass == owner && close.declaringClass == owner)
                    owner.getDeclaredConstructor()
                    Blur(BlurKind.PLATFORM, owner, attach, update, close, null)
                }
                "platform-default" -> {
                    val owner = loader.loadClass(DexMethod(symbols.getValue("blurAttach")).className)
                    val attach = method("blurAttach", true, bool, owner, View::class.java, bool, bool, intType, intType, Any::class.java)
                        .also { require(it.isSynthetic && it.declaringClass == owner) }
                    val update = method("blurUpdate", false, Void.TYPE, floatType).also { require(it.declaringClass == owner) }
                    val close = method("blurClose", false, Void.TYPE).also { require(it.declaringClass == owner) }
                    owner.getDeclaredConstructor()
                    Blur(BlurKind.PLATFORM_DEFAULT, owner, attach, update, close, null)
                }
                "platform-static5" -> {
                    val owner = loader.loadClass(DexMethod(symbols.getValue("blurAttach")).className)
                    val attach = method("blurAttach", true, bool, owner, View::class.java, bool, intType, intType)
                        .also { require(it.declaringClass == owner) }
                    val update = method("blurUpdate", false, Void.TYPE, floatType).also { require(it.declaringClass == owner) }
                    val close = method("blurClose", false, Void.TYPE).also { require(it.declaringClass == owner) }
                    owner.getDeclaredConstructor()
                    Blur(BlurKind.PLATFORM_STATIC5, owner, attach, update, close, null)
                }
                else -> throw IllegalArgumentException("SIDEBAR_DEX_BLUR_KIND_INVALID")
            }

            val host = when (symbols.getValue("hostKind")) {
                "named" -> null
                "obfuscated" -> {
                    val beanClass = loader.loadClass("com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.models.beans.EntryBean")
                    val allClass = loader.loadClass(ColorOsAllAppsContent.ALL_CLASS)
                    val recentAppsMethod = when (symbols.getValue("recentKind")) {
                        "available" -> method("recentAppsMethod", true, ArrayList::class.java)
                        "unavailable" -> null
                        else -> throw IllegalArgumentException("SIDEBAR_DEX_RECENT_KIND_INVALID")
                    }
                    HostBridge(
                        allAppInflate = method("allAppInflate", false, Void.TYPE, View::class.java),
                        allAppCancelSearch = method("allAppCancelSearch", true, Void.TYPE, allClass),
                        allAppClickField = instanceField("allAppClickField"),
                        searchCurrentList = method("searchCurrentList", false, List::class.java),
                        searchRouterLazy = instanceField("searchRouterLazy"),
                        searchStateField = instanceField("searchStateField").also { require(it.type == bool) },
                        searchDataLoadedField = instanceField("searchDataLoadedField").also { require(it.type == bool) },
                        entryAliasField = instanceField("entryAliasField"),
                        entryLabelField = instanceField("entryLabelField"),
                        entryIconResField = instanceField("entryIconResField").also { require(it.type == intType) },
                        entryTypeField = instanceField("entryTypeField").also { require(it.type == intType) },
                        entryPkgField = instanceField("entryPkgField"),
                        entryActivityField = instanceField("entryActivityField"),
                        entryCategoryField = instanceField("entryCategoryField").also { require(it.type == intType) },
                        entryDisplayedField = instanceField("entryDisplayedField").also { require(it.type == bool) },
                        entryHiddenField = instanceField("entryHiddenField").also { require(it.type == bool) },
                        entryUserIdField = instanceField("entryUserIdField").also { require(it.type == intType) },
                        isClonedMethod = method("isClonedMethod", true, bool, intType),
                        shownToolsMethod = method("shownToolsMethod", true, List::class.java),
                        proxyDataMethod = method("proxyDataMethod", false, java.util.concurrent.CopyOnWriteArrayList::class.java),
                        launchAppMethod = method("launchAppMethod", true, Void.TYPE, beanClass),
                        launchToolShortcutMethod = method("launchToolShortcutMethod", false, Any::class.java),
                        recentAppsMethod = recentAppsMethod,
                    )
                }
                else -> throw IllegalArgumentException("SIDEBAR_DEX_HOST_KIND_INVALID")
            }

            return ColorOsSidebarVisualTarget(panelGap, resource, landscape, portrait, hover, shadow, unit, blur, host)
        }

        private fun ensureActive() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SIDEBAR_DEX_CANCELLED")
        }
    }
}
