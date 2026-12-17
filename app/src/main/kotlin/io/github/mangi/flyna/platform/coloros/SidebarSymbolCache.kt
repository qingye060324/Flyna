package io.github.mangi.flyna.platform.coloros

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

internal object SidebarSymbolCache {
    private val fieldKeys = setOf(
        "resource",
        "unit",
        "allAppClickField",
        "searchRouterLazy",
        "searchStateField",
        "searchDataLoadedField",
        "entryAliasField",
        "entryLabelField",
        "entryIconResField",
        "entryTypeField",
        "entryPkgField",
        "entryActivityField",
        "entryCategoryField",
        "entryDisplayedField",
        "entryHiddenField",
        "entryUserIdField",
    )

    private val obfuscatedHostKeys = setOf(
        "allAppInflate",
        "allAppCancelSearch",
        "allAppClickField",
        "searchCurrentList",
        "searchRouterLazy",
        "searchStateField",
        "searchDataLoadedField",
        "entryAliasField",
        "entryLabelField",
        "entryIconResField",
        "entryTypeField",
        "entryPkgField",
        "entryActivityField",
        "entryCategoryField",
        "entryDisplayedField",
        "entryHiddenField",
        "entryUserIdField",
        "isClonedMethod",
        "shownToolsMethod",
        "proxyDataMethod",
        "launchAppMethod",
        "launchToolShortcutMethod",
        "recentKind",
    )

    fun read(file: File, identity: String): Map<String, String>? {
        if (!file.isFile || file.length() > 32_768) return null
        val properties = Properties()
        try { file.inputStream().use { properties.load(it) } } catch (_: IllegalArgumentException) { return null }
        if (properties.remove("identity") != identity) return null
        val map = properties.stringPropertyNames().associateWith { properties.getProperty(it) }
        val required = setOf("panelGap", "resource", "landscape", "portrait", "hover", "unit", "shadowKind", "blurKind", "hostKind")
        val shadow = when (map["shadowKind"]) {
            "available" -> setOf("shadowSetup", "shadowUpdate")
            "unavailable" -> emptySet()
            else -> return null
        }
        val blur = when (map["blurKind"]) {
            "platform", "platform-default", "platform-static5" -> setOf("blurAttach", "blurUpdate", "blurClose")
            "legacy" -> setOf("blurAttach", "blurUpdate", "blurSupports")
            "unavailable" -> emptySet()
            else -> return null
        }
        val host = when (map["hostKind"]) {
            "named" -> emptySet()
            "obfuscated" -> {
                val recent = when (map["recentKind"]) {
                    "available" -> setOf("recentAppsMethod")
                    "unavailable" -> emptySet()
                    else -> return null
                }
                obfuscatedHostKeys + recent
            }
            else -> return null
        }
        val expected = required + shadow + blur + host
        if (map.keys != expected) return null
        // 在交给 DexKit 描述符解析器之前拒绝损坏的缓存，避免其格式错误 Error。
        val objectType = "L[A-Za-z0-9_/$]+;"
        val type = "\\[*(?:[ZBCSIJFD]|$objectType)"
        val member = "$objectType->(?:<init>|[A-Za-z0-9_$]+)"
        val field = Regex("$member:$type")
        val method = Regex("$member\\((?:$type)*\\)(?:V|$type)")
        val kindKeys = setOf("shadowKind", "blurKind", "hostKind", "recentKind")
        if (map.filterKeys { it !in kindKeys }.any { (key, value) ->
                !(if (key in fieldKeys) field else method).matches(value)
            }) return null
        return map
    }

    fun write(file: File, identity: String, symbols: Map<String, String>) {
        val directory = checkNotNull(file.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("SIDEBAR_CACHE_DIRECTORY_FAILED")
        val temporary = File.createTempFile("sidebar-", ".tmp", directory)
        try {
            val properties = Properties().apply { putAll(symbols); setProperty("identity", identity) }
            temporary.outputStream().use { properties.store(it, null) }
            if (!temporary.renameTo(file)) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temporary.exists() && !temporary.delete()) throw IOException("SIDEBAR_CACHE_CLEANUP_FAILED")
        }
    }
}
