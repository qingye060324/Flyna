package io.github.mangi.flyna.platform.coloros

import android.animation.Animator
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isNotEmpty
import io.github.mangi.flyna.window.AllAppsPanelGeometry
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executors

/** 仅适配已核对的侧栏版本：独立创建内容视图，不修改原生面板状态。 */
internal class ColorOsAllAppsContent(loader: ClassLoader, target: ColorOsSidebarVisualTarget) {
    private val host = target.host
    private val allClass = loader.loadClass(ALL_CLASS)
    private val searchClass = loader.loadClass(SEARCH_CLASS)
    private val mainClass = loader.loadClass(MAIN_CLASS)
    private val userClass = loader.loadClass(USER_CLASS)
    private val cardClass = loader.loadClass("com.coui.appcompat.cardview.COUICardView")
    private val handlerClass = loader.loadClass(HANDLER_CLASS)
    private val namedHandler: Any? = if (host == null) handlerClass.getField("INSTANCE").get(null) else null
    private val namedGetMain: Method? = if (host == null) handlerClass.getMethod("getMPanelMainView") else null
    private val staticMainField: Field? = if (host != null) {
        handlerClass.declaredFields.single { Modifier.isStatic(it.modifiers) && it.type == mainClass }.apply { isAccessible = true }
    } else null
    private val getState = mainClass.getMethod("getMState")
    private val getUser = mainClass.getMethod("getMPanel")
    private val getLeft = mainClass.getMethod("getMIsLeft")
    private val getRadius = cardClass.getMethod("getRadius")
    private val getWeight = cardClass.getMethod("getWeight")
    private val getColor = userClass.getMethod("getUserPanelBgColor")
    private val getSearch = allClass.getMethod("getSearchHelper")
    private val namedGetRouter: Method? = if (host == null) searchClass.getMethod("getAppDataHandler") else null
    private val namedLoad: Method? = if (host == null) searchClass.getMethod("loadData") else null
    private val namedStop: Method? = if (host == null) searchClass.getMethod("stopLoadData") else null
    private val namedGetSearchState: Method? = if (host == null) searchClass.getMethod("getSearchState") else null
    private val namedGetData: Method? = if (host == null) searchClass.getMethod("getCurrentDataList") else null
    private val namedCancelSearch: Method? = if (host == null) {
        allClass.getMethod("cancelSearchEditing", Boolean::class.javaPrimitiveType)
    } else null
    private val routerLazyValueMethod: Method? = host?.searchRouterLazy?.type?.getMethod("getValue")
    private val routerClass = loader.loadClass(ROUTER_CLASS)
    private val routerSubscribeMethod: Method? = if (host != null) {
        routerClass.declaredMethods.single { !Modifier.isStatic(it.modifiers) && it.parameterCount == 1 }.apply { isAccessible = true }
    } else null
    private val routerDisposableField: Field? = if (host != null) {
        routerClass.declaredFields.single { !Modifier.isStatic(it.modifiers) }.apply { isAccessible = true }
    } else null
    private val searchObserverField: Field? = routerSubscribeMethod?.let { subscribe ->
        searchClass.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == subscribe.parameterTypes[0] }
            .apply { isAccessible = true }
    }
    private val dataClass = loader.loadClass(DATA_CLASS)
    private val titleClass = dataClass.superclass!!
    private val namedGetKey: Method? = if (host == null) dataClass.getMethod("getKey") else null
    private val titleKeyField: Field? = if (host != null) {
        titleClass.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .apply { isAccessible = true }
    } else null
    private val beanClass = loader.loadClass(BEAN_CLASS)
    private val namedGetEntry: Method? = if (host == null) dataClass.getMethod("getEntryBean") else null
    private val appEntryField: Field? = if (host != null) {
        dataClass.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == beanClass }.apply { isAccessible = true }
    } else null
    private val namedGetType: Method? = if (host == null) beanClass.getMethod("getType") else null
    private val adapterClass = loader.loadClass(ADAPTER_CLASS)
    private val namedGetClick: Method? = if (host == null) adapterClass.getMethod("getOnItemClick") else null
    private val namedSetClick: Method? = if (host == null) {
        adapterClass.getMethod("setOnItemClick", namedGetClick!!.returnType)
    } else null
    private val callbackInterface: Class<*> = namedGetClick?.returnType ?: host!!.allAppClickField.type
    private val invokeClick = callbackInterface.getMethod("invoke", Any::class.java, Any::class.java)
    private val nativeUnit = checkNotNull(target.unit.get(null))
    private val enterSearch = optionalAnimator("getEnterSearchAnimatorSet")
    private val exitSearch = optionalAnimator("getExitSearchAnimatorSet")
    private val resource = checkNotNull(target.resource.get(null))
    private val isLandscape = target.landscape
    private val isPortrait = target.portrait
    private val isTabletop = target.hover
    private val gap = target.panelGap
    private val sidebarBlur = ColorOsSidebarBlur(target.blur)
    private val shadow = target.shadow

    // Service 使用平台默认主题；原厂内容依赖 App 的配置/主题包装，不能直接传 Service。
    private val context = themedContext(loader)

    val view = createHostAllAppView(loader)
    private val search = getSearch.call(view)!!
    val router = resolveRouter()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recentExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Flyna-PanelRecent").apply { isDaemon = true }
    }
    private val recentAccess: RecentSectionAccess? by lazy { resolveRecentSectionAccess() }
    private val defaultHeaderTexts = WeakHashMap<TextView, CharSequence>()
    private var boundAdapter: WeakReference<Any>? = null
    private var appDataLoaded = false
    private var recentEntries: List<Any>? = null
    private var recentInjected = false
    private var closed = false
    private var loading = false
    private var blur: ColorOsSidebarBlur.Session? = null
    private var blurView: View? = null
    private var blurPrepared = false
    private var card: FrameLayout? = null
    private val hostLoadPoll = object : Runnable {
        override fun run() {
            if (closed || !loading || appDataLoaded) return
            val list = currentDataList()
            if (!list.isNullOrEmpty()) {
                appDataLoaded = true
                tryInjectRecentSection()
            } else {
                mainHandler.postDelayed(this, 32L)
            }
        }
    }

    init {
        require(ViewGroup::class.java.isAssignableFrom(allClass))
        require(FrameLayout::class.java.isAssignableFrom(cardClass))
        require(routerClass.isInstance(router))
        if (host == null) {
            allClass.getMethod("showAllPanel", Boolean::class.javaPrimitiveType).call(view, leftSide())
        } else {
            inflateHostAllAppView(host)
        }
    }

    private fun createHostAllAppView(loader: ClassLoader): ViewGroup {
        if (host == null) return construct(allClass) as ViewGroup
        val created = SuperConstructorFactory.createViewGroup(loader, ALL_CLASS, context)
        val searchField = allClass.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == searchClass }
            .apply { isAccessible = true }
        val helper = searchClass.getConstructor(Boolean::class.javaPrimitiveType).newInstance(false)
        searchField.set(created, helper)
        return created
    }

    private fun inflateHostAllAppView(hostBridge: ColorOsSidebarVisualTarget.HostBridge) {
        val inflated = LayoutInflater.from(context).inflate(resourceId("layout_all_app", "layout"), view, false)
        val owner = hostBridge.allAppInflate.declaringClass
        val callback = owner.getDeclaredConstructor(Integer.TYPE).apply { isAccessible = true }.newInstance(0)
        val targetField = owner.declaredFields.single { !Modifier.isStatic(it.modifiers) && it.type == Any::class.java }
            .apply { isAccessible = true }
        targetField.set(callback, view)
        hostBridge.allAppInflate.call(callback, inflated)
    }

    private fun currentMain(): Any? = if (host == null) namedGetMain!!.call(namedHandler) else staticMainField!!.get(null)

    private fun resolveRouter(): Any = if (host == null) {
        namedGetRouter!!.call(search)!!
    } else {
        val lazyObj = host.searchRouterLazy.get(search)!!
        routerLazyValueMethod!!.call(lazyObj)!!
    }

    private fun currentDataList(): List<*>? =
        (if (host == null) namedGetData!!.call(search) else host.searchCurrentList.call(search)) as? List<*>

    private fun isSearchActive(): Boolean =
        if (host == null) namedGetSearchState!!.call(search) == true else host.searchStateField.getBoolean(search)

    private fun invokeLoadData() {
        if (host == null) {
            namedLoad!!.call(search)
        } else {
            val observer = searchObserverField!!.get(search)!!
            routerSubscribeMethod!!.call(router, observer)
        }
    }

    private fun invokeStopLoadData() {
        if (host == null) {
            namedStop!!.call(search)
        } else {
            mainHandler.removeCallbacks(hostLoadPoll)
            val disposable = routerDisposableField!!.get(router)
            if (disposable != null) {
                disposable.javaClass.getMethod("dispose").invoke(disposable)
                routerDisposableField.set(router, null)
            }
            host.searchDataLoadedField.setBoolean(search, false)
        }
    }

    fun ready(): Boolean = view.isNotEmpty() && currentMain() != null

    fun sidebarHidden(): Boolean = (currentMain()?.let { getState.call(it) } as? Enum<*>)?.name == "FLOAT_BAR_SHOWING"

    fun leftSide(): Boolean = currentMain()?.let { getLeft.call(it) as Boolean } ?: false

    fun startLoading() {
        if (closed || loading) return
        loading = true
        installRecentHook()
        loadRecentAppsAsync()
        invokeLoadData()
        if (host != null) mainHandler.postDelayed(hostLoadPoll, 32L)
    }

    fun refresh() {
        if (closed || !loading) return
        appDataLoaded = false
        recentInjected = false
        recentEntries = null
        loadRecentAppsAsync()
        invokeStopLoadData()
        invokeLoadData()
        if (host != null) mainHandler.postDelayed(hostLoadPoll, 32L)
    }

    @Suppress("DiscouragedApi")
    fun bindClose(action: () -> Unit) {
        if (closed) return
        val toolbarId = context.resources.getIdentifier("all_app_toolbar", "id", ColorOsSidebarTarget.PACKAGE_NAME)
        val closeId = context.resources.getIdentifier("close", "id", ColorOsSidebarTarget.PACKAGE_NAME)
        val toolbar = if (toolbarId == 0) null else view.findViewById<View>(toolbarId)
        val close = if (closeId == 0) null else view.findViewById<View>(closeId)
        when {
            toolbar != null -> {
                val menu = toolbar.javaClass.getMethod("getMenu").call(toolbar) as Menu
                checkNotNull(menu.findItem(resourceId("cancel", "id")))
                    .setOnMenuItemClickListener { action(); true }
            }
            close != null -> close.setOnClickListener { action() }
            else -> throw IllegalStateException("SIDEBAR_CLOSE_CONTROL_UNAVAILABLE")
        }
    }

    private fun optionalAnimator(name: String): Method? = try {
        searchClass.getMethod(name).also { require(Animator::class.java.isAssignableFrom(it.returnType)) }
    } catch (_: NoSuchMethodException) {
        null
    }

    private fun readEntryBean(data: Any): Any? =
        if (host == null) namedGetEntry!!.call(data) else appEntryField!!.get(data)

    private fun readKey(data: Any): Any? =
        if (host == null) namedGetKey!!.call(data) else titleKeyField!!.get(data)

    private fun readEntryType(entry: Any): Int =
        if (host == null) namedGetType!!.call(entry) as Int else host.entryTypeField.getInt(entry)

    fun bindAdapter(adapter: Any, onClick: (Boolean, () -> Unit) -> Unit) {
        boundAdapter = WeakReference(adapter)
        val original = if (host == null) namedGetClick!!.call(adapter) else host.allAppClickField.get(adapter)
        if (original == null) return
        val callback = Proxy.newProxyInstance(callbackInterface.classLoader, arrayOf(callbackInterface)) { proxy, method, args ->
            when (method.name) {
                "invoke" -> {
                    if (!closed) {
                        val index = args?.getOrNull(0) as? Int
                        val clickType = args?.getOrNull(1) as? Int
                        val list = currentDataList()
                        val data = index?.let { list?.getOrNull(it) }
                        if (data != null && clickType != null && dataClass.isInstance(data)) {
                            val key = readKey(data)
                            val entry = readEntryBean(data)
                            val tool = entry != null && readEntryType(entry) == 0
                            onClick(tool) {
                                // 动画期间目录可能刷新，执行前按原条目标识重新定位，不能复用旧索引。
                                val current = currentDataList()
                                val targetIndex = current?.indexOfFirst { it != null && dataClass.isInstance(it) && readKey(it) == key } ?: -1
                                if (!closed && targetIndex >= 0) invokeClick.call(original, targetIndex, clickType)
                            }
                        }
                    }
                    nativeUnit
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "AllAppsClickCallback"
                else -> throw UnsupportedOperationException(method.name)
            }
        }
        if (host == null) {
            namedSetClick!!.call(adapter, callback)
        } else {
            host.allAppClickField.set(adapter, callback)
        }
    }

    fun onBindHeaderViewHolder(adapter: Any, holder: Any, position: Int) {
        if (closed || adapter !== boundAdapter?.get()) return
        val access = recentAccess ?: return
        try {
            val list = access.readAdapterData(adapter) ?: return
            val item = list.getOrNull(position) ?: return
            if (access.readTitleViewType(item) !== access.appHeaderViewType) return
            val itemView = access.itemViewField.get(holder) as? View ?: return
            val titleView = findFirstTextView(itemView) ?: return
            val defaultText = defaultHeaderTexts.getOrPut(titleView) { titleView.text }
            val key = access.readTitleKey(item)
            titleView.text = if (key == RECENT_HEADER_KEY) recentHeaderTitle() else defaultText
        } catch (_: ReflectiveOperationException) {
        } catch (_: RuntimeException) {
        }
    }

    private fun installRecentHook() {
        val access = recentAccess ?: return
        val setCallback = access.setAppDataGetCallback ?: return
        try {
            val callbackType = setCallback.parameterTypes[0]
            val callback = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { proxy, method, args ->
                when (method.name) {
                    "invoke" -> {
                        if (!closed) {
                            appDataLoaded = true
                            tryInjectRecentSection()
                        }
                        nativeUnit
                    }
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "FlynaAllAppsDataCallback"
                    else -> null
                }
            }
            setCallback.call(search, callback)
        } catch (_: ReflectiveOperationException) {
        } catch (_: RuntimeException) {
        }
    }

    private fun loadRecentAppsAsync() {
        if (recentAccess == null || recentExecutor.isShutdown) return
        recentExecutor.execute {
            val loaded = fetchRecentEntries() ?: emptyList()
            mainHandler.post {
                if (closed) return@post
                recentEntries = loaded
                tryInjectRecentSection()
            }
        }
    }

    private fun fetchRecentEntries(): List<Any>? {
        val access = recentAccess ?: return null
        return try {
            val raw = if (access.recentAppsMethod != null) {
                access.recentAppsMethod.call(null)
            } else if (access.entryHelperActive != null && access.requestRecentAppData != null) {
                val helper = access.entryHelperActive.call(null) ?: return null
                access.requestRecentAppData.call(helper, true)
            } else {
                null
            }
            (raw as? List<*>)?.filterNotNull()?.take(MAX_RECENT_ITEMS) ?: emptyList()
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun tryInjectRecentSection() {
        if (closed || recentInjected || !appDataLoaded) return
        val beans = recentEntries ?: return
        val access = recentAccess ?: return
        if (beans.isEmpty()) {
            recentInjected = true
            return
        }
        try {
            val appList = access.readSearchAppList()
            val existingByIdentity = LinkedHashMap<Pair<String, Int>, Any>()
            for (item in appList) {
                if (item == null || !dataClass.isInstance(item)) continue
                val entry = readEntryBean(item) ?: continue
                val pkg = access.readBeanPkg(entry) ?: continue
                val userId = access.readBeanUserId(entry) ?: 0
                existingByIdentity.putIfAbsent(pkg to userId, item)
            }
            val recentItems = mutableListOf<Any>()
            val seenIdentities = HashSet<Pair<String, Int>>()
            for (bean in beans) {
                val pkg = access.readBeanPkg(bean) ?: continue
                val userId = access.readBeanUserId(bean) ?: 0
                if (!seenIdentities.add(pkg to userId)) continue
                val matched = existingByIdentity[pkg to userId]
                if (matched != null) {
                    recentItems += matched
                } else {
                    cloneBeanAsNormalApp(access, bean)?.let { cloned ->
                        recentItems += access.appLabelCtor.newInstance(cloned)
                    }
                }
                if (recentItems.size >= MAX_RECENT_ITEMS) break
            }
            if (recentItems.isEmpty()) {
                recentInjected = true
                return
            }
            val header = access.titleLabelCtor.newInstance(recentHeaderTitle(), RECENT_HEADER_KEY)
            access.writeTitleViewType(header, access.appHeaderViewType)
            val section = ArrayList<Any>(1 + recentItems.size).apply {
                add(header)
                addAll(recentItems)
            }
            var inserted = false
            for (candidateList in access.candidateTargetLists()) {
                if (insertBeforeAppHeader(candidateList, section, access)) inserted = true
            }
            if (!isSearchActive() && insertBeforeAppHeader(currentDataList(), section, access)) {
                inserted = true
            }
            recentInjected = true
            if (inserted) {
                val listView = access.readAppListView()
                val adapter = listView?.let { it.javaClass.getMethod("getAdapter").invoke(it) }
                adapter?.let { it.javaClass.getMethod("notifyDataSetChanged").invoke(it) }
            }
        } catch (_: ReflectiveOperationException) {
        } catch (_: RuntimeException) {
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun insertBeforeAppHeader(
        rawList: Any?,
        section: List<Any>,
        access: RecentSectionAccess,
    ): Boolean {
        val list = rawList as? MutableList<Any?> ?: return false
        if (list.isEmpty()) return false
        if (list.any { it != null && access.readTitleKey(it) == RECENT_HEADER_KEY }) return false
        val appHeaderIndex = list.indexOfFirst {
            it != null && access.readTitleViewType(it) === access.appHeaderViewType
        }
        if (appHeaderIndex < 0) return false
        list.addAll(appHeaderIndex, section)
        return true
    }

    private fun cloneBeanAsNormalApp(access: RecentSectionAccess, bean: Any): Any? {
        val parcelable = bean as? Parcelable ?: return null
        val parcel = Parcel.obtain()
        return try {
            parcelable.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val cloned = access.entryBeanCreator.createFromParcel(parcel) ?: return null
            access.writeBeanType(cloned, NORMAL_APP_ENTRY_TYPE)
            cloned
        } catch (_: RuntimeException) {
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun findFirstTextView(view: View): TextView? {
        if (view is TextView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstTextView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun recentHeaderTitle(): String {
        val locale = context.resources.configuration.locales.get(0) ?: Locale.getDefault()
        return if (locale.language == "zh") "最近" else "Recent"
    }

    private fun resolveRecentSectionAccess(): RecentSectionAccess? =
        try {
            val loader = allClass.classLoader!!
            val viewTypeClass = loader.loadClass(VIEW_TYPE_CLASS)
            val appHeaderViewType = viewTypeClass.getField("ALL_APP_TABLE_APP").get(null)!!
            val creator = beanClass.getField("CREATOR").get(null) as Parcelable.Creator<*>
            val holderClass = adapterClass.declaredMethods.first {
                it.name == "onBindViewHolder" && it.parameterCount == 2
            }.parameterTypes[0]
            if (host == null) {
                val entryHelperClass = loader.loadClass(ENTRY_HELPER_CLASS)
                RecentSectionAccess(
                    setAppDataGetCallback = searchClass.methods.first {
                        it.name == "setAppDataGetCallback" && it.parameterCount == 1
                    },
                    getAppDataList = searchClass.getMethod("getAppDataList"),
                    targetListGetters = listOf(
                        searchClass.getMethod("getToolNoFoldList"),
                        searchClass.getMethod("getToolCollapseList"),
                        searchClass.getMethod("getToolExpandList"),
                    ),
                    lazyListFields = emptyList(),
                    getAppListView = searchClass.getMethod("getAppListView"),
                    appListViewField = null,
                    getAdapterData = adapterClass.getMethod("getMData"),
                    adapterDataField = null,
                    titleLabelCtor = titleClass.getConstructor(CharSequence::class.java, String::class.java),
                    appLabelCtor = dataClass.getConstructor(beanClass),
                    setTitleViewType = titleClass.getMethod("setViewType", viewTypeClass),
                    getTitleViewType = titleClass.getMethod("getViewType"),
                    titleViewTypeField = null,
                    getTitleKey = titleClass.getMethod("getKey"),
                    appHeaderViewType = appHeaderViewType,
                    entryHelperActive = entryHelperClass.getMethod("getActiveInstance"),
                    requestRecentAppData = entryHelperClass.getMethod("requestRecentAppData", Boolean::class.javaPrimitiveType),
                    recentAppsMethod = null,
                    getBeanPkg = beanClass.getMethod("getPkg"),
                    getBeanUserId = beanClass.getMethod("getMutiUserId"),
                    setBeanType = beanClass.getMethod("setType", Int::class.javaPrimitiveType),
                    entryBeanCreator = creator,
                    itemViewField = holderClass.getField("itemView"),
                )
            } else {
                val recentMethod = host.recentAppsMethod ?: return null
                val lazyType = host.searchRouterLazy.type
                val lazyFields = searchClass.declaredFields.filter {
                    !Modifier.isStatic(it.modifiers) && it.type == lazyType && it != host.searchRouterLazy
                }.onEach { it.isAccessible = true }
                val recyclerField = searchClass.declaredFields.single {
                    !Modifier.isStatic(it.modifiers) && ViewGroup::class.java.isAssignableFrom(it.type) &&
                        it.type.name.endsWith("RecyclerView")
                }.apply { isAccessible = true }
                val adapterField = adapterClass.declaredFields.single {
                    !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type)
                }.apply { isAccessible = true }
                val viewTypeField = titleClass.declaredFields.single {
                    !Modifier.isStatic(it.modifiers) && it.type == viewTypeClass
                }.apply { isAccessible = true }
                RecentSectionAccess(
                    setAppDataGetCallback = null,
                    getAppDataList = null,
                    targetListGetters = emptyList(),
                    lazyListFields = lazyFields,
                    getAppListView = null,
                    appListViewField = recyclerField,
                    getAdapterData = null,
                    adapterDataField = adapterField,
                    titleLabelCtor = titleClass.getConstructor(CharSequence::class.java, String::class.java),
                    appLabelCtor = dataClass.getConstructor(beanClass),
                    setTitleViewType = null,
                    getTitleViewType = null,
                    titleViewTypeField = viewTypeField,
                    getTitleKey = null,
                    appHeaderViewType = appHeaderViewType,
                    entryHelperActive = null,
                    requestRecentAppData = null,
                    recentAppsMethod = recentMethod,
                    getBeanPkg = null,
                    getBeanUserId = null,
                    setBeanType = null,
                    entryBeanCreator = creator,
                    itemViewField = holderClass.getField("itemView"),
                )
            }
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: LinkageError) {
            null
        }

    private inner class RecentSectionAccess(
        val setAppDataGetCallback: Method?,
        val getAppDataList: Method?,
        val targetListGetters: List<Method>,
        val lazyListFields: List<Field>,
        val getAppListView: Method?,
        val appListViewField: Field?,
        val getAdapterData: Method?,
        val adapterDataField: Field?,
        val titleLabelCtor: java.lang.reflect.Constructor<*>,
        val appLabelCtor: java.lang.reflect.Constructor<*>,
        val setTitleViewType: Method?,
        val getTitleViewType: Method?,
        val titleViewTypeField: Field?,
        val getTitleKey: Method?,
        val appHeaderViewType: Any,
        val entryHelperActive: Method?,
        val requestRecentAppData: Method?,
        val recentAppsMethod: Method?,
        val getBeanPkg: Method?,
        val getBeanUserId: Method?,
        val setBeanType: Method?,
        val entryBeanCreator: Parcelable.Creator<*>,
        val itemViewField: Field,
    ) {
        fun readAdapterData(adapter: Any): List<*>? =
            (if (getAdapterData != null) getAdapterData.call(adapter) else adapterDataField!!.get(adapter)) as? List<*>

        fun readTitleViewType(item: Any): Any? =
            if (getTitleViewType != null) getTitleViewType.call(item) else titleViewTypeField!!.get(item)

        fun writeTitleViewType(item: Any, value: Any) {
            if (setTitleViewType != null) setTitleViewType.call(item, value) else titleViewTypeField!!.set(item, value)
        }

        fun readTitleKey(item: Any): String? =
            (if (getTitleKey != null) getTitleKey.call(item) else titleKeyField!!.get(item)) as? String

        fun readBeanPkg(bean: Any): String? =
            (if (getBeanPkg != null) getBeanPkg.call(bean) else host!!.entryPkgField.get(bean)) as? String

        fun readBeanUserId(bean: Any): Int? =
            (if (getBeanUserId != null) getBeanUserId.call(bean) else host!!.entryUserIdField.getInt(bean)) as? Int

        fun writeBeanType(bean: Any, value: Int) {
            if (setBeanType != null) setBeanType.call(bean, value) else host!!.entryTypeField.setInt(bean, value)
        }

        fun readAppListView(): Any? =
            if (getAppListView != null) getAppListView.call(search) else appListViewField!!.get(search)

        fun readSearchAppList(): List<*> =
            (if (getAppDataList != null) getAppDataList.call(search) else currentDataList()) as? List<*> ?: emptyList<Any?>()

        fun candidateTargetLists(): List<Any?> =
            if (targetListGetters.isNotEmpty()) {
                targetListGetters.map { it.call(search) }
            } else {
                lazyListFields.mapNotNull { field ->
                    val lazyObj = field.get(search) ?: return@mapNotNull null
                    routerLazyValueMethod?.call(lazyObj) as? MutableList<*>
                }
            }
    }

    fun leaveSearch(): Boolean {
        if (!isSearchActive()) return false
        if (host == null) namedCancelSearch!!.call(view, true) else host.allAppCancelSearch.call(null, view)
        return true
    }

    fun createCard(): FrameLayout {
        val original = currentMain()?.let { getUser.call(it) }
            ?: throw IllegalStateException("SIDEBAR_STYLE_NOT_READY")
        val surface = construct(cardClass) as FrameLayout
        cardClass.getMethod("setRadius", Float::class.javaPrimitiveType).call(surface, getRadius.call(original))
        cardClass.getMethod("setWeight", Float::class.javaPrimitiveType).call(surface, getWeight.call(original))
        cardClass.getMethod("setPreventCornerOverlap", Boolean::class.javaPrimitiveType).call(surface, false)
        cardClass.getMethod("setUseCompatPadding", Boolean::class.javaPrimitiveType).call(surface, false)
        cardClass.getMethod("setCardBackgroundColor", Int::class.javaPrimitiveType).call(surface, getColor.call(original))
        surface.clipToOutline = true
        surface.isForceDarkAllowed = false
        shadow?.setup?.call(null, surface)
        shadow?.update?.call(null, surface, 1f)
        surface.addView(view, FrameLayout.LayoutParams(-1, -1))
        card = surface
        return surface
    }

    /** 新增背景 View 后必须先完成一次布局，再让厂商模糊管理器读取其窗口坐标。 */
    fun attachBlur(): Boolean {
        val surface = card ?: return false
        if (blur != null) return true
        if (!blurPrepared) {
            blurPrepared = true
            if (!sidebarBlur.available) return true
            blurView = View(context).also { surface.addView(it, 0, FrameLayout.LayoutParams(-1, -1)) }
            return false
        }
        val background = blurView ?: return true
        if (!background.isLaidOut || background.isLayoutRequested ||
            background.width != surface.width || background.height != surface.height
        ) return false
        val session = sidebarBlur.attach(background)
        if (session == null) {
            surface.removeView(background)
            blurView = null
            return true
        }
        background.background?.setBounds(0, 0, background.width, background.height)
        cardClass.getMethod("setCardBackgroundColor", Int::class.javaPrimitiveType).call(surface, 0)
        blur = session
        blurView = background
        updateBlur(1f)
        return true
    }

    fun updateBlur(alpha: Float) {
        blur?.update(alpha)
        card?.let { shadow?.update?.call(null, it, alpha) }
    }

    fun dimensions() = AllAppsPanelGeometry.Dimensions(
        dimension("all_app_panel_max_width"), dimension("all_app_panel_max_height"),
        dimension("all_app_panel_height_small_portrait"), dimension("all_app_panel_margin_min"),
        dimension("all_app_panel_margin_max"), gap.call(null) as Int,
    )

    private fun invokePredicate(method: Method, vararg args: Any?): Any? =
        method.call(if (Modifier.isStatic(method.modifiers)) null else resource, *args)

    fun mode(): AllAppsPanelGeometry.Mode = when {
        invokePredicate(isTabletop, false) == true -> AllAppsPanelGeometry.Mode.Tabletop
        invokePredicate(isLandscape) == true -> AllAppsPanelGeometry.Mode.Landscape
        invokePredicate(isPortrait) == true -> AllAppsPanelGeometry.Mode.Portrait
        else -> AllAppsPanelGeometry.Mode.LargePortrait
    }

    fun close() {
        if (closed) return
        closed = true
        mainHandler.removeCallbacksAndMessages(null)
        recentExecutor.shutdownNow()
        boundAdapter = null
        try {
            if (view.isNotEmpty()) {
                (enterSearch?.call(search) as? Animator)?.cancel()
                (exitSearch?.call(search) as? Animator)?.cancel()
            }
        } finally {
            try {
                if (loading) invokeStopLoadData()
            } finally {
                loading = false
                blurView?.background = null
                blurView = null
                sidebarBlur.close()
                blur = null
                card = null
            }
        }
    }

    private fun dimension(name: String): Int = context.resources.getDimensionPixelSize(resourceId(name, "dimen"))

    @Suppress("DiscouragedApi")
    private fun resourceId(name: String, type: String): Int =
        context.resources.getIdentifier(name, type, ColorOsSidebarTarget.PACKAGE_NAME).also { require(it != 0) }

    private fun Method.call(receiver: Any?, vararg args: Any?): Any? = try {
        invoke(receiver, *args)
    } catch (exception: InvocationTargetException) {
        val cause = exception.cause
        if (cause is Error) throw cause
        throw exception
    }

    private fun construct(type: Class<*>): Any = try {
        type.getConstructor(Context::class.java).newInstance(context)
    } catch (exception: InvocationTargetException) {
        val cause = exception.cause
        if (cause is Error) throw cause
        throw exception
    }

    @Suppress("DiscouragedApi")
    private fun themedContext(loader: ClassLoader): Context {
        val native = (currentMain() as? View)?.context
            ?: loader.loadClass("com.coloros.common.App").getField("sContext").get(null) as? Context
            ?: throw IllegalStateException("ALL_APPS_THEME_CONTEXT_UNAVAILABLE")
        for (name in listOf("couiColorPrimaryTextOnPopup", "couiColorPrimaryNeutral", "couiColorSurfaceWithCard")) {
            val id = native.resources.getIdentifier(name, "attr", ColorOsSidebarTarget.PACKAGE_NAME)
            val value = TypedValue()
            check(id != 0 && native.theme.resolveAttribute(id, value, true) &&
                value.type != TypedValue.TYPE_ATTRIBUTE && value.type != TypedValue.TYPE_NULL
            ) { "ALL_APPS_THEME_ATTRIBUTE_UNAVAILABLE" }
        }
        return native
    }

    companion object {
        const val ALL_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.allpanel.AllAppPanelView"
        const val ADAPTER_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.allpanel.AllAppRecyclerAdapter"
        const val ROUTER_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.data.viewdatahandlers.AllAppDataHandlerImpl"
        const val DATA_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.data.AppLabelData"
        const val BEAN_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.models.beans.EntryBean"
        const val TITLE_DATA_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.data.TitleLabelData"
        const val VIEW_TYPE_CLASS = "com.oplus.smartsidebar.panelview.data.ViewType"
        const val ENTRY_HELPER_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.data.entrybeans.EntryBeanHelper"
        const val RECENT_HEADER_KEY = "flyna_recent_header"
        const val MAX_RECENT_ITEMS = 4
        const val NORMAL_APP_ENTRY_TYPE = 2
        const val SEARCH_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.utils.SearchHelper"
        const val HANDLER_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.data.viewdatahandlers.ViewDataHandlerImpl"
        const val MAIN_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.PanelMainView"
        const val USER_CLASS = "com.oplus.smartsidebar.panelview.edgepanel.mainpanel.UserPanelView"
    }
}
