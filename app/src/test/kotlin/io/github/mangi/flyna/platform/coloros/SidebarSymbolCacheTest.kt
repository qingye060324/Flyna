package io.github.mangi.flyna.platform.coloros

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SidebarSymbolCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val symbols = mapOf(
        "panelGap" to "Lexample/Size;->getPanelGap()I",
        "resource" to "Lexample/Resource;->instance:Lexample/Predicates;",
        "landscape" to "Lexample/Predicates;->landscape()Z",
        "portrait" to "Lexample/Predicates;->portrait()Z",
        "hover" to "Lexample/Predicates;->hover(Z)Z",
        "shadowKind" to "available",
        "shadowSetup" to "Lexample/Shadow;->setup(Landroid/view/View;)V",
        "shadowUpdate" to "Lexample/Shadow;->update(Landroid/view/View;F)V",
        "unit" to "Lexample/Unit;->instance:Lexample/Unit;",
        "blurKind" to "platform",
        "blurAttach" to "Lexample/Blur;->attach(Landroid/view/View;ZZ)Z",
        "blurUpdate" to "Lexample/Blur;->update(F)V",
        "blurClose" to "Lexample/Blur;->close()V",
        "hostKind" to "named",
    )

    private val obfuscatedHost = mapOf(
        "hostKind" to "obfuscated",
        "allAppInflate" to "Lexample/Inflate;->b(Landroid/view/View;)V",
        "allAppCancelSearch" to "Lexample/AllPanel;->b(Lexample/AllPanel;)V",
        "allAppClickField" to "Lexample/Adapter;->b:Lexample/Func2;",
        "searchCurrentList" to "Lexample/Search;->h()Ljava/util/List;",
        "searchRouterLazy" to "Lexample/Search;->b:Lkotlin/Lazy;",
        "searchStateField" to "Lexample/Search;->I:Z",
        "searchDataLoadedField" to "Lexample/Search;->d:Z",
        "entryAliasField" to "Lexample/ItemBean;->a:Ljava/lang/String;",
        "entryLabelField" to "Lexample/ItemBean;->b:Ljava/lang/String;",
        "entryIconResField" to "Lexample/ItemBean;->c:I",
        "entryTypeField" to "Lexample/ItemBean;->m:I",
        "entryPkgField" to "Lexample/EntryBean;->p:Ljava/lang/String;",
        "entryActivityField" to "Lexample/EntryBean;->q:Ljava/lang/String;",
        "entryCategoryField" to "Lexample/EntryBean;->t:I",
        "entryDisplayedField" to "Lexample/EntryBean;->u:Z",
        "entryHiddenField" to "Lexample/EntryBean;->w:Z",
        "entryUserIdField" to "Lexample/EntryBean;->A:I",
        "isClonedMethod" to "Lexample/Platform;->c(I)Z",
        "shownToolsMethod" to "Lexample/Helper;->d()Ljava/util/List;",
        "proxyDataMethod" to "Lexample/Proxy;->f()Ljava/util/concurrent/CopyOnWriteArrayList;",
        "launchAppMethod" to "Lexample/Route;->f(Lexample/EntryBean;)V",
        "launchToolShortcutMethod" to "Lexample/Runner;->invoke()Ljava/lang/Object;",
        "recentKind" to "available",
        "recentAppsMethod" to "Lexample/Recent\$Companion;->g()Ljava/util/ArrayList;",
    )

    @Test fun cacheRoundTripsAndRejectsOtherHostOrRule() {
        val file = temporary.newFile()
        SidebarSymbolCache.write(file, "host-rule", symbols)
        assertEquals(symbols, SidebarSymbolCache.read(file, "host-rule"))
        assertNull(SidebarSymbolCache.read(file, "other-host-rule"))
    }

    @Test fun incompleteUnknownAndMalformedMembersAreRejectedBeforeDexParsing() {
        val file = temporary.newFile()
        for (invalid in listOf(
            symbols - "hover", symbols + ("unknown" to "value"),
            symbols - "panelGap",
            symbols - "hostKind",
            symbols + ("hostKind" to "unknown"),
            symbols + ("blurKind" to "unknown"),
            symbols + ("hover" to "Lexample/Predicates;->hover(Z)"),
            symbols + ("hover" to "Lexample/Predicates;->hover(V)Z"),
            symbols + ("unit" to "Lexample/Unit;->instance:V"),
        )) {
            SidebarSymbolCache.write(file, "identity", invalid)
            assertNull(SidebarSymbolCache.read(file, "identity"))
        }
    }

    @Test fun unavailableBlurHasNoCallableBlurMembers() {
        val file = temporary.newFile()
        val unavailable = symbols - setOf("blurAttach", "blurUpdate", "blurClose") + ("blurKind" to "unavailable")
        SidebarSymbolCache.write(file, "identity", unavailable)
        assertEquals(unavailable, SidebarSymbolCache.read(file, "identity"))
    }

    @Test fun unavailableShadowHasNoCallableShadowMembers() {
        val file = temporary.newFile()
        val unavailable = symbols - setOf("shadowSetup", "shadowUpdate") + ("shadowKind" to "unavailable")
        SidebarSymbolCache.write(file, "identity", unavailable)
        assertEquals(unavailable, SidebarSymbolCache.read(file, "identity"))
        val withoutEffects = unavailable - setOf("blurAttach", "blurUpdate", "blurClose") + ("blurKind" to "unavailable")
        SidebarSymbolCache.write(file, "identity", withoutEffects)
        assertEquals(withoutEffects, SidebarSymbolCache.read(file, "identity"))
    }

    @Test fun partialUnknownAndLegacyShadowShapesAreRejected() {
        val file = temporary.newFile()
        val unavailable = symbols - setOf("shadowSetup", "shadowUpdate") + ("shadowKind" to "unavailable")
        for (invalid in listOf(
            symbols - "shadowSetup",
            symbols - "shadowUpdate",
            symbols - setOf("shadowSetup", "shadowUpdate"),
            unavailable + ("shadowSetup" to symbols.getValue("shadowSetup")),
            unavailable + ("shadowUpdate" to symbols.getValue("shadowUpdate")),
            symbols + ("shadowKind" to "unavailable"),
            symbols + ("shadowKind" to "unknown"),
            symbols - "shadowKind",
            unavailable - "shadowKind",
        )) {
            SidebarSymbolCache.write(file, "identity", invalid)
            assertNull(SidebarSymbolCache.read(file, "identity"))
        }
    }

    @Test fun platformDefaultsAndStatic5RequireTheCompletePlatformShape() {
        val file = temporary.newFile()
        val defaults = symbols + mapOf(
            "blurKind" to "platform-default",
            "blurAttach" to "Lexample/Blur;->attachDefault(Lexample/Blur;Landroid/view/View;ZZIILjava/lang/Object;)Z",
        )
        SidebarSymbolCache.write(file, "identity", defaults)
        assertEquals(defaults, SidebarSymbolCache.read(file, "identity"))

        val static5 = symbols + mapOf(
            "blurKind" to "platform-static5",
            "blurAttach" to "Lexample/Blur;->e(Lexample/Blur;Landroid/view/View;ZII)Z",
        )
        SidebarSymbolCache.write(file, "identity", static5)
        assertEquals(static5, SidebarSymbolCache.read(file, "identity"))

        for (invalid in listOf(
            defaults - "blurAttach",
            defaults - "blurUpdate",
            defaults - "blurClose",
            defaults + ("blurSupports" to "Lexample/Blur;->supports()Z"),
            defaults + ("blurKind" to "platform-mode"),
        )) {
            SidebarSymbolCache.write(file, "identity", invalid)
            assertNull(SidebarSymbolCache.read(file, "identity"))
        }
    }

    @Test fun legacyShapeRequiresSupportsInsteadOfClose() {
        val file = temporary.newFile()
        val legacy = symbols - "blurClose" + mapOf("blurKind" to "legacy", "blurSupports" to "Lexample/Blur;->supports()Z")
        SidebarSymbolCache.write(file, "identity", legacy)
        assertEquals(legacy, SidebarSymbolCache.read(file, "identity"))
        SidebarSymbolCache.write(file, "identity", legacy + ("blurClose" to "Lexample/Blur;->close()V"))
        assertNull(SidebarSymbolCache.read(file, "identity"))
    }

    @Test fun obfuscatedHostCacheRoundTripsAndRejectsIncomplete() {
        val file = temporary.newFile()
        val full = symbols + obfuscatedHost
        SidebarSymbolCache.write(file, "identity", full)
        assertEquals(full, SidebarSymbolCache.read(file, "identity"))

        val withoutRecent = full - "recentAppsMethod" + ("recentKind" to "unavailable")
        SidebarSymbolCache.write(file, "identity", withoutRecent)
        assertEquals(withoutRecent, SidebarSymbolCache.read(file, "identity"))

        for (invalid in listOf(
            full - "allAppInflate",
            full - "recentKind",
            withoutRecent + ("recentAppsMethod" to full.getValue("recentAppsMethod")),
        )) {
            SidebarSymbolCache.write(file, "identity", invalid)
            assertNull(SidebarSymbolCache.read(file, "identity"))
        }
    }
}
