package org.fossify.messages.helpers

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Typed preference encoding shared by portable feature settings and local rollback journals. */
internal object BackupPreferences {
    fun encode(values: Map<String, *>): JSONObject = JSONObject().apply {
        values.forEach { (key, value) ->
            val type = when (value) {
                is String -> "string"; is Boolean -> "boolean"; is Int -> "int"
                is Long -> "long"; is Float -> "float"; is Set<*> -> "set"
                else -> error("Unsupported preference type")
            }
            put(key, JSONObject().put("type", type).put("value", if (value is Set<*>) JSONArray(value.toList()) else value))
        }
    }
    fun decode(json: JSONObject): Map<String, Any> = json.keys().asSequence().associateWith { key ->
        val entry = json.getJSONObject(key)
        val value = entry.get("value")
        when (entry.getString("type")) {
            "string" -> { require(value is String); value }
            "boolean" -> { require(value is Boolean); value }
            "int" -> { require(value is Number && value.toDouble() == value.toInt().toDouble()); value.toInt() }
            "long" -> { require(value is Number && value.toDouble() == value.toLong().toDouble()); value.toLong() }
            "float" -> { require(value is Number && value.toFloat().isFinite()); value.toFloat() }
            "set" -> { val array = entry.getJSONArray("value"); (0 until array.length()).map { require(array.get(it) is String); array.getString(it) }.toSet() }
            else -> error("Unsupported preference type")
        }
    }
    fun write(prefs: SharedPreferences, values: Map<String, Any>, replace: Boolean = false) {
        val editor = prefs.edit()
        if (replace) editor.clear()
        values.forEach { (key, value) -> when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> { require(value.all { it is String }); editor.putStringSet(key, value.map { it as String }.toSet()) }
            else -> error("Unsupported preference type")
        } }
        check(editor.commit()) { "Configuration write failed" }
    }
    // Export only explicitly chosen non-credential settings; never copy arbitrary preferences across devices.
    val portableKeys: Map<String, Set<String>> = mapOf(
        "forwarding_fallback" to emptySet(), // instance IDs are dynamic; all string values allowed below
        "multi_channel_forwarding" to setOf("sim_one_label", "sim_two_label", "sim_one_number", "sim_two_number", "forwarding_delay_seconds", "keep_alive_service_enabled", "root_enhancement_enabled", "enable_privacy_mask", "mask_verification_code", "mark_as_read_after_forward", "sms_direct_only_on_no_network", "sms_direct_sim_mode", "sms_direct_rate_limit_enabled", "sms_direct_minute_limit", "sms_direct_hour_limit", "sms_direct_network_failover_enabled", "sms_direct_failover_otp_only", "sms_direct_failover_daily_limit", "burst_protection_enabled", "burst_threshold_count", "rich_bot_card_enabled", "forward_mms_summary", "local_http_api_enabled", "local_http_api_port", "dingtalk_enabled", "feishu_enabled", "email_enabled", "sms_direct_enabled", "bark_enabled", "bark_level", "bark_group", "bark_auto_copy_code", "gotify_enabled", "pushplus_enabled", "wechat_test_enabled", "qq_enabled", "wecom_enabled", "wecom_bot_enabled", "feishu_app_enabled", "websocket_enabled", "telegram_enabled", "discord_enabled", "tencent_cloud_enabled", "custom_webhook_enabled", "channel_group_enabled", "bark_allow_http", "gotify_allow_http", "instance_managed_legacy_types_v1"),
        "autofill_config" to setOf("enabled", "auto_submit", "copy_to_clipboard", "enable_floating_pill", "excluded_packages"),
        "heartbeat_config" to setOf("heartbeat_enabled", "heartbeat_interval_hours", "heartbeat_custom_template", "heartbeat_channel_instance_ids"),
        "call_forward_config" to setOf("call_forward_enabled", "call_forward_notify_on_ringing", "call_forward_missed_only", "call_forward_answered", "call_forward_custom_template", "call_forward_channel_instance_ids"),
        "notification_forward_config" to setOf("notification_forward_enabled", "notification_forward_ignore_ongoing", "notification_forward_skip_system_sms_when_default", "notification_forward_migrated_sys_sms_v1", "notification_forward_channel_instance_ids", "notification_forward_target_packages", "notification_forward_custom_template", "notification_forward_app_routes_json"),
        "gateway_appearance" to setOf("mode", "dynamic", "accent", "amoled", "blur", "key_color", "palette", "spec2025", "floating", "material", "dashboard_layout", "card_order", "coui", "show_badge", "wallpaper_opacity", "font", "aesthetic_v2_migrated"),
        "thread_layout" to setOf("composer_offset_dp"),
        "remote_control_receipt" to setOf("enabled", "include_delivered", "channels")
    )
    val replaceableStores: Set<String> = setOf(
        "forwarding_fallback",
        "call_forward_config",
        "heartbeat_config",
        "notification_forward_config",
        "remote_control_receipt",
        "gateway_appearance",
        "autofill_config",
        "thread_layout"
    )
    fun export(context: Context): JSONObject = JSONObject().apply {
        portableKeys.forEach { (name, keys) ->
            val values = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                .filter { (key, value) -> if (name == "forwarding_fallback") value is String else key in keys }
            put(name, encode(values))
        }
    }
    fun parse(json: JSONObject): Map<String, Map<String, Any>> = json.keys().asSequence().associateWith { name ->
        require(name in portableKeys)
        decode(json.getJSONObject(name)).also { values ->
            require(values.keys.all { name == "forwarding_fallback" || it in portableKeys.getValue(name) })
            values.forEach { (key, value) ->
                when {
                    name == "gateway_appearance" -> when (key) {
                        "mode", "accent", "key_color" -> require(value is Int)
                        "card_order" -> require(value is String && value.split(',').sorted() == listOf("HEALTH", "HISTORY", "METRICS"))
                        "wallpaper_opacity" -> require(value is Int && value in 5..60)
                        "font" -> require(value in setOf("system", "serif", "mono", "custom"))
                        "dashboard_layout" -> require(value in setOf("AUTO", "GRID", "COMPACT"))
                        "palette" -> require(value is String && value.length <= 64)
                        else -> require(value is Boolean)
                    }
                    name == "forwarding_fallback" || key.startsWith("sim_") || key.endsWith("template") || key in setOf("bark_level", "bark_group", "channels", "notification_forward_app_routes_json") -> require(value is String)
                    key.endsWith("instance_ids") || key.endsWith("packages") || key == "instance_managed_legacy_types_v1" -> require(value is Set<*>)
                    key in setOf("forwarding_delay_seconds", "composer_offset_dp", "heartbeat_interval_hours", "sms_direct_sim_mode", "sms_direct_minute_limit", "sms_direct_hour_limit", "sms_direct_failover_daily_limit", "burst_threshold_count", "local_http_api_port") -> require(value is Int)
                    else -> require(value is Boolean)
                }
                if (name == "gateway_appearance" && key == "mode") require((value as Int) in 0..2)
                if (name == "gateway_appearance" && key == "accent") require((value as Int) in 0..3)
                if (key == "forwarding_delay_seconds") require((value as Int) in 0..60)
                if (key == "composer_offset_dp") require((value as Int) in 0..160)
                if (key == "heartbeat_interval_hours") require((value as Int) in 1..24)
                if (key == "sms_direct_sim_mode") require((value as Int) in 0..2)
                if (key == "sms_direct_minute_limit") require((value as Int) in 1..200)
                if (key == "sms_direct_hour_limit") require((value as Int) in 1..1000)
                if (key == "sms_direct_failover_daily_limit") require((value as Int) in 1..50)
                if (key == "burst_threshold_count") require((value as Int) in 5..50)
                if (key == "local_http_api_port") require((value as Int) in 1024..65535)
            }
        }
    }
}
