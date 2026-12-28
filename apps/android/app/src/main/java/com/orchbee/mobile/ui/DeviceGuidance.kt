package com.orchbee.mobile.ui

object DeviceGuidance {
    fun backgroundHint(brand: String) = when (brand.trim().lowercase()) {
        "oppo", "oneplus", "realme" -> "在应用耗电管理中允许后台运行，并按需开启自启动。"
        "xiaomi", "redmi", "poco" -> "允许后台自启动，并将应用省电策略设为无限制。"
        "vivo", "iqoo" -> "允许自启动和后台高耗电。"
        "huawei", "honor" -> "在应用启动管理中选择手动管理，允许自启动和后台活动。"
        "samsung" -> "在后台使用限制中将应用加入从不休眠列表。"
        else -> "需要持续监看时，请在应用电池设置中允许后台运行。"
    }
}
