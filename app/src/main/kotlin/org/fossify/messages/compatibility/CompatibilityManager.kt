package org.fossify.messages.compatibility

import android.os.Build
import org.fossify.messages.compatibility.model.DeviceBrand
import org.fossify.messages.compatibility.model.DeviceCapability
import org.fossify.messages.compatibility.model.DeviceProfile
import org.fossify.messages.compatibility.model.identifyDeviceBrand
import org.fossify.messages.compatibility.model.romFamily

/**
 * 统一 OEM 兼容层门面
 *
 * 职责：
 * 1. 唯一设备画像与能力探测出口；
 * 2. 严禁业务层直接访问 Build.MANUFACTURER / Build.BRAND；
 * 3. 驱动后台保活、权限引导与短信 Provider 兼容。
 */
object CompatibilityManager {

    val deviceProfile: DeviceProfile by lazy {
        detectDeviceProfile()
    }

    val backgroundCompat: BackgroundExecutionCompat by lazy {
        BackgroundExecutionCompat(deviceProfile)
    }

    val smsProviderCompat: SmsProviderCompat by lazy {
        SmsProviderCompat(deviceProfile)
    }

    fun buildCustomProfile(
        brand: DeviceBrand,
        manufacturer: String = Build.MANUFACTURER,
        model: String = Build.MODEL,
        apiLevel: Int = Build.VERSION.SDK_INT,
        romName: String = "",
        romVersion: String = ""
    ): DeviceProfile {
        val capabilities = detectCapabilities(brand, manufacturer, model, apiLevel)
        return DeviceProfile(
            brand = brand,
            manufacturer = manufacturer,
            model = model,
            apiLevel = apiLevel,
            romName = romName,
            romVersion = romVersion,
            capabilities = capabilities
        )
    }

    private fun detectDeviceProfile(): DeviceProfile {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val brandStr = Build.BRAND
        val model = Build.MODEL

        val brand = identifyDeviceBrand(manufacturer, brandStr, model)
        val capabilities = detectCapabilities(brand, manufacturer, model, Build.VERSION.SDK_INT)
        return DeviceProfile(
            brand = brand,
            manufacturer = Build.MANUFACTURER,
            model = model,
            apiLevel = Build.VERSION.SDK_INT,
            romName = brand.romFamily(),
            romVersion = "", // Android release is not a vendor ROM version
            capabilities = capabilities
        )
    }

    private fun detectCapabilities(
        brand: DeviceBrand,
        manufacturer: String,
        model: String,
        apiLevel: Int
    ): Set<DeviceCapability> {
        val caps = mutableSetOf<DeviceCapability>()

        // 1. 自启动引导需求
        if (brand in setOf(
                DeviceBrand.HUAWEI,
                DeviceBrand.HONOR,
                DeviceBrand.XIAOMI,
                DeviceBrand.REDMI,
                DeviceBrand.POCO,
                DeviceBrand.OPPO,
                DeviceBrand.ONEPLUS,
                DeviceBrand.REALME,
                DeviceBrand.VIVO,
                DeviceBrand.IQOO
            )
        ) {
            caps.add(DeviceCapability.REQUIRES_AUTORUN_GUIDE)
        }

        // 2. 电池优化忽略需求
        caps.add(DeviceCapability.REQUIRES_BATTERY_WHITELIST)

        // 3. 荣耀特定机型 IMS 崩溃保护
        if (brand == DeviceBrand.HONOR || model.equals("MAG-AN00", ignoreCase = true) || manufacturer.contains("honor")) {
            caps.add(DeviceCapability.REQUIRES_HONOR_IMS_GUARD)
        }

        // 4. Android 13+ 运行时通知权限
        if (apiLevel >= 33) {
            caps.add(DeviceCapability.REQUIRES_POST_NOTIFICATIONS)
        }

        // 5. 双卡直发路由能力
        caps.add(DeviceCapability.SUPPORTS_DIRECT_SIM_ROUTING)

        return caps
    }
}
