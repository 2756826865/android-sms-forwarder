package org.fossify.messages.forwarding
import android.content.Context
class MultiForwardConfig(context:Context) {
 var lastCapturedWeComChatId=""
 fun appendTelegramRemoteLog(s:String) {}
 fun appendDingTalkRemoteLog(s:String) {}
 fun appendFeishuRemoteLog(s:String) {}
 fun appendWeComRemoteLog(s:String) {}
 fun appendWebSocketRemoteLog(s:String) {}
 fun appendEmailRemoteLog(s:String) {}
}

class MqttRemoteClient(context:Context,sourceInstanceId:String,brokerUrl:String,commandTopic:String,
    replyTopic:String,username:String,password:String,qos:Int,isOffline: () -> Boolean = { false }) {
    fun start() {}
    fun stop() {}
    fun onNetworkChanged() {}
    fun sendReply(body:String) = false
}
