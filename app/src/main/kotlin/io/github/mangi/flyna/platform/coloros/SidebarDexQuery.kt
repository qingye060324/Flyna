package io.github.mangi.flyna.platform.coloros

import java.io.InterruptedIOException
import java.lang.reflect.Modifier
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData

/** 从宿主调用关系定位，不以 Android SDK 或混淆名作为版本选择依据。 */
internal object SidebarDexQuery {
    const val RULE_VERSION = "sidebar-v3-dexkit-2.3.2"
    private const val UTILS = "com.oplus.smartsidebar.utils"
    private const val SIZE = "com.oplus.smartsidebar.panelview.edgepanel.utils.MainPanelSizeHelper"
    private const val MAIN = "com.oplus.smartsidebar.panelview.edgepanel.PanelMainView"
    private const val ALL_PANEL = "com.oplus.smartsidebar.panelview.edgepanel.allpanel.AllAppPanelView"
    private const val ADAPTER = "com.oplus.smartsidebar.panelview.edgepanel.allpanel.AllAppRecyclerAdapter"
    private const val HOLDER = "com.oplus.smartsidebar.panelview.edgepanel.allpanel.AllAppViewHolder"
    private const val SEARCH = "com.oplus.smartsidebar.panelview.edgepanel.utils.SearchHelper"
    private const val SEARCH_ANIM = "$SEARCH\$allAppSearchAnimationListener\$1"
    private const val HANDLER = "com.oplus.smartsidebar.panelview.edgepanel.data.viewdatahandlers.ViewDataHandlerImpl"
    private const val ENTRY_HELPER = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.EntryBeanHelper"
    private const val ENTRY_BEAN = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.models.beans.EntryBean"
    private const val ITEM_BEAN = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.models.beans.ItemBean"
    private const val APP_HELPER = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.AppEntryHelper"
    private const val DATA_PROXY = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.proxies.DataProxy"
    private const val PAGE_ROUTE = "com.oplus.smartsidebar.panelview.edgepanel.utils.PageRoutUtils"
    private const val APP_PLATFORM = "$UTILS.AppPlatformUtils"
    private const val RECENT_SOURCE_COMPANION = "com.oplus.smartsidebar.panelview.edgepanel.recentapp.RecentAppSource\$Companion"
    private const val PLATFORM_BLUR = "$UTILS.SidebarPlatformBlurHelper"

    @JvmOverloads
    fun find(bridge: DexKitBridge, report: (String, Throwable?) -> Unit = { _, _ -> }): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val sizeMethods = bridge.getClassData(SIZE)?.methods ?: throw NoSuchMethodException("SIDEBAR_DEX_GAP_NOT_UNIQUE")
        val gap = sizeMethods.singleOrNull { it.name == "getPanelGap" && it.paramCount == 0 }
            ?: sizeMethods.filter { method ->
                method.paramCount == 0 && method.returnTypeName == "int" &&
                    method.invokes.filter { it.paramCount == 0 && it.returnTypeName == "boolean" }
                        .distinctBy { it.descriptor }.size == 2
            }.unique("GAP")
        result["panelGap"] = gap.descriptor

        val predicates = gap.invokes.filter { it.paramCount == 0 && it.returnTypeName == "boolean" }
            .distinctBy { it.descriptor }
        require(predicates.size == 2) { "SIDEBAR_DEX_ORIENTATION_NOT_UNIQUE" }
        // 两种谓词只在首个分支相反；兼容 ColorOS 16 实例调用与 ColorOS 17 伴生静态调用。
        val tail = listOf("invoke", "move-result", "if-nez", "invoke", "move-result", "if-nez", "const/4", "return", "const/4", "return")
        val landscape = predicates.singleOrNull { normalizePredicateOps(it.opNames) == listOf("invoke", "move-result", "if-nez") + tail }
            ?: throw NoSuchMethodException("SIDEBAR_DEX_LANDSCAPE_NOT_UNIQUE")
        val portrait = predicates.singleOrNull { normalizePredicateOps(it.opNames) == listOf("invoke", "move-result", "if-eqz") + tail }
            ?: throw NoSuchMethodException("SIDEBAR_DEX_PORTRAIT_NOT_UNIQUE")
        require(landscape.className == portrait.className) { "SIDEBAR_DEX_ORIENTATION_OWNER_MISMATCH" }
        val dependencies = landscape.invokes.map { it.descriptor }.toSet()
        require(dependencies.size == 3 && dependencies == portrait.invokes.map { it.descriptor }.toSet()) {
            "SIDEBAR_DEX_ORIENTATION_DEPENDENCIES_MISMATCH"
        }
        val owner = checkNotNull(landscape.declaredClass)
        val hover = owner.methods.findMethod {
            matcher {
                paramTypes("boolean")
                returnType = "boolean"
                usingEqStrings("isHoverMode : is fold state,not the hover move", "ResourceUtil")
            }
        }.singleOrNull() ?: throw NoSuchMethodException("SIDEBAR_DEX_HOVER_NOT_UNIQUE")
        val reads = gap.usingFields.map { it.field }.distinctBy { it.descriptor }
        val resource = reads.singleOrNull { it.typeName == owner.name && Modifier.isStatic(it.modifiers) }
            ?: throw NoSuchFieldException("SIDEBAR_DEX_RESOURCE_OWNER_NOT_UNIQUE")
        result["resource"] = resource.descriptor
        result["landscape"] = landscape.descriptor
        result["portrait"] = portrait.descriptor
        result["hover"] = hover.descriptor

        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SIDEBAR_DEX_CANCELLED")
        try {
            result.putAll(findShadow(bridge))
        } catch (exception: ReflectiveOperationException) {
            report("SIDEBAR_DEX_SHADOW_UNAVAILABLE", exception)
            result["shadowKind"] = "unavailable"
        } catch (exception: IllegalArgumentException) {
            report("SIDEBAR_DEX_SHADOW_UNAVAILABLE", exception)
            result["shadowKind"] = "unavailable"
        }

        val unit = (
            bridge.findMethod {
                searchPackages("kotlin")
                matcher { name = "toString"; paramTypes(); returnType = "java.lang.String"; usingEqStrings("kotlin.Unit") }
            }.singleOrNull() ?: bridge.findMethod {
                matcher { name = "toString"; paramTypes(); returnType = "java.lang.String"; usingEqStrings("kotlin.Unit") }
            }.singleOrNull()
        )?.declaredClass ?: throw NoSuchMethodException("SIDEBAR_DEX_UNIT_NOT_UNIQUE")
        result["unit"] = unit.fields.singleOrNull {
            it.typeName == unit.name && Modifier.isStatic(it.modifiers)
        }?.descriptor ?: throw NoSuchFieldException("SIDEBAR_DEX_UNIT_INSTANCE_NOT_UNIQUE")

        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SIDEBAR_DEX_CANCELLED")
        try {
            result.putAll(findBlur(bridge))
        } catch (exception: ReflectiveOperationException) {
            report("SIDEBAR_DEX_BLUR_UNAVAILABLE", exception)
            result["blurKind"] = "unavailable"
        } catch (exception: IllegalArgumentException) {
            report("SIDEBAR_DEX_BLUR_UNAVAILABLE", exception)
            result["blurKind"] = "unavailable"
        }

        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SIDEBAR_DEX_CANCELLED")
        val namedHost = bridge.getClassData(HANDLER)?.methods?.any { it.name == "getMPanelMainView" } == true
        if (namedHost) {
            result["hostKind"] = "named"
        } else {
            result["hostKind"] = "obfuscated"
            result.putAll(findObfuscatedHostBridge(bridge, report))
        }

        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SIDEBAR_DEX_CANCELLED")
        return result
    }

    private fun normalizePredicateOps(ops: List<String>): List<String> = ops
        .filter { it != "sget-object" }
        .map { opcode ->
            when (opcode) {
                "goto" -> "return"
                "invoke-static", "invoke-virtual" -> "invoke"
                else -> opcode
            }
        }

    private fun findShadow(bridge: DexKitBridge): Map<String, String> {
        val nativeCalls = bridge.getClassData(MAIN)?.methods?.flatMap { it.invokes }
            ?.distinctBy { it.descriptor } ?: throw NoSuchMethodException("SIDEBAR_DEX_MAIN_MISSING")
        val shadowUpdate = nativeCalls.filter {
            it.className.startsWith("$UTILS.") && it.paramTypeNames == listOf("android.view.View", "float") &&
                it.returnTypeName == "void" && Modifier.isStatic(it.modifiers)
        }.filter { method ->
            method.invokes.any { it.descriptor == "Landroid/view/View;->setElevation(F)V" } ||
                // 新结构将阴影参数打包后交给同类方法；只沿这一层实际调用检查。
                method.invokes.any { delegate ->
                    delegate.className == method.className && Modifier.isStatic(delegate.modifiers) &&
                        delegate.returnTypeName == "void" && delegate.paramCount == 3 &&
                        delegate.paramTypeNames.first() == "android.view.View" &&
                        delegate.paramTypeNames[1].startsWith(method.className + "$") &&
                        delegate.paramTypeNames.last() == "float" &&
                        delegate.invokes.any { it.descriptor == "Landroid/view/View;->setElevation(F)V" }
                }
        }.unique("SHADOW_UPDATE")
        val setupCandidates = checkNotNull(shadowUpdate.declaredClass).methods.filter {
            it.className == shadowUpdate.className && it.paramTypeNames == listOf("android.view.View") &&
                it.returnTypeName == "void" && Modifier.isStatic(it.modifiers)
        }
        val shadowSetup = setupCandidates.filter { method ->
            method.callers.any { caller -> caller.className == MAIN || caller.className.startsWith(MAIN + "$") }
        }.singleOrNull() ?: setupCandidates.unique("SHADOW_SETUP")
        return mapOf("shadowKind" to "available", "shadowSetup" to shadowSetup.descriptor, "shadowUpdate" to shadowUpdate.descriptor)
    }

    private fun findBlur(bridge: DexKitBridge): Map<String, String> {
        val platform = bridge.getClassData(PLATFORM_BLUR)
        if (platform != null) {
            val update = platform.methods.findMethod {
                matcher { paramTypes("float"); returnType = "void"; addInvoke("Landroid/view/View;->invalidate()V") }
            }.unique("BLUR_UPDATE")
            val close = platform.methods.findMethod {
                matcher { paramTypes(); returnType = "void"; usingEqStrings("SidebarPlatformBlur", "release") }
            }.unique("BLUR_CLOSE")
            require(!Modifier.isStatic(update.modifiers) && !Modifier.isStatic(close.modifiers))

            val instanceAttach = platform.methods.filter {
                it.returnTypeName == "boolean" && !Modifier.isStatic(it.modifiers) &&
                    it.paramTypeNames in listOf(
                        listOf("android.view.View", "boolean", "boolean"),
                        listOf("android.view.View", "boolean", "boolean", "int"),
                    ) && "applyTo: blur not supported" in it.usingStrings
            }
            if (instanceAttach.isNotEmpty()) {
                val attach = instanceAttach.unique("BLUR_ATTACH")
                val defaults = if (attach.paramCount == 4) platform.methods.filter {
                    Modifier.isStatic(it.modifiers) && it.modifiers and 0x1000 != 0 &&
                        it.returnTypeName == "boolean" && it.paramTypeNames == listOf(
                            platform.name, "android.view.View", "boolean", "boolean", "int", "int", "java.lang.Object",
                        ) && it.invokes.any { call -> call.descriptor == attach.descriptor }
                }.unique("BLUR_ATTACH_DEFAULTS") else null
                return mapOf(
                    "blurKind" to if (defaults == null) "platform" else "platform-default",
                    "blurAttach" to (defaults ?: attach).descriptor,
                    "blurUpdate" to update.descriptor,
                    "blurClose" to close.descriptor,
                )
            }

            val static5Attach = platform.methods.filter {
                Modifier.isStatic(it.modifiers) && it.returnTypeName == "boolean" &&
                    it.paramTypeNames == listOf(platform.name, "android.view.View", "boolean", "int", "int") &&
                    "applyTo: blur not supported" in it.usingStrings
            }.unique("BLUR_ATTACH")
            return mapOf(
                "blurKind" to "platform-static5",
                "blurAttach" to static5Attach.descriptor,
                "blurUpdate" to update.descriptor,
                "blurClose" to close.descriptor,
            )
        }
        val attach = bridge.findMethod {
            searchPackages(UTILS)
            matcher {
                paramTypes("android.view.View", "boolean", "boolean")
                returnType = "com.oplus.view.ViewRootManager"
                usingEqStrings("initBlurBackGroundView  failed, case view not attached")
            }
        }.unique("BLUR_ATTACH")
        val owner = checkNotNull(attach.declaredClass)
        val update = owner.methods.findMethod {
            matcher {
                paramTypes("android.view.View", "com.oplus.view.ViewRootManager", "float")
                returnType = "void"
                addInvoke("Lcom/oplus/view/ViewRootManager;->setBlurRadius(I)V")
            }
        }.unique("BLUR_UPDATE")
        val toggles = listOf("getBlurToggle: ", "getGaussianLevel: ", "getGaussianSupport: ").map { text ->
            owner.methods.findMethod { matcher { paramTypes(); returnType = "boolean"; usingEqStrings(text) } }.unique("BLUR_SUPPORT_COMPONENT").descriptor
        }.toSet()
        val supports = owner.methods.filter {
            it.paramCount == 0 && it.returnTypeName == "boolean" &&
                it.invokes.map { call -> call.descriptor }.toSet().containsAll(toggles)
        }.unique("BLUR_SUPPORT")
        require(listOf(attach, update, supports).all { Modifier.isStatic(it.modifiers) })
        return mapOf("blurKind" to "legacy", "blurAttach" to attach.descriptor, "blurUpdate" to update.descriptor, "blurSupports" to supports.descriptor)
    }

    private fun findObfuscatedHostBridge(
        bridge: DexKitBridge,
        report: (String, Throwable?) -> Unit,
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val allPanelClass = bridge.getClassData(ALL_PANEL) ?: throw ClassNotFoundException(ALL_PANEL)
        val adapterClass = bridge.getClassData(ADAPTER) ?: throw ClassNotFoundException(ADAPTER)
        val holderClass = bridge.getClassData(HOLDER) ?: throw ClassNotFoundException(HOLDER)
        val searchClass = bridge.getClassData(SEARCH) ?: throw ClassNotFoundException(SEARCH)
        val searchAnimClass = bridge.getClassData(SEARCH_ANIM) ?: throw ClassNotFoundException(SEARCH_ANIM)
        val entryBeanClass = bridge.getClassData(ENTRY_BEAN) ?: throw ClassNotFoundException(ENTRY_BEAN)
        val itemBeanClass = bridge.getClassData(ITEM_BEAN) ?: throw ClassNotFoundException(ITEM_BEAN)
        val appHelperClass = bridge.getClassData(APP_HELPER) ?: throw ClassNotFoundException(APP_HELPER)
        val entryHelperClass = bridge.getClassData(ENTRY_HELPER) ?: throw ClassNotFoundException(ENTRY_HELPER)
        val dataProxyClass = bridge.getClassData(DATA_PROXY) ?: throw ClassNotFoundException(DATA_PROXY)
        val pageRouteClass = bridge.getClassData(PAGE_ROUTE) ?: throw ClassNotFoundException(PAGE_ROUTE)
        val appPlatformClass = bridge.getClassData(APP_PLATFORM) ?: throw ClassNotFoundException(APP_PLATFORM)

        val inflateMethod = bridge.findMethod {
            matcher {
                paramTypes("android.view.View")
                returnType = "void"
                usingEqStrings("initTitleView cancel menu item missing")
            }
        }.unique("HOST_ALL_APP_INFLATE")
        result["allAppInflate"] = inflateMethod.descriptor

        val cancelSearch = allPanelClass.methods.filter {
            Modifier.isStatic(it.modifiers) && it.paramTypeNames == listOf(ALL_PANEL) &&
                it.returnTypeName == "void" && "cancelSearchEditing" in it.usingStrings
        }.unique("HOST_CANCEL_SEARCH")
        result["allAppCancelSearch"] = cancelSearch.descriptor

        val getAdapter = allPanelClass.methods.filter { it.name == "getAllAppAdapter" && it.paramCount == 0 }.unique("HOST_GET_ADAPTER")
        val searchCurrentList = getAdapter.invokes.filter {
            it.className == SEARCH && it.paramCount == 0 && it.returnTypeName == "java.util.List"
        }.distinctBy { it.descriptor }.unique("HOST_SEARCH_CURRENT_LIST")
        result["searchCurrentList"] = searchCurrentList.descriptor

        // 区分 AllAppRecyclerAdapter 上的单击回调字段与长按回调字段。
        val longClickHolderField = holderClass.methods.filter {
            it.name == "onLongClick" && it.paramTypeNames == listOf("android.view.View")
        }.unique("HOST_HOLDER_LONG_CLICK").usingFields.map { it.field }.filter {
            it.className == HOLDER && !Modifier.isStatic(it.modifiers) && !it.typeName.startsWith("android.") && it.typeName != "int"
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_HOLDER_LONG_CLICK_NOT_UNIQUE")
        val callbackType = longClickHolderField.typeName
        val clickHolderField = holderClass.methods.filter {
            !Modifier.isStatic(it.modifiers) && it.name != "onLongClick" &&
                it.paramTypeNames == listOf("android.view.View") && it.returnTypeName == "void" &&
                it.usingFields.any { f -> f.field.className == HOLDER && f.field.typeName == callbackType }
        }.unique("HOST_HOLDER_CLICK").usingFields.map { it.field }.filter {
            it.className == HOLDER && it.typeName == callbackType
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_HOLDER_CLICK_NOT_UNIQUE")
        val onCreateVh = adapterClass.methods.filter { it.name == "onCreateViewHolder" && it.paramCount == 2 }.unique("HOST_ON_CREATE_VH")
        val vhUses = onCreateVh.usingFields
        var adapterClickField: String? = null
        for (i in 1 until vhUses.size) {
            if (vhUses[i].field.descriptor == clickHolderField.descriptor) {
                val prev = vhUses[i - 1].field
                if (prev.className == ADAPTER && prev.typeName == callbackType) {
                    adapterClickField = prev.descriptor
                    break
                }
            }
        }
        if (adapterClickField == null) {
            val adapterFields = vhUses.map { it.field }.filter {
                it.className == ADAPTER && !Modifier.isStatic(it.modifiers) && it.typeName == callbackType
            }.distinctBy { it.descriptor }
            val holderFields = vhUses.map { it.field }.filter {
                it.className == HOLDER && !Modifier.isStatic(it.modifiers) && it.typeName == callbackType
            }.distinctBy { it.descriptor }
            val clickIdx = holderFields.indexOfFirst { it.descriptor == clickHolderField.descriptor }
            if (adapterFields.size == 2 && holderFields.size == 2 && clickIdx in 0..1) {
                adapterClickField = adapterFields[clickIdx].descriptor
            }
        }
        result["allAppClickField"] = adapterClickField ?: throw NoSuchFieldException("SIDEBAR_DEX_ADAPTER_CLICK_NOT_UNIQUE")

        val lazyCandidateDescriptors = searchClass.fields.filter { f ->
            !Modifier.isStatic(f.modifiers) &&
                bridge.getClassData(f.typeName)?.methods?.any { m -> m.name == "getValue" && m.paramCount == 0 } == true
        }.map { it.descriptor }.toSet()
        val mainPanelReads = bridge.getClassData(MAIN)?.methods?.flatMap { it.usingFields }
            ?.map { it.field }?.filter { it.descriptor in lazyCandidateDescriptors }
            ?: emptyList()
        // 取 PanelMainView 对 SearchHelper 访问的 Lazy 字段（仅 1 个，即 SearchHelper.b / getAppDataHandler）。
        val searchRouterLazy = mainPanelReads.distinctBy { it.descriptor }.singleOrNull()
            ?: bridge.getClassData("com.oplus.smartsidebar.panelview.edgepanel.mainpanel.UserPanelView")
                ?.methods?.flatMap { it.usingFields }?.map { it.field }
                ?.filter { it.descriptor in lazyCandidateDescriptors }
                ?.distinctBy { it.descriptor }?.singleOrNull()
            ?: throw NoSuchFieldException("SIDEBAR_DEX_SEARCH_ROUTER_LAZY_NOT_UNIQUE")
        result["searchRouterLazy"] = searchRouterLazy.descriptor

        val searchStateField = searchAnimClass.methods.flatMap { it.usingFields }.map { it.field }.filter {
            it.className == SEARCH && it.typeName == "boolean" && !Modifier.isFinal(it.modifiers) && !Modifier.isStatic(it.modifiers)
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_SEARCH_STATE_NOT_UNIQUE")
        result["searchStateField"] = searchStateField.descriptor

        val allPanelSetup = allPanelClass.methods.filter {
            Modifier.isStatic(it.modifiers) && it.paramTypeNames == listOf(ALL_PANEL) &&
                it.returnTypeName == "void" && it.invokes.any { call -> call.descriptor == getAdapter.descriptor }
        }.unique("HOST_ALL_PANEL_SETUP")
        val searchDataLoadedField = allPanelSetup.usingFields.map { it.field }.filter {
            it.className == SEARCH && it.typeName == "boolean" && !Modifier.isStatic(it.modifiers)
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_SEARCH_LOADED_NOT_UNIQUE")
        result["searchDataLoadedField"] = searchDataLoadedField.descriptor

        // 集合差唯一定位 EntryBean / ItemBean 的全部所需字段，不依赖混淆名或字节码顺序。
        val beanHashCode = entryBeanClass.methods.filter { it.name == "hashCode" && it.paramCount == 0 }.unique("HOST_BEAN_HASH")
        val aliasField = beanHashCode.usingFields.map { it.field }.filter {
            it.className == ITEM_BEAN && it.typeName == "java.lang.String"
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_ALIAS_NOT_UNIQUE")
        val typeField = beanHashCode.usingFields.map { it.field }.filter {
            it.className == ITEM_BEAN && it.typeName == "int"
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_TYPE_NOT_UNIQUE")
        val userIdField = beanHashCode.usingFields.map { it.field }.filter {
            it.className == ENTRY_BEAN && it.typeName == "int"
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_USER_NOT_UNIQUE")

        val itemInit = itemBeanClass.methods.filter { it.name == "<init>" && it.paramCount == 0 }.unique("HOST_ITEM_INIT")
        val labelField = itemInit.usingFields.map { it.field }.filter {
            it.className == ITEM_BEAN && it.typeName == "java.lang.String" && it.descriptor != aliasField.descriptor
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_LABEL_NOT_UNIQUE")
        val itemToString = itemBeanClass.methods.filter { it.name == "toString" && it.paramCount == 0 }.unique("HOST_ITEM_STR")
        val iconResField = itemToString.usingFields.map { it.field }.filter {
            it.className == ITEM_BEAN && it.typeName == "int" && it.descriptor != typeField.descriptor
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_ICONRES_NOT_UNIQUE")

        val entryHiddenSetter = entryBeanClass.methods.filter {
            !Modifier.isStatic(it.modifiers) && it.returnTypeName == "void" && it.paramCount == 3 &&
                it.paramTypeNames[0] == "java.lang.String" && it.paramTypeNames[2] == "boolean"
        }.unique("HOST_ENTRY_HIDDEN_SETTER")
        val hiddenField = entryHiddenSetter.usingFields.map { it.field }.filter {
            it.className == ENTRY_BEAN && it.typeName == "boolean"
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_HIDDEN_NOT_UNIQUE")

        val appIntentMethod = appHelperClass.methods.filter {
            Modifier.isStatic(it.modifiers) && it.returnTypeName == "android.content.Intent" &&
                it.paramTypeNames == listOf("android.content.Context", ENTRY_BEAN)
        }.unique("HOST_APP_INTENT")
        val pkgField = appIntentMethod.usingFields.map { it.field }.filter {
            it.className == ENTRY_BEAN && it.typeName == "java.lang.String"
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_PKG_NOT_UNIQUE")

        val entryCtor = entryBeanClass.methods.filter {
            it.name == "<init>" && it.paramTypeNames == listOf("int", "int", "java.lang.String", "java.lang.String", "java.lang.String")
        }.unique("HOST_ENTRY_CTOR")
        val activityField = entryCtor.usingFields.map { it.field }.filter {
            it.className == ENTRY_BEAN && it.typeName == "java.lang.String" && it.descriptor != pkgField.descriptor
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_ACT_NOT_UNIQUE")

        val entryToString = entryBeanClass.methods.filter { it.name == "toString" && it.paramCount == 0 }.unique("HOST_ENTRY_STR")
        val entryWriteParcel = entryBeanClass.methods.filter {
            it.name == "writeToParcel" && it.paramTypeNames == listOf("android.os.Parcel", "int")
        }.unique("HOST_ENTRY_PARCEL")
        val parcelBools = entryWriteParcel.usingFields.map { it.field.descriptor }.toSet()
        val displayedField = entryToString.usingFields.map { it.field }.filter {
            it.className == ENTRY_BEAN && it.typeName == "boolean" && it.descriptor !in parcelBools
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_DISPLAYED_NOT_UNIQUE")
        val categoryField = entryToString.usingFields.map { it.field }.filter {
            it.className == ENTRY_BEAN && it.typeName == "int" && it.descriptor != userIdField.descriptor
        }.distinctBy { it.descriptor }.singleOrNull() ?: throw NoSuchFieldException("SIDEBAR_DEX_ENTRY_CAT_NOT_UNIQUE")

        result["entryAliasField"] = aliasField.descriptor
        result["entryLabelField"] = labelField.descriptor
        result["entryIconResField"] = iconResField.descriptor
        result["entryTypeField"] = typeField.descriptor
        result["entryPkgField"] = pkgField.descriptor
        result["entryActivityField"] = activityField.descriptor
        result["entryCategoryField"] = categoryField.descriptor
        result["entryDisplayedField"] = displayedField.descriptor
        result["entryHiddenField"] = hiddenField.descriptor
        result["entryUserIdField"] = userIdField.descriptor

        result["isClonedMethod"] = appPlatformClass.methods.filter {
            Modifier.isStatic(it.modifiers) && it.paramTypeNames == listOf("int") &&
                it.returnTypeName == "boolean" &&
                it.invokes.any { c -> c.descriptor == "Lcom/oplus/multiapp/OplusMultiAppManager;->isMultiAppUserId(I)Z" }
        }.unique("HOST_IS_CLONED").descriptor

        result["shownToolsMethod"] = entryHelperClass.methods.filter {
            Modifier.isStatic(it.modifiers) && it.paramCount == 0 && it.returnTypeName == "java.util.List" &&
                "getShownTools" in it.usingStrings
        }.unique("HOST_SHOWN_TOOLS").descriptor

        result["proxyDataMethod"] = dataProxyClass.methods.filter {
            !Modifier.isStatic(it.modifiers) && it.paramCount == 0 &&
                it.returnTypeName == "java.util.concurrent.CopyOnWriteArrayList" &&
                "getData" in it.usingStrings && "size = " in it.usingStrings
        }.unique("HOST_PROXY_DATA").descriptor

        result["launchAppMethod"] = pageRouteClass.methods.filter {
            Modifier.isStatic(it.modifiers) && it.paramTypeNames == listOf(ENTRY_BEAN) &&
                it.returnTypeName == "void" && "startNormalApp packageName: " in it.usingStrings
        }.unique("HOST_LAUNCH_APP").descriptor

        result["launchToolShortcutMethod"] = bridge.findMethod {
            matcher {
                name = "invoke"
                paramTypes()
                returnType = "java.lang.Object"
                usingEqStrings("PageRoutUtils", " startLoacalTool", "handleShortcut", "Failed to start shortcut")
            }
        }.unique("HOST_LAUNCH_TOOL_SHORTCUT").descriptor

        try {
            val recent = bridge.getClassData(RECENT_SOURCE_COMPANION)?.methods?.filter {
                Modifier.isStatic(it.modifiers) && it.paramCount == 0 &&
                    it.returnTypeName == "java.util.ArrayList" &&
                    "requestRecentAppDataFromService" in it.usingStrings
            }?.unique("HOST_RECENT_APPS")
            if (recent != null) {
                result["recentKind"] = "available"
                result["recentAppsMethod"] = recent.descriptor
            } else {
                result["recentKind"] = "unavailable"
            }
        } catch (exception: ReflectiveOperationException) {
            report("SIDEBAR_DEX_RECENT_UNAVAILABLE", exception)
            result["recentKind"] = "unavailable"
        }

        return result
    }

    private fun List<MethodData>.unique(code: String): MethodData = singleOrNull()
        ?: throw NoSuchMethodException("SIDEBAR_DEX_${code}_NOT_UNIQUE: candidates=$size")
}
