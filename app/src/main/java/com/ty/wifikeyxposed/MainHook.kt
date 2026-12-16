package com.ty.wifikeyxposed

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WiFi万能钥匙增强模块主入口 (Kotlin 重写版)
 *
 * 适配目标: com.snda.wifilocating 5.2.61 (versionCode 261211)
 *
 * 目标定位不再硬编码混淆类名：所有混淆目标由 [TargetResolver] 通过 APK DEX 的
 * 方法签名/结构关系解析 (详见 TargetResolver 注释)，版本更新后只要签名不变即可复用。
 * 仅保留稳定的语义类名 (MeFragment / MainActivity / HomeDialog ...)。
 */
class MainHook : XposedModule() {

    companion object {
        private const val TAG = "WiFiKeyXposed"
        private const val TARGET_PACKAGE = "com.snda.wifilocating"
        private const val ACTION_RESTART = "com.ty.wifikeyxposed.ACTION_RESTART"
        private const val ACTION_CLEAR_CLOUD = "com.ty.wifikeyxposed.ACTION_CLEAR_CLOUD"

        private val sRestartReceiverRegistered = AtomicBoolean(false)
        private val sOneShotLogs = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    }

    private var mainHandler: Handler? = null
    private var isPerformingForcedHide = false
    private var hostClassLoader: ClassLoader? = null
    private var hostAppClassName: String? = null
    private var hostApkPaths: List<String> = emptyList()
    private var hostDataDir: String? = null
    private var targets: TargetResolver.Targets? = null

    private fun handler(): Handler {
        return mainHandler ?: Handler(Looper.getMainLooper()).also { mainHandler = it }
    }

    private fun isFeatureEnabled(key: String, def: Boolean): Boolean {
        return try {
            val sp: SharedPreferences = getRemotePreferences("settings")
            sp.getBoolean(key, def)
        } catch (_: Exception) {
            def
        }
    }

    private fun updateFeatureState(key: String, value: Boolean) {
        try {
            val sp = getRemotePreferences("settings")
            if (sp.getBoolean(key, !value) != value) {
                sp.edit().putBoolean(key, value).apply()
                log(4, TAG, "Auto-synced tab state: $key -> $value")
            }
        } catch (e: Exception) {
            log(6, TAG, "Failed to update remote prefs: ${e.message}")
        }
    }

    /** 高频 hook 路径只记录首次触发，避免 LSPosed 日志刷屏影响性能 */
    private fun logOnce(key: String, level: Int, message: String) {
        if (sOneShotLogs.add(key)) log(level, TAG, message)
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        super.onPackageReady(param)
        if (param.packageName != TARGET_PACKAGE) return

        mainHandler = Handler(Looper.getMainLooper())
        log(4, TAG, "Hooking into: ${param.packageName}")

        hostClassLoader = param.classLoader
        val info = param.applicationInfo
        hostAppClassName = info?.className
        hostDataDir = info?.dataDir
        val apkPaths = ArrayList<String>()
        info?.sourceDir?.let { apkPaths.add(it) }
        info?.splitSourceDirs?.let { apkPaths.addAll(it) }
        hostApkPaths = apkPaths
        resolveTargets(param.classLoader)
        installAllHooks(param.classLoader)
    }

    private fun resolveTargets(classLoader: ClassLoader) {
        if (hostApkPaths.isEmpty()) fillHostInfoFromActivityThread()
        try {
            val resolver = TargetResolver(classLoader, hostApkPaths, hostDataDir) { level, msg ->
                log(level, TAG, msg)
            }
            targets = resolver.resolve()
        } catch (t: Throwable) {
            log(6, TAG, "目标解析失败: ${t.message}")
            targets = null
        }
    }

    /** 热重载后没有 PackageReadyParam.applicationInfo 时，从 ActivityThread 取当前应用信息。 */
    private fun fillHostInfoFromActivityThread() {
        try {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Context ?: return
            val info = app.applicationInfo ?: return
            hostAppClassName = hostAppClassName ?: info.className
            hostDataDir = hostDataDir ?: info.dataDir
            val paths = ArrayList<String>()
            info.sourceDir?.let { paths.add(it) }
            info.splitSourceDirs?.let { paths.addAll(it) }
            if (paths.isNotEmpty()) hostApkPaths = paths
        } catch (_: Throwable) {
        }
    }

    private fun targetClass(name: String?): Class<*>? {
        if (name.isNullOrEmpty()) return null
        val cl = hostClassLoader ?: return null
        return try {
            cl.loadClass(name)
        } catch (t: Throwable) {
            log(6, TAG, "加载目标类失败 $name: ${t.message}")
            null
        }
    }

    /** 安装全部 hook — 首次加载与热重载后共用 */
    private fun installAllHooks(classLoader: ClassLoader) {
        try {
            log(4, TAG, "=== 开始初始化 hook (5.2.61 适配版) ===")
            hookVipStatus(classLoader)
            log(4, TAG, "hookVipStatus 完成")
            hookBottomNavigation(classLoader)
            log(4, TAG, "hookBottomNavigation 完成")
            hookFloatingBall(classLoader)
            log(4, TAG, "hookFloatingBall 完成")
            hookHomeWidgets(classLoader)
            log(4, TAG, "hookHomeWidgets 完成")
            hookAds(classLoader)
            log(4, TAG, "hookAds 完成")
            hookCloudControl(classLoader)
            log(4, TAG, "hookCloudControl 完成")
            hookTeenagerMode(classLoader)
            log(4, TAG, "hookTeenagerMode 完成")
            hookAntiTamper(classLoader)
            log(4, TAG, "hookAntiTamper 完成")
            hookWifiSilentDelete(classLoader)
            log(4, TAG, "hookWifiSilentDelete 完成")
            hookQuickSettingsBypass(classLoader)
            log(4, TAG, "hookQuickSettingsBypass 完成")
            hookMeFragment(classLoader)
            log(4, TAG, "hookMeFragment 完成")
            hookRestartLogic(classLoader)
            log(4, TAG, "hookRestartLogic 完成")
            log(4, TAG, "=== hook 初始化完成 ===")
        } catch (e: Throwable) {
            log(6, TAG, "Initialization error: ${e.message}")
        }
    }

    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean {
        return try {
            mainHandler?.removeCallbacksAndMessages(null)
            isPerformingForcedHide = false
            val state = ArrayList<Any?>()
            state.add(hostClassLoader)
            state.add(hostAppClassName)
            state.add(ArrayList(hostApkPaths))
            state.add(hostDataDir)
            param.setSavedInstanceState(state)
            log(4, TAG, "Hot reloading: state saved, old generation retiring")
            true
        } catch (t: Throwable) {
            log(6, TAG, "Hot reloading rejected: ${t.message}")
            false
        }
    }

    override fun onHotReloaded(param: XposedModuleInterface.HotReloadedParam) {
        super.onHotReloaded(param)
        try {
            mainHandler = Handler(Looper.getMainLooper())
            val saved = param.savedInstanceState
            if (saved is List<*> && saved.size >= 2) {
                hostClassLoader = saved[0] as? ClassLoader
                if (saved.size >= 5) { // 兼容旧版 5 项状态 [cl, nativeLibDir, appClass, apkPaths, dataDir]
                    hostAppClassName = saved[2] as? String
                    hostApkPaths = (saved[3] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
                    hostDataDir = saved[4] as? String
                } else {
                    hostAppClassName = saved.getOrNull(1) as? String
                    hostApkPaths = (saved.getOrNull(2) as? List<*>)?.filterIsInstance<String>() ?: emptyList()
                    hostDataDir = saved.getOrNull(3) as? String
                }
                log(4, TAG, "Hot reloaded: reinstalling hooks for $TARGET_PACKAGE")
                val cl = hostClassLoader
                if (cl != null) {
                    resolveTargets(cl)
                    installAllHooks(cl)
                }
            } else {
                log(6, TAG, "Hot reloaded but no saved state; hooks not reinstalled")
            }
        } catch (t: Throwable) {
            log(6, TAG, "onHotReloaded error: ${t.message}")
        }
    }

    // ---------------------------------------------------------------------
    // 底栏精简
    // ---------------------------------------------------------------------

    private fun hookBottomNavigation(classLoader: ClassLoader) {
        // 核心 Hook A: 模仿青少年模式拦截 Tab 初始化
        try {
            val extensionsKtCls = targetClass(targets?.extensionsKt)
            if (extensionsKtCls == null) {
                log(6, TAG, "ExtentionsKt 未解析到，跳过底栏 Enum 过滤")
            } else {
                for (m in extensionsKtCls.declaredMethods) {
                    if (m.parameterCount != 1 || !m.returnType.isEnum) continue
                    val teenagerEnum = try {
                        m.returnType.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == "TEENAGER" }
                    } catch (_: Throwable) {
                        null
                    }
                    if (teenagerEnum == null) {
                        log(6, TAG, "TEENAGER enum not found for ${m.returnType.name}")
                        continue
                    }
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        val result = chain.proceed()
                        if (result != null) return@Hooker result
                        try {
                            val iVar = chain.args[0]
                            val id = iVar.javaClass.getMethod("getId").invoke(iVar) as? String
                            val prefKey = mapTabIdToPrefKey(id)
                            if (prefKey != null && isFeatureEnabled(prefKey, false)) {
                                logOnce("tab-$id", 4, "Simplified bottom bar (Filter): $id")
                                return@Hooker teenagerEnum
                            }
                        } catch (_: Throwable) {
                        }
                        null
                    })
                }
            }
        } catch (e: Throwable) {
            log(6, TAG, "Failed to hook ExtentionsKt.a: ${e.message}")
        }

        // 核心 Hook C: 拦截 WebTab 开关
        try {
            for (name in targets?.webTabCandidates.orEmpty()) {
                val webTabCls = targetClass(name) ?: continue
                for (m in webTabCls.declaredMethods) {
                    if (m.parameterCount != 0 || m.returnType != Boolean::class.javaPrimitiveType) continue
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        if (isFeatureEnabled("hide_tab_web", false)) false else chain.proceed()
                    })
                    log(4, TAG, "Hooked web tab switch: ${webTabCls.name}.${m.name}()")
                }
            }
        } catch (e: Throwable) {
            log(6, TAG, "WebTab hook failed: ${e.message}")
        }

        // 核心 Hook D: 强制压制 View 可见性 (Catch-all)
        try {
            val viewCls = classLoader.loadClass("android.view.View")
            val setVisibilityMethod = viewCls.getMethod("setVisibility", Int::class.javaPrimitiveType)
            hook(setVisibilityMethod).intercept(XposedInterface.Hooker { chain ->
                if (isPerformingForcedHide) return@Hooker chain.proceed()

                val view = chain.thisObject as? View ?: return@Hooker chain.proceed()
                val id = view.id
                if (id == View.NO_ID) return@Hooker chain.proceed()

                var resName: String? = null
                try {
                    resName = view.resources.getResourceEntryName(id)
                } catch (_: Throwable) {
                }
                if (resName == null || !resName.startsWith("navigation_")) return@Hooker chain.proceed()

                val requestedVisibility = chain.args[0] as Int
                val prefKey = mapResNameToPrefKey(resName) ?: return@Hooker chain.proceed()

                if (requestedVisibility == View.VISIBLE && isFeatureEnabled(prefKey, false)) {
                    logOnce("visibility-$resName", 4, "Blocking Visibility on tab: $resName")
                    return@Hooker chain.proceed(arrayOf<Any?>(View.GONE))
                }
                if (requestedVisibility == View.GONE) {
                    updateFeatureState(prefKey, true)
                }
                chain.proceed()
            })

            val mainActivityCls = targetClass(targets?.mainActivity)
            if (mainActivityCls != null) {
                val onResumeMethod = mainActivityCls.getDeclaredMethod("onResume")
                hook(onResumeMethod).intercept(XposedInterface.Hooker { chain ->
                    val result = chain.proceed()
                    val activity = chain.thisObject
                    handler().postDelayed({ refreshBottomTabs(activity) }, 1500)
                    result
                })
            }
        } catch (e: Throwable) {
            log(6, TAG, "Failed to hook BottomNavigation catch-all: ${e.message}")
        }
    }

    private fun mapTabIdToPrefKey(id: String?): String? {
        return when (id) {
            "connect" -> "hide_tab_home"
            "nearby" -> "hide_tab_nearby"
            "movie" -> "hide_tab_video"
            "welfare" -> "hide_tab_welfare"
            "im" -> "hide_tab_im"
            "guard" -> "hide_tab_guard"
            "mine" -> "hide_tab_me"
            "deepseek" -> "hide_tab_deepseek"
            "shopmall" -> "hide_tab_shopmall"
            "bus" -> "hide_tab_bus"
            "film" -> "hide_tab_film"
            "ai" -> "hide_tab_ai"
            "kouxin" -> "hide_tab_kouxin"
            else -> null
        }
    }

    private fun mapResNameToPrefKey(resName: String?): String? {
        return when (resName) {
            "navigation_home" -> "hide_tab_home"
            "navigation_nearby" -> "hide_tab_nearby"
            "navigation_video" -> "hide_tab_video"
            "navigation_welfare" -> "hide_tab_welfare"
            "navigation_im" -> "hide_tab_im"
            "navigation_web" -> "hide_tab_web"
            "navigation_guard" -> "hide_tab_guard"
            "navigation_me" -> "hide_tab_me"
            "navigation_kouxin" -> "hide_tab_kouxin"
            else -> null
        }
    }

    private fun refreshBottomTabs(mainActivity: Any?) {
        try {
            isPerformingForcedHide = true
            val activity = mainActivity as? Activity ?: return
            val root = activity.window.decorView
            val tabNames = arrayOf(
                "navigation_home", "navigation_nearby", "navigation_video",
                "navigation_welfare", "navigation_im", "navigation_web",
                "navigation_guard", "navigation_me", "navigation_kouxin"
            )
            for (name in tabNames) {
                val id = activity.resources.getIdentifier(name, "id", TARGET_PACKAGE)
                if (id != 0) {
                    val v = root.findViewById<View>(id)
                    if (v != null) {
                        val prefKey = mapResNameToPrefKey(name)
                        if (prefKey != null) {
                            if (isFeatureEnabled(prefKey, false)) {
                                logOnce("gone-$name", 4, "Forcing GONE on tab: $name")
                                v.visibility = View.GONE
                            } else if (v.visibility == View.GONE) {
                                updateFeatureState(prefKey, true)
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            isPerformingForcedHide = false
        }
    }

    // ---------------------------------------------------------------------
    // 主页工具/广告精简
    // ---------------------------------------------------------------------

    private fun hookHomeWidgets(classLoader: ClassLoader) {
        if (!isAnyToolHideEnabled() && !isFeatureEnabled("remove_ads", false) && !isFeatureEnabled("hide_speed_up", false)) return
        try {
            val homeDialogCls = targetClass(targets?.homeDialog) ?: return
            var n0Method: Method? = null
            for (m in homeDialogCls.declaredMethods) {
                if (m.name == "n0" && m.parameterCount == 7) {
                    n0Method = m
                    break
                }
            }
            val target = n0Method ?: return
            hook(target).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val dialog = chain.thisObject
                    var bindingField: Field? = null
                    for (f in dialog.javaClass.declaredFields) {
                        if (f.type.name.contains("DialogHomeBinding")) {
                            bindingField = f
                            break
                        }
                    }
                    if (bindingField == null) {
                        bindingField = dialog.javaClass.getDeclaredField("g")
                    }
                    bindingField.isAccessible = true
                    val binding = bindingField.get(dialog)
                    if (binding != null) {
                        val rnField = binding.javaClass.getField("rnLayout")
                        val getRootMethod = binding.javaClass.getMethod("getRoot")
                        val rootView = getRootMethod.invoke(binding) as? View
                        if (rootView is ViewGroup) {
                            val rootVg = rootView
                            rootVg.postDelayed({ hideSpecialViews(rootVg) }, 500)
                            rootVg.postDelayed({ hideSpecialViews(rootVg) }, 2000)
                            rootVg.postDelayed({ hideSpecialViews(rootVg) }, 5000)
                            rootVg.viewTreeObserver.addOnGlobalLayoutListener(
                                object : ViewTreeObserver.OnGlobalLayoutListener {
                                    override fun onGlobalLayout() {
                                        hideSpecialViews(rootVg)
                                    }
                                }
                            )
                        }
                    }
                } catch (e: Throwable) {
                    log(6, TAG, "Error in tool hide: ${e.message}")
                }
                result
            })
            log(4, TAG, "Hooked HomeDialog.n0() for tool hide (5.2.61)")
        } catch (e: Throwable) {
            log(6, TAG, "Failed to hook HomeDialog.n0(): ${e.message}")
        }
    }

    private fun hideToolsInView(root: View) {
        if (root !is ViewGroup) return
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            val desc = child.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty()) {
                val pk = mapToolDescToPrefKey(desc)
                if (pk != null && isFeatureEnabled(pk, false) && child.visibility != View.GONE) {
                    child.visibility = View.GONE
                    logOnce("tool-desc-$desc", 4, "Hid tool (desc): $desc")
                }
            }
            if (child is TextView) {
                val text = child.text.toString().trim()
                val pk = mapToolDescToPrefKey(text)
                if (pk != null && isFeatureEnabled(pk, false) && child.visibility != View.GONE) {
                    child.visibility = View.GONE
                    logOnce("tool-text-$text", 4, "Hid tool (text): $text")
                }
            }
            if (child is ViewGroup) {
                var found = false
                for (j in 0 until child.childCount) {
                    val sub = child.getChildAt(j)
                    if (sub is TextView) {
                        val text = sub.text.toString().trim()
                        val pk = mapToolDescToPrefKey(text)
                        if (pk != null && isFeatureEnabled(pk, false) && child.visibility != View.GONE) {
                            child.visibility = View.GONE
                            logOnce("tool-child-$text", 4, "Hid tool (child text): $text")
                            found = true
                            break
                        }
                    }
                }
                if (!found) hideToolsInView(child)
            }
        }
    }

    private fun hideViewById(root: ViewGroup, resName: String) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            try {
                val entryName = child.resources.getResourceEntryName(child.id)
                if (resName == entryName && child.visibility != View.GONE) {
                    child.visibility = View.GONE
                }
            } catch (_: Throwable) {
            }
            if (child is ViewGroup) hideViewById(child, resName)
        }
    }

    private fun hideSpecialViews(root: ViewGroup) {
        if (isFeatureEnabled("remove_ads", false)) {
            hideViewById(root, "ad_banner")
        }
        if (isFeatureEnabled("hide_speed_up", false)) {
            hideViewById(root, "speed_up_layout")
        }
        if (isAnyToolHideEnabled()) {
            hideToolsInView(root)
            hideViewById(root, "rnLayout")
        }
    }

    private fun isAnyToolHideEnabled(): Boolean {
        val keys = arrayOf(
            "hide_tool_clean", "hide_tool_speedup", "hide_tool_cooling",
            "hide_tool_speedtest", "hide_tool_network", "hide_tool_security",
            "hide_tool_kuaikan", "hide_tool_novel", "hide_tool_game", "hide_tool_more",
            "hide_tool_pieces", "hide_tool_douyin_coupon", "hide_tool_friend_msg"
        )
        return keys.any { isFeatureEnabled(it, false) }
    }

    private fun mapToolDescToPrefKey(name: String?): String? {
        if (name.isNullOrEmpty()) return null
        return when {
            name == "垃圾清理" -> "hide_tool_clean"
            name == "手机加速" -> "hide_tool_speedup"
            name == "手机降温" -> "hide_tool_cooling"
            name == "网络测速" -> "hide_tool_speedtest"
            name == "网络加速" -> "hide_tool_network"
            name == "安全检测" -> "hide_tool_security"
            name.contains("快看") -> "hide_tool_kuaikan"
            name == "免费小说" -> "hide_tool_novel"
            name == "游戏中心" -> "hide_tool_game"
            name == "更多" -> "hide_tool_more"
            name == "文件碎片" -> "hide_tool_pieces"
            name.contains("抖音优惠") -> "hide_tool_douyin_coupon"
            name == "好友消息" -> "hide_tool_friend_msg"
            else -> null
        }
    }

    // ---------------------------------------------------------------------
    // 云控 / 防篡改 / 青少年模式
    // ---------------------------------------------------------------------

    private fun hookCloudControl(classLoader: ClassLoader) {
        try {
            val remoteConfigCls = targetClass(targets?.remoteConfig)
            if (remoteConfigCls == null) {
                log(6, TAG, "IWfRemoteConfig 未解析到，跳过云控配置拦截")
            } else {
            for (m in remoteConfigCls.declaredMethods) {
                if (m.name == "getConfig" || (m.parameterCount == 1 && m.returnType.name == "org.json.JSONObject")) {
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        if (isFeatureEnabled("remove_cloud_control", false)) null else chain.proceed()
                    })
                }
            }
            }
        } catch (_: Throwable) {
        }

        try {
            val adStrategyCls = targetClass(targets?.adStrategy) ?: return
            for (m in adStrategyCls.declaredMethods) {
                if (m.name == "getTaiChiValue" && m.parameterCount == 0) {
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        if (isFeatureEnabled("remove_cloud_control", false)) "" else chain.proceed()
                    })
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun hookTeenagerMode(classLoader: ClassLoader) {
        for (name in targets?.teenImpls.orEmpty()) {
            try {
                val teenagerClass = targetClass(name) ?: continue
                for (m in teenagerClass.declaredMethods) {
                    if (m.parameterCount != 0 || m.returnType != Boolean::class.javaPrimitiveType) continue
                    when (m.name) {
                        "isRunning" -> {
                            hook(m).intercept(XposedInterface.Hooker { chain ->
                                if (isFeatureEnabled("lite_teenager", false)) true else chain.proceed()
                            })
                            log(4, TAG, "Hooked ${teenagerClass.name}.isRunning()")
                        }
                        "isLimited" -> {
                            hook(m).intercept(XposedInterface.Hooker { chain ->
                                if (isFeatureEnabled("lite_teenager", false)) false else chain.proceed()
                            })
                            log(4, TAG, "Hooked ${teenagerClass.name}.isLimited()")
                        }
                    }
                }
                // open(String) / Zf(String) 等口令校验入口：一律放行
                for (m in teenagerClass.declaredMethods) {
                    if (m.parameterCount != 1 || m.returnType != Boolean::class.javaPrimitiveType) continue
                    if (m.parameterTypes[0] != String::class.java) continue
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        if (isFeatureEnabled("lite_teenager", false)) true else chain.proceed()
                    })
                    log(4, TAG, "Hooked ${teenagerClass.name}.${m.name}(String)")
                }
            } catch (e: Throwable) {
                log(6, TAG, "Failed to hook TeenagerMode ($name): ${e.message}")
            }
        }
    }

    private fun hookAntiTamper(classLoader: ClassLoader) {
        for (className in targets?.antiTamperClasses.orEmpty()) {
            try {
                val cls = targetClass(className) ?: continue
                for (m in cls.declaredMethods) {
                    if (m.name == "Ye" && m.parameterCount == 0 && m.returnType == Boolean::class.javaPrimitiveType) {
                        hook(m).intercept(XposedInterface.Hooker { chain ->
                            logOnce("ye-$className", 4, "Bypassed isCheat ($className.Ye) → false")
                            false
                        })
                        log(4, TAG, "Hooked $className.Ye() (anti-tamper bypass)")
                        break
                    }
                }
            } catch (e: Throwable) {
                log(6, TAG, "Failed to hook $className.Ye(): ${e.message}")
            }
        }

        for (name in targets?.appManagers.orEmpty()) {
            try {
                val appMgrCls = targetClass(name) ?: continue
                for (m in appMgrCls.declaredMethods) {
                    if (m.name == "is_cheat_" && m.parameterCount == 0) {
                        hook(m).intercept(XposedInterface.Hooker { chain ->
                            logOnce("ischeat", 4, "Bypassed is_cheat_() → false")
                            false
                        })
                        log(4, TAG, "Hooked ${appMgrCls.name}.is_cheat_() (native anti-tamper)")
                        break
                    }
                }
            } catch (e: Throwable) {
                log(6, TAG, "Failed to hook is_cheat_: ${e.message}")
            }
        }
    }

    // ---------------------------------------------------------------------
    // 广告 / 气泡 / VIP
    // ---------------------------------------------------------------------

    private fun hookAds(classLoader: ClassLoader) {
        try {
            val abstractAdsClass = targetClass(targets?.abstractAds)
            if (abstractAdsClass != null) {
                for (m in abstractAdsClass.declaredMethods) {
                    if (m.name == "isBlocked" && m.parameterCount == 0) {
                        hook(m).intercept(XposedInterface.Hooker { chain ->
                            if (isFeatureEnabled("remove_ads", false)) true else chain.proceed()
                        })
                    }
                }
            }
        } catch (_: Throwable) {
        }

        try {
            val adStrategyClass = targetClass(targets?.adStrategy)
            if (adStrategyClass != null) {
                for (m in adStrategyClass.declaredMethods) {
                    if (m.name == "getBlock" && m.parameterCount == 0) {
                        hook(m).intercept(XposedInterface.Hooker { chain ->
                            if (isFeatureEnabled("remove_ads", false)) true else chain.proceed()
                        })
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun hookFloatingBall(classLoader: ClassLoader) {
        if (!isFeatureEnabled("block_coin_task_ball", false)) return
        try {
            val bubbleViewCls = targetClass(targets?.bubbleView) ?: return
            for (m in bubbleViewCls.declaredMethods) {
                if (m.returnType != Void.TYPE) continue
                if (m.name == "showBubbleIfOrNot" || m.name.startsWith("fetchData")) {
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        logOnce("bubble-${bubbleViewCls.simpleName}.${m.name}", 4, "Blocked ${bubbleViewCls.simpleName}.${m.name}() — 广告气泡已屏蔽")
                        null
                    })
                    log(4, TAG, "Hooked ${bubbleViewCls.simpleName}.${m.name}()")
                }
            }
        } catch (e: Throwable) {
            log(6, TAG, "Failed to hook BubbleView: ${e.message}")
        }
    }

    private fun hookVipStatus(classLoader: ClassLoader) {
        if (!isFeatureEnabled("unlock_vip", false)) return

        val t = targets
        if (t == null) {
            log(6, TAG, "VIP hook skipped: resolver targets unavailable")
            return
        }

        // 1) VIP 谓词类（当前为 k80.p5 的 c()/d()，由签名扫描解析）
        try {
            val vipCls = targetClass(t.vipPredicateClass)
            val methodNames = t.vipPredicateMethods.toSet()
            if (vipCls != null && methodNames.isNotEmpty()) {
                for (m in vipCls.declaredMethods) {
                    if (m.name !in methodNames) continue
                    if (m.parameterCount != 1 || m.returnType != Boolean::class.javaPrimitiveType) continue
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        logOnce("vip-${vipCls.name}.${m.name}", 4, "Spoofed ${vipCls.name}.${m.name}(...) → true")
                        true
                    })
                    log(4, TAG, "Hooked ${vipCls.name}.${m.name}() (VIP predicate)")
                }
            }
        } catch (e: Throwable) {
            log(6, TAG, "VIP predicate hook failed: ${e.message}")
        }

        // 2) VIP 信息接口的实现类（当前为 z90.k1）：
        //    从 VIP 谓词字节码中推导出的 isExpired()/isSVIP() 访问器，直接篡改返回值
        try {
            val infoIface = targetClass(t.vipInfoInterface)
            val categoryMethod = infoIface?.declaredMethods?.firstOrNull {
                it.parameterCount == 0 && it.returnType.isEnum
            }
            val categoryValue = categoryMethod?.returnType?.enumConstants?.let { consts ->
                consts.firstOrNull { (it as? Enum<*>)?.name == "SEASON" }
                    ?: consts.firstOrNull { (it as? Enum<*>)?.name == "YEAR" }
                    ?: consts.firstOrNull { (it as? Enum<*>)?.name != "UNKNOWN" }
            }
            val hookedMethods = HashSet<String>()
            fun hookGetter(impl: Class<*>, methodName: String?, returnType: Class<*>, value: Any?) {
                if (methodName.isNullOrEmpty()) return
                var cur: Class<*>? = impl
                while (cur != null) {
                    val m = cur.declaredMethods.firstOrNull {
                        it.name == methodName && it.parameterCount == 0 && it.returnType == returnType
                    }
                    if (m != null) {
                        val key = cur.name + "#" + m.name
                        if (hookedMethods.add(key)) {
                            val owner = cur
                            hook(m).intercept(XposedInterface.Hooker { chain ->
                                logOnce("vipinfo-${owner.name}.${m.name}", 4, "Spoofed VIP info ${owner.name}.${m.name}() → $value")
                                value
                            })
                        }
                        return
                    }
                    cur = cur.superclass
                }
                log(5, TAG, "VIP info getter $methodName not found on ${impl.name}")
            }

            for (name in t.vipInfoImpls) {
                val impl = targetClass(name) ?: continue
                if (impl.isInterface) continue
                hookGetter(impl, t.vipExpiredMethod, Boolean::class.javaPrimitiveType!!, false)
                hookGetter(impl, t.vipSvipMethod, Boolean::class.javaPrimitiveType!!, true)
                if (categoryMethod != null && categoryValue != null) {
                    hookGetter(impl, categoryMethod.name, categoryMethod.returnType, categoryValue)
                }
            }
            log(4, TAG, "VIP info spoof installed (expired=${t.vipExpiredMethod}, svip=${t.vipSvipMethod}, impls=${t.vipInfoImpls})")
        } catch (e: Throwable) {
            log(6, TAG, "VIP info hook failed: ${e.message}")
        }
    }

    // ---------------------------------------------------------------------
    // WiFi 静默删除 / QS / 悬浮窗权限
    // ---------------------------------------------------------------------

    private fun hookWifiSilentDelete(classLoader: ClassLoader) {
        val wifiImpls = targets?.wifiImpls.orEmpty()
        if (wifiImpls.isEmpty()) {
            log(6, TAG, "WiFi 清理目标未解析到，跳过")
            return
        }
        for (wifiName in wifiImpls) {
            try {
                val wifiCls = targetClass(wifiName) ?: continue

                // Hook 1: 拦截内部类里 (boolean, ...) -> void 的“连接前清除配置”方法
                try {
                    val companionCls = wifiCls.declaredFields
                        .map { it.type }
                        .distinct()
                        .firstOrNull { t ->
                            t != wifiCls && t.name.startsWith(wifiCls.name + "$") &&
                                t.declaredMethods.any {
                                    it.parameterCount == 2 &&
                                        it.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                                        it.returnType == Void.TYPE
                                }
                        }
                    if (companionCls != null) {
                        val clearMethod = companionCls.declaredMethods.first {
                            it.parameterCount == 2 &&
                                it.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                                it.returnType == Void.TYPE
                        }
                        hook(clearMethod).intercept(XposedInterface.Hooker { chain ->
                            if (isFeatureEnabled("block_wifi_clear_config", false)) {
                                logOnce("wifi-clear", 4, "Blocked: ${companionCls.simpleName}.${clearMethod.name} (clearAppConfiged) — 阻止连接前静默清除网络配置")
                                return@Hooker chain.proceed(arrayOf<Any?>(false, chain.args[1]))
                            }
                            chain.proceed()
                        })
                        log(4, TAG, "Hooked: ${clearMethod.declaringClass.name}.${clearMethod.name}(boolean, ...)")
                    } else {
                        log(6, TAG, "WiFi 清配置内部类未找到 ($wifiCls)")
                    }
                } catch (e: Throwable) {
                    log(6, TAG, "Failed to hook WiFi clear-config: ${e.message}")
                }

                // Hook 2: 拦截带 WIFI_KEY_MODE 参数的 void 方法，关闭“先删后加”模式
                try {
                    val boolFields = wifiCls.declaredFields.filter {
                        it.type == Boolean::class.javaPrimitiveType
                    }
                    for (m in wifiCls.declaredMethods) {
                        if (m.returnType != Void.TYPE) continue
                        if (m.parameterTypes.none { it.name.endsWith("WIFI_KEY_MODE") }) continue
                        hook(m).intercept(XposedInterface.Hooker { chain ->
                            if (isFeatureEnabled("block_wifi_delete_model", false)) {
                                try {
                                    val inst = chain.thisObject
                                    for (f in boolFields) {
                                        f.isAccessible = true
                                        f.setBoolean(inst, false)
                                    }
                                    logOnce("wifi-delmodel-$wifiName", 4, "Blocked: $wifiName.${m.name}() useDeleteModel — 禁止先删后加连接模式")
                                } catch (e: Throwable) {
                                    log(6, TAG, "Failed to disable useDeleteModel: ${e.message}")
                                }
                            }
                            chain.proceed()
                        })
                        log(4, TAG, "Hooked: $wifiName.${m.name}(..., WIFI_KEY_MODE) (useDeleteModel control)")
                    }
                } catch (e: Throwable) {
                    log(6, TAG, "Failed to hook WiFi delete-model: ${e.message}")
                }

                // Hook 3: 拦截 n() — 连接失败后静默清理 WiFi 配置
                try {
                    val nMethod = wifiCls.declaredMethods.firstOrNull {
                        it.name == "n" && it.parameterCount == 0 && it.returnType == Void.TYPE
                    }
                    if (nMethod != null) {
                        hook(nMethod).intercept(XposedInterface.Hooker { chain ->
                            if (isFeatureEnabled("block_wifi_post_clean", false)) {
                                logOnce("wifi-postclean-$wifiName", 4, "Blocked: $wifiName.n() — 阻止连接失败后静默清理网络配置")
                                return@Hooker null
                            }
                            chain.proceed()
                        })
                        log(4, TAG, "Hooked: $wifiName.n() (post-connect cleanup)")
                    }
                } catch (e: Throwable) {
                    log(6, TAG, "Failed to hook WiFi post-clean: ${e.message}")
                }
            } catch (e: Throwable) {
                log(6, TAG, "Failed to hook WiFi silent delete ($wifiName): ${e.message}")
            }
        }
    }

    private fun hookQuickSettingsBypass(classLoader: ClassLoader) {
        // 主 Hook: QS 磁贴已添加检查 (当前实现类 rq0.a 的 Rq()Z) → 恒为 true
        for (qsName in targets?.qsImpls.orEmpty()) {
            try {
                val qsCls = targetClass(qsName) ?: continue
                val rqMethod = qsCls.declaredMethods.firstOrNull {
                    it.name == "Rq" && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType
                } ?: continue
                hook(rqMethod).intercept(XposedInterface.Hooker { chain ->
                    if (isFeatureEnabled("bypass_qs_guide", false)) {
                        logOnce("qs-$qsName", 4, "Bypassed QS tile check ($qsName.Rq) → true")
                        true
                    } else {
                        chain.proceed()
                    }
                })
                log(4, TAG, "Hooked: $qsName.Rq() (QS tile added check)")
            } catch (e: Throwable) {
                log(6, TAG, "Failed to hook QS check ($qsName): ${e.message}")
            }
        }

        // 悬浮窗权限绕过: permission 包内接受单个参数的 boolean 判定方法
        for (permName in targets?.permissionCheckers.orEmpty()) {
            try {
                val permCls = targetClass(permName) ?: continue
                for (m in permCls.declaredMethods) {
                    if (m.returnType != Boolean::class.javaPrimitiveType) continue
                    if (m.parameterCount != 1) continue
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        if (isFeatureEnabled("bypass_overlay_guide", false)) {
                            if (containsSystemAlertWindow(chain.args[0])) {
                                logOnce("perm-${permCls.simpleName}.${m.name}", 4, "Spoofed ${permCls.simpleName}.${m.name}(${chain.args[0]}) → true")
                                return@Hooker true
                            }
                        }
                        chain.proceed()
                    })
                    log(4, TAG, "Hooked: $permName.${m.name}(${m.parameterTypes[0].simpleName})")
                }
            } catch (e: Throwable) {
                log(6, TAG, "Failed to hook permission checker ($permName): ${e.message}")
            }
        }
    }

    /** 判断权限请求参数对象内的字符串字段是否指向 SYSTEM_ALERT_WINDOW。 */
    private fun containsSystemAlertWindow(arg: Any?): Boolean {
        if (arg == null) return false
        if (arg is String) return arg.contains("system_alert_window")
        try {
            for (f in arg.javaClass.declaredFields) {
                if (f.type != String::class.java) continue
                try {
                    f.isAccessible = true
                    val v = f.get(arg) as? String
                    if (v != null && v.contains("system_alert_window")) return true
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    // ---------------------------------------------------------------------
    // 我的页面: 设置入口注入 + VIP 横幅隐藏
    // ---------------------------------------------------------------------

    private fun hookMeFragment(classLoader: ClassLoader) {
        try {
            val meFragmentClass = targetClass(targets?.meFragment) ?: return
            for (m in meFragmentClass.declaredMethods) {
                val name = m.name
                val injectPoint = name == "onResume" || name == "onHiddenChanged" || name == "y0"
                if (!injectPoint || m.parameterCount > 1) continue
                try {
                    hook(m).intercept(XposedInterface.Hooker { chain ->
                        val result = chain.proceed()
                        try {
                            val frag = chain.thisObject
                            if (isFeatureEnabled("unlock_vip", false)) {
                                hideVipBanners(frag, isFeatureEnabled("deep_clean_vip", false))
                            }
                            injectCustomSettings(frag)
                        } catch (_: Throwable) {
                        }
                        result
                    })
                } catch (_: Throwable) {
                }
            }
            log(4, TAG, "Hooked MeFragment lifecycle (settings entry + vip banners)")
        } catch (e: Throwable) {
            log(6, TAG, "Failed to hook MeFragment: ${e.message}")
        }
    }

    private fun hideVipBanners(meFragment: Any, deepClean: Boolean) {
        try {
            val binding = findBindingField(meFragment) ?: return
            val promos = arrayOf("regionVip", "regionMovieVip")
            for (name in promos) {
                val v = getFieldSafe(binding, name) ?: continue
                handler().post { v.visibility = View.GONE }
            }
            if (deepClean) {
                val flags = arrayOf("vipFlag", "vipSepWifiFlag", "vipSepMovieFlag")
                for (name in flags) {
                    val v = getFieldSafe(binding, name) ?: continue
                    handler().post { v.visibility = View.GONE }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun injectCustomSettings(meFragment: Any) {
        val binding = findBindingField(meFragment) ?: return
        val anchor = getFieldSafe(binding, "aboutUs") ?: getFieldSafe(binding, "checkUpdate") ?: return
        handler().post {
            try {
                performInjection(anchor)
            } catch (_: Throwable) {
            }
        }
    }

    private fun performInjection(anchorIn: View) {
        var anchor = anchorIn
        val context = anchor.context
        var p: View? = anchor.parent as? View
        if (p !is LinearLayout) {
            val pp = p?.parent
            if (p != null && pp is LinearLayout) {
                anchor = p
                p = pp
            } else {
                return
            }
        }
        val parent = p as LinearLayout
        if (parent.findViewWithTag<View>("wifikey_xposed_entry") != null) return

        val customSetting = TextView(context).apply {
            tag = "wifikey_xposed_entry"
            text = "Wifi万能钥匙增强"
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        if (anchor is TextView) {
            customSetting.setTextColor(anchor.textColors)
            customSetting.setPadding(
                anchor.paddingLeft, anchor.paddingTop, anchor.paddingRight, anchor.paddingBottom
            )
        } else {
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            customSetting.setPadding(pad, pad, pad, pad)
        }
        customSetting.layoutParams = anchor.layoutParams
        customSetting.setOnClickListener {
            val intent = Intent().apply {
                component = ComponentName("com.ty.wifikeyxposed", "com.ty.wifikeyxposed.SettingsActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }

        val index = parent.indexOfChild(anchor)
        parent.addView(customSetting, index + 1)
        val divider = View(context)
        divider.setBackgroundColor(Color.parseColor("#EEEEEE"))
        parent.addView(
            divider, index + 1,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2)
        )
    }

    private fun getFieldSafe(obj: Any, name: String): View? {
        return try {
            val f = obj.javaClass.getField(name)
            f.get(obj) as? View
        } catch (_: Throwable) {
            null
        }
    }

    private fun findBindingField(obj: Any): Any? {
        var curr: Class<*>? = obj.javaClass
        while (curr != null && curr.name != "java.lang.Object") {
            try {
                val f = curr.getDeclaredField("binding")
                f.isAccessible = true
                return f.get(obj)
            } catch (_: Throwable) {
            }
            for (f in curr.declaredFields) {
                if (f.type.name.endsWith("Binding")) {
                    try {
                        f.isAccessible = true
                        val v = f.get(obj)
                        if (v != null) return v
                    } catch (_: Throwable) {
                    }
                }
            }
            curr = curr.superclass
        }
        return null
    }

    // ---------------------------------------------------------------------
    // 重启 / 清除云控广播
    // ---------------------------------------------------------------------

    private fun hookRestartLogic(classLoader: ClassLoader) {
        try {
            val hostClass = targetClass(hostAppClassName)
            val onCreateMethod = hostClass?.declaredMethods?.firstOrNull {
                it.name == "onCreate" && it.parameterCount == 0
            } ?: classLoader.loadClass("android.app.Application").getDeclaredMethod("onCreate")
            hook(onCreateMethod).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val context = chain.thisObject as Context
                    if (!sRestartReceiverRegistered.compareAndSet(false, true)) return@Hooker result
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(c: Context?, intent: Intent?) {
                            when (intent?.action) {
                                ACTION_RESTART -> doSuicide()
                                ACTION_CLEAR_CLOUD -> {
                                    log(4, TAG, "Clearing cloud config files (no auto-restart)...")
                                    if (c != null) clearCloudFiles(c)
                                }
                            }
                        }
                    }
                    val filter = IntentFilter().apply {
                        addAction(ACTION_RESTART)
                        addAction(ACTION_CLEAR_CLOUD)
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        context.registerReceiver(receiver, filter)
                    }
                } catch (e: Throwable) {
                    log(6, TAG, "registerReceiver failed: ${e.message}")
                }
                result
            })
        } catch (e: Throwable) {
            log(6, TAG, "Failed to hook restart logic: ${e.message}")
        }
    }

    private fun doSuicide() {
        log(4, TAG, "Suicide initiated. Killing ${Process.myPid()}")
        Process.killProcess(Process.myPid())
        System.exit(0)
    }

    private fun clearCloudFiles(context: Context) {
        try {
            val filesDir = context.filesDir
            val configPaths = arrayOf("probe", "config", "strategy", "mmkv")
            for (path in configPaths) deleteDir(File(filesDir, path))

            val spDir = File(context.applicationInfo.dataDir, "shared_prefs")
            if (spDir.exists()) {
                spDir.listFiles()?.forEach { f ->
                    val name = f.name
                    if (name.contains("config") || name.contains("strategy") || name.contains("cloud")) {
                        if (!f.delete()) log(4, TAG, "Could not delete: $name")
                    }
                }
            }
            log(4, TAG, "Cloud config cleanup finished.")
        } catch (e: Throwable) {
            log(6, TAG, "Cleanup error: ${e.message}")
        }
    }

    private fun deleteDir(file: File?) {
        if (file == null || !file.exists()) return
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteDir(it) }
        }
        if (!file.delete()) log(4, TAG, "Could not delete file/dir: ${file.name}")
    }
}
