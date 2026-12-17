package io.github.mangi.flyna.platform.coloros

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.UserHandle
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import io.github.mangi.flyna.apps.SelectableEntry
import io.github.mangi.flyna.config.PinnedTarget
import io.github.mangi.flyna.config.PinnedTargetCodec
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.Executors

/** 侧边栏目录及执行适配；不保存原生条目，不自行初始化厂商数据所有者。 */
internal class ColorOsSidebarEntries(
    private val context: Context,
    loader: ClassLoader,
    visualTarget: ColorOsSidebarVisualTarget?,
) {
    private val host = visualTarget?.host
    private val helperClass = loader.loadClass("com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.EntryBeanHelper")
    private val namedActive: Method? = if (host == null) helperClass.getMethod("getActiveInstance") else null
    private val staticActiveField: Field? = if (host != null) {
        helperClass.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == helperClass }.apply { isAccessible = true }
    } else null
    private val namedTools: Method? = if (host == null) helperClass.getMethod("getAllAppListForTool") else null
    private val namedApps: Method? = if (host == null) helperClass.getMethod("getShownShortcuts") else null
    private val namedShownApps: Method? = if (host == null) helperClass.getMethod("getShownApps") else null
    private val shortcutProxyField: Field? = if (host != null) {
        loader.loadClass("com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.proxies.ShortcutProxy").let { proxyClass ->
            proxyClass.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == proxyClass }.apply { isAccessible = true }
        }
    } else null
    private val launcherAppProxyField: Field? = if (host != null) {
        loader.loadClass("com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.proxies.LauncherAppProxy").let { proxyClass ->
            proxyClass.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == proxyClass }.apply { isAccessible = true }
        }
    } else null

    private val beanClass = loader.loadClass(ColorOsAllAppsContent.BEAN_CLASS)
    private val namedType: Method? = if (host == null) beanClass.getMethod("getType") else null
    private val namedCategory: Method? = if (host == null) beanClass.getMethod("getCategory") else null
    private val namedAlias: Method? = if (host == null) beanClass.getMethod("getAlias") else null
    private val namedLabel: Method? = if (host == null) beanClass.getMethod("getLabel") else null
    private val namedPkg: Method? = if (host == null) beanClass.getMethod("getPkg") else null
    private val namedActivity: Method? = if (host == null) beanClass.getMethod("getActivity") else null
    private val namedCloned: Method? = if (host == null) beanClass.getMethod("isCloned") else null
    private val namedCloneUserId: Method? = if (host == null) beanClass.getMethod("getMutiUserId") else null
    private val namedHidden: Method? = if (host == null) beanClass.getMethod("isHidden") else null
    private val namedIconRes: Method? = if (host == null) beanClass.getMethod("getIconRes") else null

    private val routeClass = loader.loadClass("com.oplus.smartsidebar.panelview.edgepanel.utils.PageRoutUtils")
    private val namedLaunchTool: Method? = if (host == null) routeClass.getMethod("startSysTool", beanClass) else null
    private val namedLaunchShortcut: Method? = if (host == null) routeClass.getMethod("startShortcut", beanClass) else null
    private val namedLaunchApp: Method? = if (host == null) routeClass.getMethod("startNormalApp", beanClass) else null
    private val runnerCtor: Constructor<*>? = host?.let {
        it.launchToolShortcutMethod.declaringClass.getConstructor(Integer.TYPE)
    }
    private val runnerBeanField: Field? = host?.let {
        it.launchToolShortcutMethod.declaringClass.declaredFields
            .single { f -> !Modifier.isStatic(f.modifiers) && f.type == beanClass }
            .apply { isAccessible = true }
    }

    private val shortcutClass = loader.loadClass("com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.ShortcutEntryHelper")
    private val namedShortcuts: Method? = if (host == null) shortcutClass.getMethod("getActiveInstance") else null
    private val staticShortcutsField: Field? = if (host != null) {
        shortcutClass.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == shortcutClass }.apply { isAccessible = true }
    } else null
    private val shortcutMethod: Method = if (host == null) {
        shortcutClass.getMethod("getShortcut", String::class.java)
    } else {
        shortcutClass.declaredMethods.single {
            !Modifier.isStatic(it.modifiers) && it.parameterCount == 1 &&
                it.parameterTypes[0] == String::class.java && it.returnType != Void.TYPE
        }.apply { isAccessible = true }
    }
    private val namedShortcutIcon: Method? = if (host == null) shortcutMethod.returnType.getMethod("getIcon") else null
    private val shortcutIconField: Field? = if (host != null) {
        shortcutMethod.returnType.declaredFields
            .single { !Modifier.isStatic(it.modifiers) && it.type == ByteArray::class.java }
            .apply { isAccessible = true }
    } else null

    private val handlerClass = loader.loadClass(ColorOsAllAppsContent.HANDLER_CLASS)
    private val mainClass = loader.loadClass(ColorOsAllAppsContent.MAIN_CLASS)
    private val namedHandler: Any? = if (host == null) handlerClass.getField("INSTANCE").get(null) else null
    private val namedGetMain: Method? = if (host == null) handlerClass.getMethod("getMPanelMainView") else null
    private val staticMainField: Field? = if (host != null) {
        handlerClass.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == mainClass }.apply { isAccessible = true }
    } else null
    private val getState = mainClass.getMethod("getMState")

    private fun activeInstance(): Any? =
        if (host == null) namedActive!!.call(null) else staticActiveField!!.get(null)

    private fun mainView(): Any? =
        if (host == null) namedGetMain!!.call(namedHandler) else staticMainField!!.get(null)

    fun ready(): Boolean = activeInstance() != null && mainView() != null

    fun sidebarHidden(): Boolean = mainView()?.let { (getState.call(it) as? Enum<*>)?.name } == "FLOAT_BAR_SHOWING"

    private fun beanPkg(bean: Any): String? =
        (if (host == null) namedPkg!!.call(bean) else host.entryPkgField.get(bean)) as? String

    private fun beanActivity(bean: Any): String? =
        (if (host == null) namedActivity!!.call(bean) else host.entryActivityField.get(bean)) as? String

    private fun beanLabel(bean: Any): String? =
        (if (host == null) namedLabel!!.call(bean) else host.entryLabelField.get(bean)) as? String

    private fun beanAlias(bean: Any): String? =
        (if (host == null) namedAlias!!.call(bean) else host.entryAliasField.get(bean)) as? String

    private fun beanType(bean: Any): Int? =
        if (host == null) namedType!!.call(bean) as? Int else host.entryTypeField.getInt(bean)

    private fun beanCategory(bean: Any): Int? =
        if (host == null) namedCategory!!.call(bean) as? Int else host.entryCategoryField.getInt(bean)

    private fun beanUserId(bean: Any): Int? =
        if (host == null) namedCloneUserId!!.call(bean) as? Int else host.entryUserIdField.getInt(bean)

    private fun beanHidden(bean: Any): Boolean =
        if (host == null) namedHidden!!.call(bean) == true else host.entryHiddenField.getBoolean(bean)

    private fun beanIconRes(bean: Any): Int =
        if (host == null) namedIconRes!!.call(bean) as Int else host.entryIconResField.getInt(bean)

    private fun beanCloned(bean: Any): Boolean =
        if (host == null) {
            namedCloned!!.call(bean) == true
        } else {
            val uid = host.entryUserIdField.getInt(bean)
            host.isClonedMethod.call(null, uid) == true
        }

    /** 与原生全部面板一致，在工作线程获取目录；图标压到固定上限后才跨进程传输。 */
    fun load(userId: Int): List<SelectableEntry> = entries(includeClones = true).mapNotNull { bean ->
        val target = target(bean, userId) ?: return@mapNotNull null
        val packageName = beanPkg(bean) ?: ""
        val cloneInfo = if (target.kind == PinnedTarget.Kind.CloneApp) {
            clonedActivityInfo(bean, packageName) ?: return@mapNotNull null
        } else null
        val title = beanLabel(bean)?.takeIf { it.isNotBlank() }
            ?: cloneInfo?.label?.toString()?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        SelectableEntry(
            target,
            title.take(160),
            packageName.take(256),
            icon(bean, target, packageName, cloneInfo),
            cloneInfo?.let(::cloneBadge),
        )
    }.distinctBy(SelectableEntry::target).also { require(it.size <= SidebarEntryProtocol.MAX_ENTRIES) }

    /** 目录查询在工作线程完成；主线程只校验已解析条目并调用原生路由。 */
    fun resolve(target: PinnedTarget.Sidebar): Any? =
        entries(includeClones = target.kind == PinnedTarget.Kind.CloneApp)
            .firstOrNull { target(it, target.userId) == target }

    fun launch(target: PinnedTarget.Sidebar, current: Any): Boolean {
        if (!beanClass.isInstance(current) || target(current, target.userId) != target) return false
        if (host == null) {
            when (target.kind) {
                PinnedTarget.Kind.Tool -> namedLaunchTool!!
                PinnedTarget.Kind.Shortcut -> namedLaunchShortcut!!
                PinnedTarget.Kind.AppEntry, PinnedTarget.Kind.CloneApp -> namedLaunchApp!!
            }.call(null, current)
        } else {
            when (target.kind) {
                PinnedTarget.Kind.AppEntry, PinnedTarget.Kind.CloneApp -> host.launchAppMethod.call(null, current)
                PinnedTarget.Kind.Shortcut, PinnedTarget.Kind.Tool -> {
                    val tag = if (target.kind == PinnedTarget.Kind.Shortcut) 0 else 1
                    val runner = runnerCtor!!.newInstance(tag)
                    runnerBeanField!!.set(runner, current)
                    launchExecutor.execute { host.launchToolShortcutMethod.call(runner) }
                }
            }
        }
        return true
    }

    private fun entries(includeClones: Boolean): List<Any> {
        val owner = activeInstance() ?: throw IllegalStateException("SIDEBAR_ENTRIES_NOT_READY")
        val raw = if (host == null) {
            (namedTools!!.call(owner) as? List<*>).orEmpty() +
                (namedApps!!.call(owner) as? List<*>).orEmpty() +
                if (includeClones) {
                    (namedShownApps!!.call(owner) as? List<*>).orEmpty().filter { bean ->
                        bean != null && beanClass.isInstance(bean) && beanCloned(bean)
                    }
                } else emptyList()
        } else {
            val toolsList = (host.shownToolsMethod.call(null) as? List<*>).orEmpty()
            val shortcutsList = (shortcutProxyField!!.get(null)?.let { host.proxyDataMethod.call(it) } as? List<*>).orEmpty()
                .filter { bean -> bean != null && beanClass.isInstance(bean) && host.entryDisplayedField.getBoolean(bean) }
            val clonesList = if (includeClones) {
                (launcherAppProxyField!!.get(null)?.let { host.proxyDataMethod.call(it) } as? List<*>).orEmpty()
                    .filter { bean ->
                        bean != null && beanClass.isInstance(bean) &&
                            host.entryDisplayedField.getBoolean(bean) && beanCloned(bean)
                    }
            } else emptyList()
            toolsList + shortcutsList + clonesList
        }
        return raw.filterNotNull().filter(beanClass::isInstance)
    }

    private fun target(bean: Any, userId: Int): PinnedTarget.Sidebar? {
        if (beanHidden(bean)) return null
        val kind = SidebarEntryKind.fromNative(
            type = beanType(bean) ?: return null,
            category = beanCategory(bean) ?: return null,
            isCloned = beanCloned(bean),
            entryUserId = beanUserId(bean) ?: return null,
            ownerUserId = userId,
        ) ?: return null
        val value = beanAlias(bean) ?: return null
        val result = PinnedTarget.Sidebar(kind, value, userId)
        return result.takeIf { PinnedTargetCodec.decode(PinnedTargetCodec.encode(it)) == it }
    }

    private fun icon(bean: Any, target: PinnedTarget.Sidebar, packageName: String, cloneInfo: LauncherActivityInfo?): Bitmap {
        val drawable: Drawable? = when (target.kind) {
            PinnedTarget.Kind.Tool -> {
                val id = beanIconRes(bean)
                if (id == 0) null else context.getDrawable(id)
            }
            // 角标单独生成，避免圆形图标裁剪时切掉右下角。
            PinnedTarget.Kind.CloneApp -> try {
                cloneInfo?.getIcon(context.resources.displayMetrics.densityDpi)
            } catch (_: RuntimeException) { null }
            else -> {
                val owner = if (host == null) namedShortcuts!!.call(null) else staticShortcutsField!!.get(null)
                val source = owner?.let { shortcutMethod.call(it, target.alias) }
                val bytes = source?.let {
                    if (host == null) namedShortcutIcon!!.call(it) else shortcutIconField!!.get(it)
                } as? ByteArray
                val bitmap = bytes?.takeIf { it.size <= 1_048_576 }?.let {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(it, 0, it.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else {
                        val options = BitmapFactory.Options().apply {
                            // Options 默认值是 0；解码器会归一化，但这里的采样计算需要正除数。
                            inSampleSize = 1
                            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > SidebarEntryProtocol.ICON_SIZE * 2) inSampleSize *= 2
                        }
                        BitmapFactory.decodeByteArray(it, 0, it.size, options)
                    }
                }
                bitmap?.toDrawable(context.resources)
            }
        }
        val source = drawable ?: try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            context.packageManager.defaultActivityIcon
        }
        return source.toIconBitmap()
    }

    /** 让系统在透明底图上绘制分身用户角标，位置与比例沿用系统徽标规则。 */
    private fun cloneBadge(info: LauncherActivityInfo): Bitmap? {
        val size = SidebarEntryProtocol.ICON_SIZE
        val blank = createBitmap(size, size, Bitmap.Config.ARGB_8888).toDrawable(context.resources)
        val badged = try {
            context.packageManager.getUserBadgedIcon(blank, info.user)
        } catch (_: RuntimeException) {
            return null
        }
        if (badged === blank) return null
        return badged.toIconBitmap().takeIf { bitmap ->
            IntArray(size * size).also { bitmap.getPixels(it, 0, size, 0, 0, size, size) }.any { it ushr 24 != 0 }
        }
    }

    private fun Drawable.toIconBitmap(): Bitmap =
        createBitmap(SidebarEntryProtocol.ICON_SIZE, SidebarEntryProtocol.ICON_SIZE, Bitmap.Config.ARGB_8888).also {
            setBounds(0, 0, it.width, it.height)
            draw(Canvas(it))
        }

    private fun clonedActivityInfo(bean: Any, packageName: String): LauncherActivityInfo? {
        val userId = beanUserId(bean) ?: return null
        val activityName = beanActivity(bean) ?: return null
        if (userId !in 1..21_474) return null
        return try {
            context.getSystemService(LauncherApps::class.java)
                ?.getActivityList(packageName, UserHandle.getUserHandleForUid(userId * 100_000))
                ?.firstOrNull { it.componentName == ComponentName(packageName, activityName) }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun Method.call(receiver: Any?, vararg args: Any?): Any? = try {
        invoke(receiver, *args)
    } catch (exception: InvocationTargetException) {
        val cause = exception.cause
        if (cause is Error) throw cause
        throw exception
    }

    companion object {
        private val launchExecutor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "Flyna-EntryLaunch").apply { isDaemon = true }
        }
    }
}
