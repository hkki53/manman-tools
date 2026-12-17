package com.haoyunmanman.deviceid

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaDrm
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.LocaleList
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.provider.Settings
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMISSIONS = 1001
        private const val DUMMY_MAC = "02:00:00:00:00:00"
        private const val ZERO_UUID = "00000000-0000-0000-0000-000000000000"
        // Widevine DRM UUID: edef8ba9-79d6-4ace-a3c8-27dcd51d21ed
        private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)
    }

    private data class FieldRow(
        val group: String,
        val name: String,
        val value: String
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootLayout: LinearLayout
    private lateinit var listContainer: LinearLayout
    private lateinit var spaceBadgeText: TextView
    private lateinit var metaInfoText: TextView
    private lateinit var statusLineText: TextView
    private lateinit var btnPermission: Button

    @Volatile
    private var latestRows: List<FieldRow> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        requestNeededPermissionsOnStart()
        loadAllDeviceInfo()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    private fun buildUi() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                isForceDarkAllowed = false
            }
        }

        // 适配 Android 15/16 强制 Edge-to-Edge，避免顶部状态栏与底部手势条遮挡内容
        rootLayout.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sysBars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
            }
            insets
        }

        // 顶部醒目空间卡片
        val uid = Process.myUid()
        val userId = uid / 100000
        val isMainSpace = userId == 0
        val spaceLabel = when {
            isMainSpace -> "主空间（User 0）"
            userId == 150 -> "安全文件夹 / 独立空间（User $userId）"
            else -> "安全文件夹 / 工作空间（User $userId）"
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg(
                fillColor = Color.parseColor("#1E293B"),
                strokeColor = if (isMainSpace) Color.parseColor("#10B981") else Color.parseColor("#F59E0B"),
                radiusDp = 14f,
                strokeWidthDp = 1.6f
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(12), dp(10), dp(12), dp(8))
            }
        }

        spaceBadgeText = TextView(this).apply {
            text = spaceLabel
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            background = makeRoundedBg(
                fillColor = if (isMainSpace) Color.parseColor("#047857") else Color.parseColor("#B45309"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 8f,
                strokeWidthDp = 0f
            )
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        headerCard.addView(spaceBadgeText)

        metaInfoText = TextView(this).apply {
            text = "User ID: $userId  |  UID: $uid\n包名: $packageName"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, dp(8), 0, dp(4))
            setTextIsSelectable(true)
        }
        headerCard.addView(metaInfoText)

        statusLineText = TextView(this).apply {
            text = "正在读取本地设备编号（纯离线，无联网）..."
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(2), 0, dp(8))
        }
        headerCard.addView(statusLineText)

        // 按钮行：刷新 / 申请权限 / 复制全部
        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnRefresh = makeActionButton("刷新", "#334155", "#F8FAFC") {
            loadAllDeviceInfo()
        }
        btnPermission = makeActionButton("申请权限", "#475569", "#F8FAFC") {
            requestNeededPermissionsManual()
        }
        val btnCopyAll = makeActionButton("复制全部", "#0284C7", "#FFFFFF") {
            copyAllAsText()
        }

        buttonRow.addView(btnRefresh, makeRowBtnLp(0, 6))
        buttonRow.addView(btnPermission, makeRowBtnLp(4, 6))
        buttonRow.addView(btnCopyAll, makeRowBtnLp(4, 0))
        headerCard.addView(buttonRow)

        rootLayout.addView(headerCard)

        // 下方滚动列表
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            isFillViewport = true
        }

        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(2), dp(12), dp(20))
        }
        scrollView.addView(listContainer)
        rootLayout.addView(scrollView)

        setContentView(rootLayout)
        updatePermissionButtonState()
    }

    private fun requiredRuntimePermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        return list.toTypedArray()
    }

    private fun missingPermissions(): Array<String> {
        return requiredRuntimePermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
    }

    private fun requestNeededPermissionsOnStart() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            requestPermissions(missing, REQ_PERMISSIONS)
        }
    }

    private fun requestNeededPermissionsManual() {
        val missing = missingPermissions()
        if (missing.isEmpty()) {
            Toast.makeText(this, "所需运行时权限已全部授予", Toast.LENGTH_SHORT).show()
            loadAllDeviceInfo()
        } else {
            requestPermissions(missing, REQ_PERMISSIONS)
        }
    }

    private fun updatePermissionButtonState() {
        val hasPhone = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        btnPermission.text = if (hasPhone) "权限已授" else "申请权限"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            updatePermissionButtonState()
            loadAllDeviceInfo()
        }
    }

    private fun loadAllDeviceInfo() {
        statusLineText.text = "正在读取各项设备编号..."
        executor.execute {
            val rows = collectAllRows()
            latestRows = rows
            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            mainHandler.post {
                renderRows(rows)
                statusLineText.text = "读取完成（$timeStr）· 点击任意条目可复制，点「复制全部」对比两空间"
                updatePermissionButtonState()
            }
        }
    }

    private fun collectAllRows(): List<FieldRow> {
        val rows = mutableListOf<FieldRow>()

        // 1. 核心追踪标识
        rows += FieldRow("核心设备标识", "Android ID (SSAID)", readAndroidId())
        rows += FieldRow("核心设备标识", "OAID (匿名设备标识符)", readOaid())
        rows += FieldRow("核心设备标识", "广告 ID (GAID)", readGaid())
        rows += FieldRow("核心设备标识", "Widevine / MediaDrm ID", readWidevineId())

        // 2. 硬件与网络标识
        val (imei1, imei2) = readDualImei()
        rows += FieldRow("硬件与网络地址", "IMEI (卡槽 1)", imei1)
        rows += FieldRow("硬件与网络地址", "IMEI (卡槽 2)", imei2)
        rows += FieldRow("硬件与网络地址", "设备序列号 (Serial)", readSerialNumber())
        rows += FieldRow("硬件与网络地址", "Wi-Fi MAC 地址", readWifiMac())
        rows += FieldRow("硬件与网络地址", "蓝牙 MAC 地址", readBluetoothMac())

        // 3. 运营商与双卡信息
        val (sim1Info, sim2Info) = readDualSimCarrierInfo()
        rows += FieldRow("运营商与网络环境", "SIM 卡槽 1（运营商 / MCC+MNC）", sim1Info)
        rows += FieldRow("运营商与网络环境", "SIM 卡槽 2（运营商 / MCC+MNC）", sim2Info)
        rows += FieldRow("运营商与网络环境", "当前时区 (TimeZone)", readTimezone())
        rows += FieldRow("运营商与网络环境", "系统语言 (Locale)", readSystemLanguage())

        // 4. 机型与系统构建信息
        rows += FieldRow("系统与 Build 参数", "机型 (Build.MODEL)", safeBuildField { Build.MODEL })
        rows += FieldRow("系统与 Build 参数", "品牌 (Build.BRAND)", safeBuildField { Build.BRAND })
        rows += FieldRow("系统与 Build 参数", "厂商 (Build.MANUFACTURER)", safeBuildField { Build.MANUFACTURER })
        rows += FieldRow("系统与 Build 参数", "设备代号 (Build.DEVICE)", safeBuildField { Build.DEVICE })
        rows += FieldRow("系统与 Build 参数", "系统版本 (Build.VERSION.RELEASE)", safeBuildField { Build.VERSION.RELEASE })
        rows += FieldRow("系统与 Build 参数", "SDK 版本 (Build.VERSION.SDK_INT)", "${Build.VERSION.SDK_INT}")
        rows += FieldRow("系统与 Build 参数", "安全补丁级别", safeBuildField { Build.VERSION.SECURITY_PATCH })
        rows += FieldRow("系统与 Build 参数", "Build ID", safeBuildField { "${Build.ID}（Display: ${Build.DISPLAY}）" })
        rows += FieldRow("系统与 Build 参数", "Build 指纹 (FINGERPRINT)", safeBuildField { Build.FINGERPRINT })

        return rows
    }

    private fun safeBuildField(block: () -> String?): String {
        return try {
            val v = block()
            if (v.isNullOrBlank()) "读不到（系统返回空值）" else v
        } catch (t: Throwable) {
            "读不到（异常: ${t.javaClass.simpleName}: ${t.message}）"
        }
    }

    @SuppressLint("HardwareIds")
    private fun readAndroidId(): String {
        return try {
            val id = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
            if (id.isNullOrBlank()) "读不到（Settings.Secure.ANDROID_ID 返回空）" else id
        } catch (t: Throwable) {
            "读不到（异常: ${t.javaClass.simpleName}: ${t.message}）"
        }
    }

    private fun readWidevineId(): String {
        var drm: MediaDrm? = null
        return try {
            drm = MediaDrm(WIDEVINE_UUID)
            val rawBytes = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (rawBytes.isEmpty()) {
                "读不到（Widevine PROPERTY_DEVICE_UNIQUE_ID 返回空字节）"
            } else {
                val hex = rawBytes.joinToString("") { "%02x".format(it) }
                val b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
                "HEX: $hex\nBase64: $b64"
            }
        } catch (t: Throwable) {
            "读不到（Widevine DRM 不可用: ${t.javaClass.simpleName}: ${t.message}）"
        } finally {
            if (drm != null) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        drm.close()
                    } else {
                        @Suppress("DEPRECATION")
                        drm.release()
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * 通过本地 Binder IPC 读取 GMS 广告 ID（GAID），无需联网也不依赖 play-services SDK。
     */
    private fun readGaid(): String {
        val intent = Intent("com.google.android.gms.ads.identifier.service.START").apply {
            setPackage("com.google.android.gms")
        }
        val binderRef = AtomicReference<IBinder?>(null)
        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binderRef.set(service)
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binderRef.set(null)
            }
        }

        var bound = false
        return try {
            bound = bindService(intent, conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                return "读不到（当前空间未安装或无法绑定 GMS 广告服务 com.google.android.gms）"
            }
            val ok = latch.await(2500, TimeUnit.MILLISECONDS)
            val binder = binderRef.get()
            if (!ok || binder == null) {
                return "读不到（绑定 GMS 广告服务超时，可能当前空间未启用 Google Play 服务）"
            }

            val descriptor = "com.google.android.gms.ads.identifier.internal.IAdvertisingIdService"
            val id = transactString(binder, descriptor, 1)
            val limitTracking = transactBooleanWithBoolArg(binder, descriptor, 2, true)

            when {
                id.isNullOrBlank() -> "读不到（GMS 返回空广告 ID）"
                id == ZERO_UUID -> "$id（读不到有效值：已关闭广告个性化/删除了广告 ID，或未授 AD_ID 权限）"
                else -> "$id（限制广告追踪: ${if (limitTracking) "已开启" else "未开启"}）"
            }
        } catch (t: Throwable) {
            "读不到（GMS Binder 异常: ${t.javaClass.simpleName}: ${t.message}）"
        } finally {
            if (bound) {
                try {
                    unbindService(conn)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * 多路径纯本地读取 OAID（无闭源/付费 SDK）：
     * 1. 三星原生 DeviceIdService Binder IPC（适配 S23 Ultra / One UI）
     * 2. 反射 com.android.id.impl.IdProviderImpl（适配小米/HyperOS 等）
     * 3. 通用 MSA Binder IPC（com.mdid.msa）
     */
    private fun readOaid(): String {
        val attempts = mutableListOf<String>()

        // 路径 1：三星原生 IDeviceIdService
        val samsungResult = trySamsungOaid()
        if (samsungResult.first != null) {
            return "${samsungResult.first}（来源: 三星 DeviceIdService）"
        }
        attempts += "三星服务: ${samsungResult.second}"

        // 路径 2：反射 com.android.id.impl.IdProviderImpl
        val reflectResult = tryReflectIdProviderOaid()
        if (reflectResult.first != null) {
            return "${reflectResult.first}（来源: IdProviderImpl 反射）"
        }
        attempts += "IdProviderImpl: ${reflectResult.second}"

        // 路径 3：MSA 服务
        val msaResult = tryMsaOaid()
        if (msaResult.first != null) {
            return "${msaResult.first}（来源: MSA 服务）"
        }
        attempts += "MSA: ${msaResult.second}"

        return "读不到（OAID 服务不可用；已尝试 -> ${attempts.joinToString(" | ")}）"
    }

    private fun trySamsungOaid(): Pair<String?, String> {
        val intent = Intent().apply {
            setClassName(
                "com.samsung.android.deviceidservice",
                "com.samsung.android.deviceidservice.DeviceIdService"
            )
        }
        val binderRef = AtomicReference<IBinder?>(null)
        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binderRef.set(service)
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binderRef.set(null)
            }
        }

        var bound = false
        return try {
            bound = bindService(intent, conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                return Pair(null, "未安装或无权绑定")
            }
            val ok = latch.await(2000, TimeUnit.MILLISECONDS)
            val binder = binderRef.get()
            if (!ok || binder == null) {
                return Pair(null, "绑定超时")
            }
            val oaid = transactString(
                binder,
                "com.samsung.android.deviceidservice.IDeviceIdService",
                IBinder.FIRST_CALL_TRANSACTION
            )
            if (!oaid.isNullOrBlank()) {
                Pair(oaid, "OK")
            } else {
                Pair(null, "返回空值")
            }
        } catch (t: Throwable) {
            Pair(null, "${t.javaClass.simpleName}: ${t.message}")
        } finally {
            if (bound) {
                try {
                    unbindService(conn)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun tryReflectIdProviderOaid(): Pair<String?, String> {
        return try {
            val clazz = Class.forName("com.android.id.impl.IdProviderImpl")
            val instance = clazz.getDeclaredConstructor().newInstance()
            val method = clazz.getMethod("getOAID", Context::class.java)
            val value = method.invoke(instance, this) as? String
            if (!value.isNullOrBlank()) {
                Pair(value, "OK")
            } else {
                Pair(null, "返回空值")
            }
        } catch (t: Throwable) {
            Pair(null, t.javaClass.simpleName)
        }
    }

    private fun tryMsaOaid(): Pair<String?, String> {
        val intent = Intent("com.bun.msa.action.bindto.service").apply {
            setClassName("com.mdid.msa", "com.mdid.msa.service.MsaIdService")
            putExtra("com.bun.msa.param.pkgname", packageName)
        }
        val binderRef = AtomicReference<IBinder?>(null)
        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                binderRef.set(service)
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                binderRef.set(null)
            }
        }

        var bound = false
        return try {
            bound = bindService(intent, conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                return Pair(null, "服务未安装")
            }
            val ok = latch.await(1500, TimeUnit.MILLISECONDS)
            val binder = binderRef.get()
            if (!ok || binder == null) {
                return Pair(null, "绑定超时")
            }
            val oaid = transactString(binder, "com.bun.lib.MsaIdInterface", 3)
            if (!oaid.isNullOrBlank()) {
                Pair(oaid, "OK")
            } else {
                Pair(null, "返回空值")
            }
        } catch (t: Throwable) {
            Pair(null, t.javaClass.simpleName)
        } finally {
            if (bound) {
                try {
                    unbindService(conn)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun transactString(binder: IBinder, descriptor: String, code: Int): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            binder.transact(code, data, reply, 0)
            reply.readException()
            reply.readString()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transactBooleanWithBoolArg(
        binder: IBinder,
        descriptor: String,
        code: Int,
        arg: Boolean
    ): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            data.writeInt(if (arg) 1 else 0)
            binder.transact(code, data, reply, 0)
            reply.readException()
            reply.readInt() != 0
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readDualImei(): Pair<String, String> {
        val hasPerm = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            val msg = "读不到（未授予 READ_PHONE_STATE 权限；即使授权，Android 10+ 仍禁止普通应用读取）"
            return Pair(msg, msg)
        }
        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return Pair("读不到（TelephonyManager 不可用）", "读不到（TelephonyManager 不可用）")

        fun readSlot(slotIndex: Int): String {
            return try {
                val imei = tm.getImei(slotIndex)
                if (imei.isNullOrBlank()) {
                    "读不到（卡槽 ${slotIndex + 1} 返回空，可能无卡或系统隐藏）"
                } else {
                    imei
                }
            } catch (e: SecurityException) {
                "读不到（Android 10+ 限制：需 READ_PRIVILEGED_PHONE_STATE 特权，普通应用被拒）"
            } catch (t: Throwable) {
                "读不到（异常: ${t.javaClass.simpleName}: ${t.message}）"
            }
        }

        return Pair(readSlot(0), readSlot(1))
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readSerialNumber(): String {
        val hasPerm = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        return try {
            val serial = Build.getSerial()
            if (serial.isNullOrBlank() || serial.equals("unknown", ignoreCase = true)) {
                "读不到（Build.getSerial() 返回 $serial）"
            } else {
                serial
            }
        } catch (e: SecurityException) {
            if (!hasPerm) {
                "读不到（未授予 READ_PHONE_STATE 权限，且 Android 10+ 禁止普通应用读取序列号）"
            } else {
                "读不到（Android 10+ 限制：普通应用无 READ_PRIVILEGED_PHONE_STATE 权限）"
            }
        } catch (t: Throwable) {
            "读不到（异常: ${t.javaClass.simpleName}: ${t.message}）"
        }
    }

    @SuppressLint("HardwareIds")
    private fun readWifiMac(): String {
        val reasons = mutableListOf<String>()

        // 方式 1：NetworkInterface 遍历 wlan0
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (ni in interfaces) {
                    if (ni.name.equals("wlan0", ignoreCase = true)) {
                        val hw = ni.hardwareAddress
                        if (hw != null && hw.isNotEmpty()) {
                            val mac = hw.joinToString(":") { "%02X".format(it) }
                            if (mac != DUMMY_MAC) {
                                return "$mac（来源: NetworkInterface wlan0）"
                            } else {
                                reasons += "wlan0 返回占位值 $DUMMY_MAC"
                            }
                        } else {
                            reasons += "wlan0 hardwareAddress 为空（Android 11+ 系统限制）"
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            reasons += "NetworkInterface 异常: ${t.javaClass.simpleName}"
        }

        // 方式 2：WifiManager.connectionInfo
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val mac = wm?.connectionInfo?.macAddress
            if (!mac.isNullOrBlank()) {
                if (mac.equals(DUMMY_MAC, ignoreCase = true)) {
                    reasons += "WifiManager 返回系统限制占位值 $DUMMY_MAC"
                } else {
                    return "$mac（来源: WifiManager）"
                }
            } else {
                reasons += "WifiManager 返回空"
            }
        } catch (t: Throwable) {
            reasons += "WifiManager 异常: ${t.javaClass.simpleName}"
        }

        return "读不到（${reasons.joinToString("；")}）"
    }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun readBluetoothMac(): String {
        val reasons = mutableListOf<String>()

        // 方式 1：BluetoothAdapter.address
        val needBtPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val hasBtPerm = !needBtPerm ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        if (!hasBtPerm) {
            reasons += "未授予 BLUETOOTH_CONNECT 权限"
        } else {
            try {
                val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = bm?.adapter
                val addr = adapter?.address
                if (!addr.isNullOrBlank()) {
                    if (addr.equals(DUMMY_MAC, ignoreCase = true)) {
                        reasons += "BluetoothAdapter 返回系统限制占位值 $DUMMY_MAC"
                    } else {
                        return "$addr（来源: BluetoothAdapter）"
                    }
                } else {
                    reasons += "BluetoothAdapter 返回空"
                }
            } catch (t: Throwable) {
                reasons += "BluetoothAdapter 异常: ${t.javaClass.simpleName}"
            }
        }

        // 方式 2：Settings.Secure bluetooth_address
        try {
            val secAddr = Settings.Secure.getString(contentResolver, "bluetooth_address")
            if (!secAddr.isNullOrBlank() && !secAddr.equals(DUMMY_MAC, ignoreCase = true)) {
                return "$secAddr（来源: Settings.Secure）"
            } else {
                reasons += "Settings.Secure.bluetooth_address 不可读或为空（Android 8+ 限制）"
            }
        } catch (t: Throwable) {
            reasons += "Settings.Secure 异常: ${t.javaClass.simpleName}"
        }

        return "读不到（${reasons.joinToString("；")}）"
    }

    @SuppressLint("MissingPermission")
    private fun readDualSimCarrierInfo(): Pair<String, String> {
        val hasPerm = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager

        if (hasPerm) {
            try {
                val sm = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                val subs: List<SubscriptionInfo> = sm?.activeSubscriptionInfoList ?: emptyList()
                val bySlot = subs.associateBy { it.simSlotIndex }

                fun formatSlot(slotIdx: Int): String {
                    val info = bySlot[slotIdx]
                        ?: return "读不到（卡槽 ${slotIdx + 1} 无激活 SIM 卡）"
                    val carrier = info.carrierName?.toString()?.ifBlank { info.displayName?.toString() } ?: "未知运营商"
                    val mcc: String
                    val mnc: String
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        mcc = info.mccString ?: "未知"
                        mnc = info.mncString ?: "未知"
                    } else {
                        @Suppress("DEPRECATION")
                        mcc = if (info.mcc > 0) info.mcc.toString() else "未知"
                        @Suppress("DEPRECATION")
                        mnc = if (info.mnc >= 0) info.mnc.toString().padStart(2, '0') else "未知"
                    }
                    val country = info.countryIso?.uppercase(Locale.ROOT)?.ifBlank { "-" } ?: "-"
                    return "$carrier | MCC=$mcc, MNC=$mnc (ISO=$country)"
                }

                return Pair(formatSlot(0), formatSlot(1))
            } catch (t: Throwable) {
                val err = "读不到（SubscriptionManager 异常: ${t.javaClass.simpleName}: ${t.message}）"
                return Pair(err, err)
            }
        }

        // 未授 READ_PHONE_STATE 时的兜底：读取默认卡槽的公开运营商属性
        val fallbackDefault = try {
            val simName = tm?.simOperatorName?.ifBlank { tm.networkOperatorName } ?: ""
            val simOp = tm?.simOperator?.ifBlank { tm.networkOperator } ?: ""
            if (simName.isNotBlank() || simOp.length >= 5) {
                val mcc = if (simOp.length >= 3) simOp.substring(0, 3) else "未知"
                val mnc = if (simOp.length > 3) simOp.substring(3) else "未知"
                "${simName.ifBlank { "未知运营商" }} | MCC=$mcc, MNC=$mnc（未授 READ_PHONE_STATE，仅显示默认卡）"
            } else {
                "读不到（未授予 READ_PHONE_STATE 权限，且默认卡槽无运营商信息）"
            }
        } catch (t: Throwable) {
            "读不到（未授予 READ_PHONE_STATE 权限；兜底异常: ${t.javaClass.simpleName}）"
        }

        val slot2Denied = "读不到（未授予 READ_PHONE_STATE 权限，无法分别读取卡槽 2）"
        return Pair(fallbackDefault, slot2Denied)
    }

    private fun readTimezone(): String {
        return try {
            val tz = TimeZone.getDefault()
            val offsetMillis = tz.getOffset(System.currentTimeMillis())
            val totalMinutes = offsetMillis / 60000
            val sign = if (totalMinutes >= 0) "+" else "-"
            val absMin = kotlin.math.abs(totalMinutes)
            val hours = absMin / 60
            val mins = absMin % 60
            val gmt = String.format(Locale.US, "GMT%s%02d:%02d", sign, hours, mins)
            "${tz.id}（$gmt · ${tz.displayName}）"
        } catch (t: Throwable) {
            "读不到（异常: ${t.javaClass.simpleName}: ${t.message}）"
        }
    }

    private fun readSystemLanguage(): String {
        return try {
            val def = Locale.getDefault()
            val listStr = LocaleList.getDefault().toLanguageTags()
            "${def.toLanguageTag()}（${def.displayName}）\n语言列表: $listStr"
        } catch (t: Throwable) {
            "读不到（异常: ${t.javaClass.simpleName}: ${t.message}）"
        }
    }

    private fun renderRows(rows: List<FieldRow>) {
        listContainer.removeAllViews()
        var currentGroup = ""

        for (row in rows) {
            if (row.group != currentGroup) {
                currentGroup = row.group
                val groupHeader = TextView(this).apply {
                    text = currentGroup
                    setTextColor(Color.parseColor("#38BDF8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(4), dp(12), dp(4), dp(6))
                }
                listContainer.addView(groupHeader)
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = makeRoundedBg(
                    fillColor = Color.parseColor("#1E293B"),
                    strokeColor = Color.parseColor("#334155"),
                    radiusDp = 10f,
                    strokeWidthDp = 1f
                )
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    copySingleItem(row.name, row.value)
                }
            }

            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val nameTv = TextView(this).apply {
                text = row.name
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }

            val copyTag = TextView(this).apply {
                text = "点击复制"
                setTextColor(Color.parseColor("#7DD3FC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = makeRoundedBg(
                    fillColor = Color.parseColor("#0C4A6E"),
                    strokeColor = Color.TRANSPARENT,
                    radiusDp = 6f,
                    strokeWidthDp = 0f
                )
                setPadding(dp(8), dp(2), dp(8), dp(2))
                setOnClickListener {
                    copySingleItem(row.name, row.value)
                }
            }

            titleRow.addView(nameTv)
            titleRow.addView(copyTag)
            card.addView(titleRow)

            val isUnavailable = row.value.startsWith("读不到")
            val valTv = TextView(this).apply {
                text = row.value
                setTextColor(
                    if (isUnavailable) Color.parseColor("#FBBF24") else Color.parseColor("#F8FAFC")
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setPadding(0, dp(6), 0, 0)
                setTextIsSelectable(true)
                setOnClickListener {
                    copySingleItem(row.name, row.value)
                }
            }
            card.addView(valTv)

            listContainer.addView(card)
        }
    }

    private fun copySingleItem(label: String, value: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, value))
            Toast.makeText(this, "已复制「$label」", Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(this, "复制失败: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyAllAsText() {
        val rows = latestRows
        if (rows.isEmpty()) {
            Toast.makeText(this, "数据尚未加载完成", Toast.LENGTH_SHORT).show()
            return
        }
        val uid = Process.myUid()
        val userId = uid / 100000
        val spaceName = if (userId == 0) "主空间" else "安全文件夹/工作空间"
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())

        val sb = StringBuilder()
        sb.append("========== 设备编号对比报告 ==========\n")
        sb.append("导出时间: ").append(now).append('\n')
        sb.append("当前空间: ").append(spaceName).append(" (User ID=").append(userId).append(")\n")
        sb.append("应用包名: ").append(packageName).append('\n')
        sb.append("应用 UID: ").append(uid).append('\n')
        sb.append("------------------------------------\n")
        for (row in rows) {
            sb.append("[").append(row.name).append("] ").append(row.value).append('\n')
        }
        sb.append("====================================")

        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("设备编号全部报告", sb.toString()))
            Toast.makeText(this, "已复制全部 ${rows.size} 项设备编号", Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(this, "复制全部失败: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun makeActionButton(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(textHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            background = makeRoundedBg(
                fillColor = Color.parseColor(bgHex),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 8f,
                strokeWidthDp = 0f
            )
            setOnClickListener { onClick() }
        }
    }

    private fun makeRowBtnLp(marginStartDp: Int, marginEndDp: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            marginStart = dp(marginStartDp)
            marginEnd = dp(marginEndDp)
        }
    }

    private fun makeRoundedBg(
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float,
        strokeWidthDp: Float
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radiusDp * resources.displayMetrics.density
            if (strokeWidthDp > 0f && strokeColor != Color.TRANSPARENT) {
                setStroke(
                    (strokeWidthDp * resources.displayMetrics.density).toInt().coerceAtLeast(1),
                    strokeColor
                )
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
