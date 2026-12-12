package org.fossify.messages.compatibility.model

enum class DeviceBrand {
    HUAWEI,
    HONOR,
    XIAOMI,
    REDMI,
    POCO,
    OPPO,
    ONEPLUS,
    REALME,
    VIVO,
    IQOO,
    SAMSUNG,
    PIXEL,
    AOSP,
    OTHER,
    MEIZU
}

enum class DeviceCapability {
    REQUIRES_AUTORUN_GUIDE,
    REQUIRES_BATTERY_WHITELIST,
    REQUIRES_HONOR_IMS_GUARD,
    SUPPORTS_DIRECT_SIM_ROUTING,
    REQUIRES_POST_NOTIFICATIONS
}

data class DeviceProfile(
    val brand: DeviceBrand,
    val manufacturer: String,
    val model: String,
    val apiLevel: Int,
    val romName: String,
    val romVersion: String,
    val capabilities: Set<DeviceCapability>
) {
    fun hasCapability(capability: DeviceCapability): Boolean = capabilities.contains(capability)
}

/** Diagnostics only: do not infer a ROM version or permission from the vendor. */
internal fun identifyDeviceBrand(manufacturerName: String, brandName: String, model: String): DeviceBrand {
    val manufacturer = manufacturerName.lowercase()
    val brandStr = brandName.lowercase()
    return when {
        manufacturer.contains("huawei") || brandStr.contains("huawei") -> DeviceBrand.HUAWEI
        manufacturer.contains("honor") || brandStr.contains("honor") || model.equals("MAG-AN00", ignoreCase = true) -> DeviceBrand.HONOR
        manufacturer.contains("xiaomi") || brandStr.contains("xiaomi") -> DeviceBrand.XIAOMI
        brandStr.contains("redmi") -> DeviceBrand.REDMI
        brandStr.contains("poco") -> DeviceBrand.POCO
        manufacturer.contains("oppo") || brandStr.contains("oppo") -> DeviceBrand.OPPO
        manufacturer.contains("oneplus") || brandStr.contains("oneplus") -> DeviceBrand.ONEPLUS
        manufacturer.contains("realme") || brandStr.contains("realme") -> DeviceBrand.REALME
        brandStr.contains("iqoo") || model.lowercase().contains("iqoo") -> DeviceBrand.IQOO
        manufacturer.contains("vivo") || brandStr.contains("vivo") -> DeviceBrand.VIVO
        manufacturer.contains("meizu") || brandStr.contains("meizu") -> DeviceBrand.MEIZU
        manufacturer.contains("samsung") || brandStr.contains("samsung") -> DeviceBrand.SAMSUNG
        manufacturer.contains("google") || brandStr.contains("google") || brandStr.contains("pixel") -> DeviceBrand.PIXEL
        else -> DeviceBrand.AOSP
    }
}

internal fun DeviceBrand.romFamily(): String = when (this) {
    DeviceBrand.XIAOMI, DeviceBrand.REDMI, DeviceBrand.POCO -> "HyperOS/MIUI"
    DeviceBrand.HUAWEI -> "HarmonyOS/EMUI"
    DeviceBrand.HONOR -> "MagicOS"
    DeviceBrand.OPPO, DeviceBrand.ONEPLUS, DeviceBrand.REALME -> "ColorOS"
    DeviceBrand.VIVO, DeviceBrand.IQOO -> "OriginOS/FuntouchOS"
    DeviceBrand.MEIZU -> "Flyme"
    DeviceBrand.SAMSUNG -> "OneUI"
    DeviceBrand.PIXEL, DeviceBrand.AOSP -> "AOSP"
    else -> "Android"
}
