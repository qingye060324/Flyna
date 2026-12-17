package io.github.mangi.flyna.platform.coloros

import android.view.View
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * 通过反射连接侧边栏模糊管理器，不把厂商私有工具类变成模块依赖。
 * ColorOS 17 将静态工具调用改为实例管理器，并在小版本间使用过静态桥接或默认参数桥接。
 */
internal class ColorOsSidebarBlur(
    target: ColorOsSidebarVisualTarget.Blur?,
) {
    private val legacy = if (target == null || target.kind != ColorOsSidebarVisualTarget.BlurKind.LEGACY) null else LegacyBlur(
        checkNotNull(target.supports), target.attach, target.update,
    )
    private val platform = if (target == null || target.kind == ColorOsSidebarVisualTarget.BlurKind.LEGACY) null else PlatformBlur(
        target.attachOwner.getDeclaredConstructor().apply { isAccessible = true }.newInstance(),
        target.attach, target.kind, target.update, checkNotNull(target.close),
    )

    val available: Boolean
        get() = legacy != null || platform != null

    fun attach(view: View): Session? =
        platform?.attach(view)?.let { PlatformSession(it) }
            ?: legacy?.attach(view)?.let { LegacySession(legacy, view, it) }

    fun close() { platform?.close() }

    internal interface Session {
        fun update(alpha: Float)

        fun close()
    }

    private class PlatformSession(
        private val helper: PlatformBlur,
    ) : Session {
        override fun update(alpha: Float) = helper.update(alpha)

        override fun close() = helper.close()
    }

    private class LegacySession(
        private val helper: LegacyBlur,
        private val view: View,
        private val manager: Any,
    ) : Session {
        override fun update(alpha: Float) = helper.update(view, manager, alpha)

        override fun close() = Unit
    }

    private class PlatformBlur(
        private val instance: Any,
        private val attachMethod: Method,
        private val kind: ColorOsSidebarVisualTarget.BlurKind,
        private val updateMethod: Method,
        private val closeMethod: Method,
    ) {
        private var attached = false

        fun attach(view: View): PlatformBlur? {
            attached = true
            var success = false
            try {
                // default 与 static5 均通过 bitmask 默认参数桥保持默认背景与全开状态。
                success = when (kind) {
                    ColorOsSidebarVisualTarget.BlurKind.PLATFORM_DEFAULT ->
                        attachMethod.invokeUnwrapped(null, instance, view, true, true, 0, 8, null) == true
                    ColorOsSidebarVisualTarget.BlurKind.PLATFORM_STATIC5 ->
                        attachMethod.invokeUnwrapped(null, instance, view, true, 0, 12) == true
                    ColorOsSidebarVisualTarget.BlurKind.PLATFORM ->
                        attachMethod.invokeUnwrapped(instance, view, true, true) == true
                    ColorOsSidebarVisualTarget.BlurKind.LEGACY -> false
                }
                return if (success) this else null
            } finally {
                if (!success) close()
            }
        }

        fun update(alpha: Float) {
            updateMethod.invokeUnwrapped(instance, alpha)
        }

        fun close() {
            if (!attached) return
            attached = false
            closeMethod.invokeUnwrapped(instance)
        }
    }

    private class LegacyBlur(
        private val supports: Method,
        private val create: Method,
        private val updateMethod: Method,
    ) {
        fun attach(view: View): Any? {
            if (supports.invokeUnwrapped(null) != true) return null
            return create.invokeUnwrapped(null, view, false, false)
        }

        fun update(view: View, manager: Any, alpha: Float) {
            updateMethod.invokeUnwrapped(null, view, manager, alpha)
        }
    }
}

private fun Method.invokeUnwrapped(receiver: Any?, vararg arguments: Any?): Any? =
    try {
        invoke(receiver, *arguments)
    } catch (exception: InvocationTargetException) {
        throw exception.targetException
    }
