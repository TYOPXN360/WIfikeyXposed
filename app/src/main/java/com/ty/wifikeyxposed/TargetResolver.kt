package com.ty.wifikeyxposed

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * 目标解析器 —— 通过宿主 APK 的 DEX 方法签名定位 Hook 目标。
 *
 * 设计目标:
 *  - 不硬编码混淆后的类名 (例如 5.2.61 的 z90.b1 / k80.p5 / ar0.n)，版本更新后
 *    只要方法签名/结构关系不变就能重新定位到新的类。
 *  - 非混淆的语义类名 (MeFragment/MainActivity/HomeDialog 等) 仍然直接使用；
 *    它们属于稳定的 SDK/UI 入口，不在每次发版被重命名的范围内。
 *  - 扫描结果写入宿主 files 目录缓存 (按 APK 指纹)，同版本后续进程直接命中缓存。
 *
 * 解析规则概览 (全部来自 APK 的 class_data 方法表 + 少量 invoke-interface 引用):
 *  - 青少年模式: 具体类，含 isRunning()Z + isLimited()Z + open(String)Z
 *  - 防篡改 Ye(): 具体类，声明 Ye()Z
 *  - QS 磁贴: 具体类，含 Rq()Z + isSupport()Z
 *  - WiFi 静默清理: 具体类，含 n()V 且有一个以 WIFI_KEY_MODE 为参数返回 void 的方法
 *  - 悬浮窗权限: ...foundation.kernel.permission 包内，含 (String)Z 方法的类
 *  - VIP 判定: 参数为“含 getUid/getUhid 的接口”的静态单参数 boolean 方法；
 *    再通过该接口的“枚举返回值链”排除广告 SDK 的同构类
 *  - VIP 信息接口: 由 VIP 判定方法字节码中 invoke-interface 的返回类型推导，
 *    并沿接口继承链得到 isExpired / isSVIP 两个 boolean 访问器
 */
internal class TargetResolver(
    private val classLoader: ClassLoader,
    private val apkPaths: List<String>,
    private val cacheDir: String?,
    private val log: (Int, String) -> Unit
) {

    data class Targets(
        val teenImpls: List<String> = emptyList(),
        val antiTamperClasses: List<String> = emptyList(),
        val qsImpls: List<String> = emptyList(),
        val wifiImpls: List<String> = emptyList(),
        val permissionCheckers: List<String> = emptyList(),
        val appManagers: List<String> = emptyList(),
        val webTabCandidates: List<String> = emptyList(),
        val vipPredicateClass: String? = null,
        val vipPredicateMethods: List<String> = emptyList(),
        val vipUserManager: String? = null,
        val vipInfoInterface: String? = null,
        val vipExpiredMethod: String? = null,
        val vipSvipMethod: String? = null,
        val vipInfoImpls: List<String> = emptyList(),
        val meFragment: String? = null,
        val mainActivity: String? = null,
        val extensionsKt: String? = null,
        val homeDialog: String? = null,
        val connectDialog: String? = null,
        val bubbleView: String? = null,
        val adStrategy: String? = null,
        val abstractAds: String? = null,
        val remoteConfig: String? = null
    )

    private data class CallRec(val cls: String, val name: String, val proto: String)
    private data class StaticBoolRec(
        val cls: String,
        val name: String,
        val param: String,
        val calls: List<CallRec>
    )

    private class ScanResult {
        val teen = LinkedHashSet<String>()
        val ye = LinkedHashSet<String>()
        val qs = LinkedHashSet<String>()
        val wifi = LinkedHashSet<String>()
        val permission = LinkedHashSet<String>()
        val appManagers = LinkedHashSet<String>()
        val uidInterfaces = HashSet<String>()
        val staticBool = ArrayList<StaticBoolRec>()
        val ifacePairs = ArrayList<Pair<String, String>>()
        val semantic = HashMap<String, MutableList<String>>()
        val webTab = LinkedHashSet<String>()
        val vipInfoParamMethods = ArrayList<Pair<String, String>>()
    }

    fun resolve(): Targets {
        val fingerprint = apkPaths.joinToString("|") { path ->
            val f = File(path)
            "${f.length()}:${f.lastModified()}"
        }
        val cacheFile = cacheDir?.let { File(it, "files/wifikey_xposed_targets_v$CACHE_VERSION.json") }
        if (cacheFile != null) {
            readCache(cacheFile, fingerprint)?.let {
                log(4, "[resolver] 命中解析缓存")
                return it
            }
        }

        val started = System.nanoTime() / 1_000_000L
        val scanned = scan()
        val targets = finalize(scanned)
        log(4, "[resolver] DEX 扫描完成，用时 ${System.nanoTime() / 1_000_000L - started}ms")
        dump(targets)
        if (cacheFile != null) writeCache(cacheFile, fingerprint, targets)
        return targets
    }

    // ------------------------------------------------------------------ scan

    private fun scan(): ScanResult {
        val res = ScanResult()
        for (path in apkPaths) {
            try {
                ZipFile(path).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (!DEX_NAME.matches(entry.name)) continue
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        scanDex(Dex(bytes), res)
                    }
                }
            } catch (t: Throwable) {
                log(6, "[resolver] 读取 ${File(path).name} 失败: ${t.message}")
            }
        }
        return res
    }

    private fun scanDex(d: Dex, res: ScanResult) {
        for (i in 0 until d.classDefsSize) {
            val off = d.classDefsOff + i * 32
            val desc = d.type(d.buf.getInt(off))
            val access = d.buf.getInt(off + 4)
            val isIface = (access and ACC_INTERFACE) != 0

            val simple = simpleName(desc)
            if (simple in SEMANTIC_NAMES) {
                res.semantic.getOrPut(simple) { ArrayList() }.add(desc)
            }
            val interfacesOff = d.buf.getInt(off + 12)
            if (interfacesOff != 0) {
                val count = d.buf.getInt(interfacesOff)
                for (k in 0 until count) {
                    val tidx = d.buf.getShort(interfacesOff + 4 + k * 2).toInt() and 0xffff
                    res.ifacePairs.add(desc to d.type(tidx))
                }
            }

            var hasRunning = false
            var hasLimited = false
            var hasOpen = false
            var hasRq = false
            var hasSupport = false
            var hasN = false
            var hasWifiKeyModeVoid = false
            var hasGetUid = false
            var hasGetUhid = false
            var hasStringBool = false
            var hasObjectBool = false
            var hasWebTabReturn = false
            var hasZeroArgBool = false

            val dataOff = d.buf.getInt(off + 24)
            if (dataOff != 0) {
                val p = IntArray(1)
                p[0] = dataOff
                val sf = d.readUleb(p)
                val inf = d.readUleb(p)
                val dm = d.readUleb(p)
                val vm = d.readUleb(p)
                repeat(sf + inf) {
                    d.readUleb(p)
                    d.readUleb(p)
                }
                for (section in 0..1) {
                    val count = if (section == 0) dm else vm
                    var midx = 0
                    repeat(count) {
                        midx += d.readUleb(p)
                        val mAccess = d.readUleb(p)
                        val codeOff = d.readUleb(p)
                        val name = d.methodName(midx)
                        val proto = d.methodProto(midx)

                        if (name == "isRunning" && proto == "()Z") hasRunning = true
                        if (name == "isLimited" && proto == "()Z") hasLimited = true
                        if (name == "open" && proto == "(Ljava/lang/String;)Z") hasOpen = true
                        if (name == "Ye" && proto == "()Z" && !isIface) res.ye.add(desc)
                        if (name == "Rq" && proto == "()Z") hasRq = true
                        if (name == "isSupport" && proto == "()Z") hasSupport = true
                        if (name == "n" && proto == "()V") hasN = true
                        if (proto.endsWith("Lcom/wifitutu/link/foundation/kernel/WIFI_KEY_MODE;)V")) {
                            hasWifiKeyModeVoid = true
                        }
                        if (name == "is_cheat_" && proto == "()Z") res.appManagers.add(desc)
                        if (name == "getUid" && proto == "()Ljava/lang/String;") hasGetUid = true
                        if (name == "getUhid" && proto == "()Ljava/lang/String;") hasGetUhid = true
                        if (desc.startsWith(PERMISSION_PREFIX) && !isIface && proto == "(Ljava/lang/String;)Z") {
                            hasStringBool = true
                        }
                        if (isSingleObjectBoolProto(proto) && proto != "(Ljava/lang/String;)Z") {
                            hasObjectBool = true
                        }
                        if (proto.endsWith("Lcom/wifitutu/widget/svc/wkconfig/config/api/generate/app/AppHomeWebTab;")) {
                            hasWebTabReturn = true
                        }
                        if (proto == "()Z") hasZeroArgBool = true

                        if (proto.contains(VIP_INFO_SIMPLE)) {
                            val ret = proto.substringAfter(')')
                            if (ret != "V") res.vipInfoParamMethods.add(desc to ret)
                        }

                        if ((mAccess and ACC_STATIC) != 0 && isSingleObjectBoolProto(proto)) {
                            val param = proto.substring(1, proto.length - 2)
                            res.staticBool.add(
                                StaticBoolRec(desc, name, param, d.interfaceCalls(codeOff))
                            )
                        }
                    }
                }
            }

            if (!isIface && hasRunning && hasLimited && hasOpen) res.teen.add(desc)
            if (!isIface && hasRq && hasSupport) res.qs.add(desc)
            if (!isIface && hasN && hasWifiKeyModeVoid) res.wifi.add(desc)
            if (!isIface && hasStringBool && hasObjectBool) res.permission.add(desc)
            if (isIface && hasGetUid && hasGetUhid) res.uidInterfaces.add(desc)
            if (!isIface && hasWebTabReturn && hasZeroArgBool) res.webTab.add(desc)
        }
    }

    private fun isSingleObjectBoolProto(proto: String): Boolean {
        if (!proto.startsWith("(L") || !proto.endsWith(")Z")) return false
        return proto.indexOf(')') == proto.length - 2 && proto.indexOf(';') == proto.length - 3
    }

    // -------------------------------------------------------------- finalize

    private fun finalize(res: ScanResult): Targets {
        val implsByIface = HashMap<String, MutableList<String>>()
        for ((cls, iface) in res.ifacePairs) {
            implsByIface.getOrPut(iface) { ArrayList() }.add(cls)
        }

        val antiTamper = res.ye.filter { cls ->
            // 只保留具体类 (接口上的抽象方法无法真正拦截)
            loadClass(cls)?.isInterface == false
        }

        val vip = resolveVip(res, implsByIface)

        fun pick(name: String, prefer: String? = null): String? {
            val list = res.semantic[name] ?: return null
            if (list.size > 1) log(5, "[resolver] 语义类 $name 命中 ${list.size} 个: $list")
            return prefer?.let { p -> list.firstOrNull { it.contains(p) } } ?: list.firstOrNull()
        }

        return Targets(
            teenImpls = res.teen.mapNotNull { binaryName(it) },
            antiTamperClasses = antiTamper.mapNotNull { binaryName(it) },
            qsImpls = res.qs.mapNotNull { binaryName(it) },
            wifiImpls = res.wifi.mapNotNull { binaryName(it) },
            permissionCheckers = res.permission.mapNotNull { binaryName(it) },
            appManagers = res.appManagers.mapNotNull { binaryName(it) },
            webTabCandidates = res.webTab.mapNotNull { binaryName(it) },
            vipPredicateClass = vip?.predicateClass,
            vipPredicateMethods = vip?.predicateMethods ?: emptyList(),
            vipUserManager = vip?.userManagerClass,
            vipInfoInterface = vip?.infoInterfaceClass,
            vipExpiredMethod = vip?.expiredMethod,
            vipSvipMethod = vip?.svipMethod,
            vipInfoImpls = vip?.impls ?: emptyList(),
            meFragment = pick("MeFragment")?.let { binaryName(it) },
            mainActivity = pick("MainActivity")?.let { binaryName(it) },
            extensionsKt = pick("ExtentionsKt")?.let { binaryName(it) },
            homeDialog = pick("HomeDialog")?.let { binaryName(it) },
            connectDialog = pick("ConnectDialog")?.let { binaryName(it) },
            bubbleView = pick("BubbleView")?.let { binaryName(it) },
            adStrategy = pick("AdStrategy")?.let { binaryName(it) },
            abstractAds = pick("AbstractAds")?.let { binaryName(it) },
            remoteConfig = pick("IWfRemoteConfig", "com/link/ida/")?.let { binaryName(it) }
        )
    }

    private data class VipResolution(
        val predicateClass: String,
        val predicateMethods: List<String>,
        val userManagerClass: String,
        val infoInterfaceClass: String,
        val expiredMethod: String,
        val svipMethod: String,
        val impls: List<String>
    )

    private fun resolveVip(
        res: ScanResult,
        implsByIface: Map<String, List<String>>
    ): VipResolution? {
        val candidates = res.staticBool.filter { it.param in res.uidInterfaces }
        if (candidates.isEmpty()) return null

        val superIfaces = HashMap<String, MutableList<String>>()
        for ((cls, iface) in res.ifacePairs) {
            if (cls.startsWith("L") && cls.endsWith(";")) {
                superIfaces.getOrPut(cls) { ArrayList() }.add(iface)
            }
        }

        data class Group(val cls: String, val param: String, val methods: List<StaticBoolRec>)
        val groups = candidates.groupBy { it.cls to it.param }.map { (k, v) -> Group(k.first, k.second, v) }

        val viable = groups.filter { g ->
            val paramCls = loadClass(g.param) ?: return@filter false
            val cls = loadClass(g.cls) ?: return@filter false
            paramCls.isInterface && !cls.isInterface && interfaceExposesEnum(paramCls)
        }
        if (viable.isEmpty()) return null
        val best = viable.maxByOrNull { it.methods.size } ?: return null
        if (viable.size > 1) {
            log(5, "[resolver] VIP 谓词候选多个: ${viable.map { it.cls to it.methods.size }}，选择 ${best.cls}")
        }

        // 从字节码里的 invoke-interface 调用找 UserManager -> VIPInfo 访问器
        val allCalls = best.methods.flatMap { it.calls }
        val accessor = allCalls.firstOrNull { c ->
            c.cls == best.param && c.proto.startsWith("()L") && returnTypeHasBoolGetter(c.proto)
        }
        val infoIface = accessor?.proto?.substringAfter(')')
        if (infoIface == null) {
            log(6, "[resolver] 未能从 VIP 谓词方法推导 VIPInfo 接口")
        }

        val ancestors = if (infoIface != null) interfaceAncestors(infoIface, superIfaces) else emptySet()
        val boolSets = best.methods.map { rec ->
            rec.calls.asSequence()
                .filter { it.cls in ancestors && it.proto == "()Z" }
                .map { it.name }
                .toSet()
        }
        val union = boolSets.flatten().toSet()
        val common = if (boolSets.isEmpty()) emptySet() else boolSets.reduce { a, b -> a.intersect(b) }
        val extra = union - common
        val expired = common.firstOrNull()
            ?: if (infoIface != null && "n" in union) "n" else null
        val svipDirect = extra.firstOrNull { name ->
            best.methods.any { rec ->
                rec.calls.any { it.cls == infoIface && it.name == name && it.proto == "()Z" }
            }
        }
        val svip = svipDirect ?: extra.firstOrNull()
            ?: if (infoIface != null && "x" in union) "x" else null

        val impls = if (infoIface != null) {
            val main = res.vipInfoParamMethods
                .map { it.second }
                .firstOrNull { it in implsByIface[infoIface].orEmpty() }
            if (main != null) listOf(main)
            else implsByIface[infoIface].orEmpty().filter { desc ->
                loadClass(desc)?.isInterface == false
            }
        } else {
            emptyList()
        }

        return VipResolution(
            predicateClass = binaryName(best.cls) ?: best.cls,
            predicateMethods = best.methods.map { it.name }.distinct(),
            userManagerClass = binaryName(best.param) ?: best.param,
            infoInterfaceClass = infoIface?.let { binaryName(it) } ?: "",
            expiredMethod = expired ?: "",
            svipMethod = svip ?: "",
            impls = impls.mapNotNull { binaryName(it) }
        )
    }

    private fun interfaceAncestors(desc: String, superIfaces: Map<String, List<String>>): Set<String> {
        val out = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        out.add(desc)
        queue.add(desc)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            superIfaces[cur]?.forEach { iface ->
                if (out.add(iface)) queue.add(iface)
            }
        }
        return out
    }

    private fun returnTypeHasBoolGetter(proto: String): Boolean {
        val desc = proto.substringAfter(')')
        val cls = loadClass(desc) ?: return false
        return try {
            cls.declaredMethods.any { it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType }
        } catch (_: Throwable) {
            false
        }
    }

    /** 参数接口的方法是否暴露了“枚举返回值链”(VIPInfo 接口 f() 返回 VIP_CATEGORY 之类)。 */
    private fun interfaceExposesEnum(iface: Class<*>): Boolean {
        return try {
            iface.declaredMethods.any { m ->
                if (m.parameterCount != 0) return@any false
                val rt = m.returnType
                if (rt.isEnum) return@any true
                if (rt.isPrimitive || rt.name.startsWith("java.")) return@any false
                try {
                    rt.declaredMethods.any { m2 -> m2.parameterCount == 0 && m2.returnType.isEnum }
                } catch (_: Throwable) {
                    false
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun loadClass(desc: String): Class<*>? {
        val name = binaryName(desc) ?: return null
        return try {
            Class.forName(name, false, classLoader)
        } catch (_: Throwable) {
            null
        }
    }

    // --------------------------------------------------------------- helpers

    private fun binaryName(desc: String): String? {
        if (!desc.startsWith("L") || !desc.endsWith(";")) return null
        return desc.substring(1, desc.length - 1).replace('/', '.')
    }

    private fun simpleName(desc: String): String {
        val slash = desc.lastIndexOf('/')
        return if (slash >= 0) desc.substring(slash + 1, desc.length - 1)
        else desc.trim('L', ';')
    }

    private fun dump(t: Targets) {
        log(4, "[resolver] teen=${t.teenImpls}")
        log(4, "[resolver] antiTamper=${t.antiTamperClasses}")
        log(4, "[resolver] qs=${t.qsImpls}")
        log(4, "[resolver] wifi=${t.wifiImpls}")
        log(4, "[resolver] permission=${t.permissionCheckers}")
        log(4, "[resolver] appManagers=${t.appManagers}")
        log(4, "[resolver] vipPredicate=${t.vipPredicateClass}.${t.vipPredicateMethods}")
        log(4, "[resolver] vipInfo=${t.vipInfoInterface} expired=${t.vipExpiredMethod} svip=${t.vipSvipMethod}")
        log(4, "[resolver] vipInfoImpls=${t.vipInfoImpls}")
        log(4, "[resolver] semantic: main=${t.mainActivity} me=${t.meFragment} ext=${t.extensionsKt} home=${t.homeDialog} connect=${t.connectDialog} web=${t.webTabCandidates}")
    }

    // ----------------------------------------------------------------- cache

    private fun readCache(file: File, fingerprint: String): Targets? {
        return try {
            if (!file.exists()) return null
            val json = JSONObject(file.readText())
            if (json.optInt("version") != CACHE_VERSION) return null
            if (json.optString("fingerprint") != fingerprint) return null
            Targets(
                teenImpls = json.strings("teenImpls"),
                antiTamperClasses = json.strings("antiTamperClasses"),
                qsImpls = json.strings("qsImpls"),
                wifiImpls = json.strings("wifiImpls"),
                permissionCheckers = json.strings("permissionCheckers"),
                appManagers = json.strings("appManagers"),
                webTabCandidates = json.strings("webTabCandidates"),
                vipPredicateClass = json.nullableString("vipPredicateClass"),
                vipPredicateMethods = json.strings("vipPredicateMethods"),
                vipUserManager = json.nullableString("vipUserManager"),
                vipInfoInterface = json.nullableString("vipInfoInterface"),
                vipExpiredMethod = json.nullableString("vipExpiredMethod"),
                vipSvipMethod = json.nullableString("vipSvipMethod"),
                vipInfoImpls = json.strings("vipInfoImpls"),
                meFragment = json.nullableString("meFragment"),
                mainActivity = json.nullableString("mainActivity"),
                extensionsKt = json.nullableString("extensionsKt"),
                homeDialog = json.nullableString("homeDialog"),
                connectDialog = json.nullableString("connectDialog"),
                bubbleView = json.nullableString("bubbleView"),
                adStrategy = json.nullableString("adStrategy"),
                abstractAds = json.nullableString("abstractAds"),
                remoteConfig = json.nullableString("remoteConfig")
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeCache(file: File, fingerprint: String, t: Targets) {
        try {
            file.parentFile?.mkdirs()
            val json = JSONObject()
            json.put("version", CACHE_VERSION)
            json.put("fingerprint", fingerprint)
            json.putStrings("teenImpls", t.teenImpls)
            json.putStrings("antiTamperClasses", t.antiTamperClasses)
            json.putStrings("qsImpls", t.qsImpls)
            json.putStrings("wifiImpls", t.wifiImpls)
            json.putStrings("permissionCheckers", t.permissionCheckers)
            json.putStrings("appManagers", t.appManagers)
            json.putStrings("webTabCandidates", t.webTabCandidates)
            json.put("vipPredicateClass", t.vipPredicateClass ?: JSONObject.NULL)
            json.putStrings("vipPredicateMethods", t.vipPredicateMethods)
            json.put("vipUserManager", t.vipUserManager ?: JSONObject.NULL)
            json.put("vipInfoInterface", t.vipInfoInterface ?: JSONObject.NULL)
            json.put("vipExpiredMethod", t.vipExpiredMethod ?: JSONObject.NULL)
            json.put("vipSvipMethod", t.vipSvipMethod ?: JSONObject.NULL)
            json.putStrings("vipInfoImpls", t.vipInfoImpls)
            json.put("meFragment", t.meFragment ?: JSONObject.NULL)
            json.put("mainActivity", t.mainActivity ?: JSONObject.NULL)
            json.put("extensionsKt", t.extensionsKt ?: JSONObject.NULL)
            json.put("homeDialog", t.homeDialog ?: JSONObject.NULL)
            json.put("connectDialog", t.connectDialog ?: JSONObject.NULL)
            json.put("bubbleView", t.bubbleView ?: JSONObject.NULL)
            json.put("adStrategy", t.adStrategy ?: JSONObject.NULL)
            json.put("abstractAds", t.abstractAds ?: JSONObject.NULL)
            json.put("remoteConfig", t.remoteConfig ?: JSONObject.NULL)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(json.toString())
                tmp.delete()
            }
        } catch (t: Throwable) {
            log(5, "[resolver] 写缓存失败: ${t.message}")
        }
    }

    private fun JSONObject.putStrings(key: String, values: List<String>) {
        val arr = JSONArray()
        values.forEach { arr.put(it) }
        put(key, arr)
    }

    private fun JSONObject.strings(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) out.add(arr.optString(i))
        return out
    }

    private fun JSONObject.nullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------- DEX

    private class Dex(private val data: ByteArray) {
        val buf: ByteBuffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val stringIdsOff: Int = buf.getInt(60)
        val typeIdsOff: Int = buf.getInt(68)
        val protoIdsOff: Int = buf.getInt(76)
        val methodIdsSize: Int = buf.getInt(88)
        val methodIdsOff: Int = buf.getInt(92)
        val classDefsSize: Int = buf.getInt(96)
        val classDefsOff: Int = buf.getInt(100)

        private val stringCache = HashMap<Int, String>()
        private val typeCache = HashMap<Int, String>()

        fun string(idx: Int): String {
            stringCache[idx]?.let { return it }
            var pos = buf.getInt(stringIdsOff + idx * 4)
            pos = skipUleb(pos)
            val out = StringBuilder(32)
            while (true) {
                val b = data[pos++].toInt() and 0xff
                if (b == 0) break
                when {
                    b < 0x80 -> out.append(b.toChar())
                    (b and 0xe0) == 0xc0 -> {
                        val b2 = data[pos++].toInt() and 0xff
                        out.append((((b and 0x1f) shl 6) or (b2 and 0x3f)).toChar())
                    }
                    else -> {
                        val b2 = data[pos++].toInt() and 0xff
                        val b3 = data[pos++].toInt() and 0xff
                        out.append((((b and 0x0f) shl 12) or ((b2 and 0x3f) shl 6) or (b3 and 0x3f)).toChar())
                    }
                }
            }
            val s = out.toString()
            stringCache[idx] = s
            return s
        }

        private fun skipUleb(start: Int): Int {
            var p = start
            while ((data[p].toInt() and 0x80) != 0) p++
            return p + 1
        }

        fun readUleb(p: IntArray): Int {
            var result = 0
            var shift = 0
            while (true) {
                val b = data[p[0]++].toInt() and 0xff
                result = result or ((b and 0x7f) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
                if (shift > 35) break
            }
            return result
        }

        fun type(idx: Int): String {
            typeCache[idx]?.let { return it }
            val s = string(buf.getInt(typeIdsOff + idx * 4))
            typeCache[idx] = s
            return s
        }

        private fun proto(idx: Int): String {
            val p = protoIdsOff + idx * 12
            val retType = buf.getInt(p + 4)
            val paramsOff = buf.getInt(p + 8)
            val sb = StringBuilder("(")
            if (paramsOff != 0) {
                val n = buf.getInt(paramsOff)
                for (i in 0 until n) {
                    val tidx = buf.getShort(paramsOff + 4 + i * 2).toInt() and 0xffff
                    sb.append(type(tidx))
                }
            }
            sb.append(')').append(type(retType))
            return sb.toString()
        }

        fun methodName(idx: Int): String = string(buf.getInt(methodIdsOff + idx * 8 + 4))

        fun methodProto(idx: Int): String {
            val protoIdx = buf.getShort(methodIdsOff + idx * 8 + 2).toInt() and 0xffff
            return proto(protoIdx)
        }

        /** 扫描 code item 里的 invoke-interface (0x72/0x78)，返回被调用方法引用。 */
        fun interfaceCalls(codeOff: Int): List<CallRec> {
            if (codeOff == 0) return emptyList()
            val insnsSize = buf.getInt(codeOff + 12)
            if (insnsSize <= 1) return emptyList()
            val insnsOff = codeOff + 16
            val out = ArrayList<CallRec>(4)
            for (i in 0 until insnsSize - 1) {
                val op = data[insnsOff + i * 2].toInt() and 0xff
                if (op != 0x72 && op != 0x78) continue
                val midx = buf.getShort(insnsOff + (i + 1) * 2).toInt() and 0xffff
                if (midx >= methodIdsSize) continue
                val cls = type(buf.getShort(methodIdsOff + midx * 8).toInt() and 0xffff)
                val protoIdx = buf.getShort(methodIdsOff + midx * 8 + 2).toInt() and 0xffff
                out.add(CallRec(cls, string(buf.getInt(methodIdsOff + midx * 8 + 4)), proto(protoIdx)))
            }
            return out
        }
    }

    private companion object {
        const val CACHE_VERSION = 3
        const val ACC_STATIC = 0x8
        const val ACC_INTERFACE = 0x200
        const val PERMISSION_PREFIX = "Lcom/wifitutu/link/foundation/kernel/permission/"
        const val VIP_INFO_SIMPLE = "BridgeUserVipInfo;"
        val DEX_NAME = Regex("classes\\d*\\.dex")
        val SEMANTIC_NAMES = setOf(
            "MeFragment",
            "MainActivity",
            "ExtentionsKt",
            "HomeDialog",
            "ConnectDialog",
            "BubbleView",
            "AdStrategy",
            "AbstractAds",
            "IWfRemoteConfig"
        )
    }
}
