package org.fossify.messages.helpers

import android.content.Context
import org.fossify.messages.extensions.config
import org.json.JSONArray
import org.json.JSONObject

internal object BackupUiSettings {
    fun export(context: Context): JSONObject {
        val config = context.config
        return JSONObject()
            .put("useGatewayDeveloperUi", config.useGatewayDeveloperUi)
            .put("showVerificationCodePopup", config.showVerificationCodePopup)
            .put("blockUnknownNumbers", config.blockUnknownNumbers)
            .put("hideFromRecentTasks", config.hideFromRecentTasks)
            .put("showHomeBottomNavigation", config.showHomeBottomNavigation)
            .put("enableLiveIsland", config.enableLiveIsland)
            .put("showCharacterCounter", config.showCharacterCounter)
            .put("useSimpleCharacters", config.useSimpleCharacters)
            .put("sendOnEnter", config.sendOnEnter)
            .put("enableDeliveryReports", config.enableDeliveryReports)
            .put("sendLongMessageMMS", config.sendLongMessageMMS)
            .put("sendGroupMessageMMS", config.sendGroupMessageMMS)
            .put("showListAvatars", config.showListAvatars)
            .put("showLetterAvatars", config.showLetterAvatars)
            .put("useRecycleBin", config.useRecycleBin)
            .put("enableLowBatteryReminder", config.enableLowBatteryReminder)
            .put("enablePowerDisconnectReminder", config.enablePowerDisconnectReminder)
            .put("enableSimHealthAlert", config.enableSimHealthAlert)
            .put("autoCleanExpiredOtpDays", config.autoCleanExpiredOtpDays)
            .put("shadowOperationTrackingEnabled", config.shadowOperationTrackingEnabled)
            .put("smsSendOperationShadowEnabled", config.smsSendOperationShadowEnabled)
            .put("homeListDensity", config.homeListDensity)
            .put("lockScreenVisibilitySetting", config.lockScreenVisibilitySetting)
            .put("bulkSendDelaySeconds", config.bulkSendDelaySeconds)
            .put("lowBatteryThreshold", config.lowBatteryThreshold)
            .put("lowBatteryDeviceName", config.lowBatteryDeviceName)
            .put("mmsFileSizeLimit", config.mmsFileSizeLimit)
            .put("blockedKeywords", JSONArray(config.blockedKeywords.toList()))
            .put("whitelistedNumbers", JSONArray(config.whitelistedNumbers.toList()))
            .put("blacklistedNumbers", JSONArray(config.blacklistedNumbers.toList()))
            .put("lowBatteryChannels", JSONArray(config.lowBatteryChannels.toList()))
            .apply { if (config.hasLowBatteryInstanceSelection) put("lowBatteryChannelInstanceIds", JSONArray(config.lowBatteryChannelInstanceIds.toList())) }
    }
    fun validate(json: JSONObject) {
        if (json.has("useGatewayDeveloperUi")) require(json.get("useGatewayDeveloperUi") is Boolean)
        if (json.has("showVerificationCodePopup")) require(json.get("showVerificationCodePopup") is Boolean)
        if (json.has("blockUnknownNumbers")) require(json.get("blockUnknownNumbers") is Boolean)
        if (json.has("hideFromRecentTasks")) require(json.get("hideFromRecentTasks") is Boolean)
        if (json.has("showHomeBottomNavigation")) require(json.get("showHomeBottomNavigation") is Boolean)
        if (json.has("enableLiveIsland")) require(json.get("enableLiveIsland") is Boolean)
        if (json.has("showCharacterCounter")) require(json.get("showCharacterCounter") is Boolean)
        if (json.has("useSimpleCharacters")) require(json.get("useSimpleCharacters") is Boolean)
        if (json.has("sendOnEnter")) require(json.get("sendOnEnter") is Boolean)
        if (json.has("enableDeliveryReports")) require(json.get("enableDeliveryReports") is Boolean)
        if (json.has("sendLongMessageMMS")) require(json.get("sendLongMessageMMS") is Boolean)
        if (json.has("sendGroupMessageMMS")) require(json.get("sendGroupMessageMMS") is Boolean)
        if (json.has("showListAvatars")) require(json.get("showListAvatars") is Boolean)
        if (json.has("showLetterAvatars")) require(json.get("showLetterAvatars") is Boolean)
        if (json.has("useRecycleBin")) require(json.get("useRecycleBin") is Boolean)
        if (json.has("enableLowBatteryReminder")) require(json.get("enableLowBatteryReminder") is Boolean)
        if (json.has("enablePowerDisconnectReminder")) require(json.get("enablePowerDisconnectReminder") is Boolean)
        if (json.has("enableSimHealthAlert")) require(json.get("enableSimHealthAlert") is Boolean)
        if (json.has("autoCleanExpiredOtpDays")) {
            require(json.get("autoCleanExpiredOtpDays") is Int)
            require(json.getInt("autoCleanExpiredOtpDays") in 0..90)
        }
        if (json.has("shadowOperationTrackingEnabled")) require(json.get("shadowOperationTrackingEnabled") is Boolean)
        if (json.has("smsSendOperationShadowEnabled")) require(json.get("smsSendOperationShadowEnabled") is Boolean)
        if (json.has("homeListDensity")) require(json.get("homeListDensity") is Int)
        if (json.has("lockScreenVisibilitySetting")) {
            require(json.get("lockScreenVisibilitySetting") is Int)
            require(json.getInt("lockScreenVisibilitySetting") in 0..2)
        }
        if (json.has("bulkSendDelaySeconds")) {
            require(json.get("bulkSendDelaySeconds") is Int)
            require(json.getInt("bulkSendDelaySeconds") in 0..60)
        }
        if (json.has("lowBatteryThreshold")) require(json.get("lowBatteryThreshold") is Int)
        if (json.has("lowBatteryDeviceName")) require(json.get("lowBatteryDeviceName") is String)
        if (json.has("mmsFileSizeLimit")) {
            val limit = json.get("mmsFileSizeLimit")
            require((limit is Int || limit is Long) && limit.toLong() >= 0L)
        }
        if (json.has("homeListDensity")) require(json.getInt("homeListDensity") in listOf(4, 6, 8, 10))
        if (json.has("lowBatteryThreshold")) require(json.getInt("lowBatteryThreshold") in 5..50)
        if (json.has("blockedKeywords")) json.getJSONArray("blockedKeywords").let { a -> for (i in 0 until a.length()) require(a.get(i) is String) }
        if (json.has("whitelistedNumbers")) json.getJSONArray("whitelistedNumbers").let { a -> for (i in 0 until a.length()) require(a.get(i) is String) }
        if (json.has("blacklistedNumbers")) json.getJSONArray("blacklistedNumbers").let { a -> for (i in 0 until a.length()) require(a.get(i) is String) }
        if (json.has("lowBatteryChannels")) json.getJSONArray("lowBatteryChannels").let { a -> for (i in 0 until a.length()) require(a.get(i) is String) }
        if (json.has("lowBatteryChannelInstanceIds")) json.getJSONArray("lowBatteryChannelInstanceIds").let { a -> for (i in 0 until a.length()) require(a.get(i) is String) }
    }
    fun restore(context: Context, json: JSONObject) {
        validate(json)
        val config = context.config
        if (json.has("useGatewayDeveloperUi")) config.useGatewayDeveloperUi = json.getBoolean("useGatewayDeveloperUi")
        if (json.has("showVerificationCodePopup")) config.showVerificationCodePopup = json.getBoolean("showVerificationCodePopup")
        if (json.has("blockUnknownNumbers")) config.blockUnknownNumbers = json.getBoolean("blockUnknownNumbers")
        if (json.has("hideFromRecentTasks")) RecentTasksVisibility.setHidden(context, json.getBoolean("hideFromRecentTasks"))
        if (json.has("showHomeBottomNavigation")) config.showHomeBottomNavigation = json.getBoolean("showHomeBottomNavigation")
        if (json.has("enableLiveIsland")) config.enableLiveIsland = json.getBoolean("enableLiveIsland")
        if (json.has("showCharacterCounter")) config.showCharacterCounter = json.getBoolean("showCharacterCounter")
        if (json.has("useSimpleCharacters")) config.useSimpleCharacters = json.getBoolean("useSimpleCharacters")
        if (json.has("sendOnEnter")) config.sendOnEnter = json.getBoolean("sendOnEnter")
        if (json.has("enableDeliveryReports")) config.enableDeliveryReports = json.getBoolean("enableDeliveryReports")
        if (json.has("sendLongMessageMMS")) config.sendLongMessageMMS = json.getBoolean("sendLongMessageMMS")
        if (json.has("sendGroupMessageMMS")) config.sendGroupMessageMMS = json.getBoolean("sendGroupMessageMMS")
        if (json.has("showListAvatars")) config.showListAvatars = json.getBoolean("showListAvatars")
        if (json.has("showLetterAvatars")) config.showLetterAvatars = json.getBoolean("showLetterAvatars")
        if (json.has("useRecycleBin")) config.useRecycleBin = json.getBoolean("useRecycleBin")
        if (json.has("enableLowBatteryReminder")) config.enableLowBatteryReminder = json.getBoolean("enableLowBatteryReminder")
        if (json.has("enablePowerDisconnectReminder")) config.enablePowerDisconnectReminder = json.getBoolean("enablePowerDisconnectReminder")
        if (json.has("enableSimHealthAlert")) config.enableSimHealthAlert = json.getBoolean("enableSimHealthAlert")
        if (json.has("autoCleanExpiredOtpDays")) config.autoCleanExpiredOtpDays = json.getInt("autoCleanExpiredOtpDays").coerceIn(0, 90)
        if (json.has("shadowOperationTrackingEnabled")) config.shadowOperationTrackingEnabled = json.getBoolean("shadowOperationTrackingEnabled")
        if (json.has("smsSendOperationShadowEnabled")) config.smsSendOperationShadowEnabled = json.getBoolean("smsSendOperationShadowEnabled")
        if (json.has("homeListDensity")) config.homeListDensity = json.getInt("homeListDensity")
        if (json.has("lockScreenVisibilitySetting")) config.lockScreenVisibilitySetting = json.getInt("lockScreenVisibilitySetting")
        if (json.has("bulkSendDelaySeconds")) config.bulkSendDelaySeconds = json.getInt("bulkSendDelaySeconds")
        if (json.has("lowBatteryThreshold")) config.lowBatteryThreshold = json.getInt("lowBatteryThreshold")
        if (json.has("lowBatteryDeviceName")) config.lowBatteryDeviceName = json.getString("lowBatteryDeviceName")
        if (json.has("mmsFileSizeLimit")) config.mmsFileSizeLimit = json.getLong("mmsFileSizeLimit")
        if (json.has("blockedKeywords")) config.blockedKeywords = json.getJSONArray("blockedKeywords").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        if (json.has("whitelistedNumbers")) config.whitelistedNumbers = json.getJSONArray("whitelistedNumbers").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        if (json.has("blacklistedNumbers")) config.blacklistedNumbers = json.getJSONArray("blacklistedNumbers").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        if (json.has("lowBatteryChannels")) config.lowBatteryChannels = json.getJSONArray("lowBatteryChannels").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        if (json.has("lowBatteryChannelInstanceIds")) {
            config.lowBatteryChannelInstanceIds = json.getJSONArray("lowBatteryChannelInstanceIds").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        } else if (json.has("lowBatteryChannels")) {
            config.clearLowBatteryInstanceSelection()
        }
    }
}
