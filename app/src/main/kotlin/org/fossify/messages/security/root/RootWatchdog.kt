package org.fossify.messages.security.root

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** Detached root shell watchdog. Does not change ROM settings or clear a force-stopped package. */
object RootWatchdog {
    suspend fun start(context: Context): Boolean = withContext(Dispatchers.IO) {
        val pkg = context.packageName
        require(Regex("[A-Za-z0-9_.]+").matches(pkg))
        val directory = File(context.filesDir, "root-watchdog").apply { mkdirs() }
        val script = File(directory, "watch.sh")
        val enabled = File(directory, "enabled")
        val lock = File(directory, "lock")
        val heartbeat = File(directory, "heartbeat")
        val user = android.os.Process.myUid() / 100000
        val service = "$pkg/org.fossify.messages.services.SmsKeepAliveService"
        val tmpScript = File(directory, "watch.sh.tmp")
        tmpScript.writeText("""
            #!/system/bin/sh
            mkdir '${lock.absolutePath}' 2>/dev/null || exit 0
            trap "rmdir '${lock.absolutePath}' 2>/dev/null" EXIT
            while [ -f '${enabled.absolutePath}' ]; do
                date +%s > '${heartbeat.absolutePath}'
                state=${'$'}(dumpsys package '$pkg' | grep 'User $user:' | head -n 1)
                case "${'$'}state" in
                    *stopped=true*) rm -f '${enabled.absolutePath}'; break ;;
                    *stopped=false*)
                        if ! pidof '$pkg' >/dev/null 2>&1 || ! dumpsys activity services '$service' 2>/dev/null | grep -F 'ServiceRecord' >/dev/null 2>&1; then
                            am start-foreground-service --user $user -n '$service' >/dev/null 2>&1
                        fi ;;
                esac
                sleep 60
            done
        """.trimIndent())
        if (!tmpScript.renameTo(script)) {
            script.writeText(tmpScript.readText())
            tmpScript.delete()
        }
        enabled.writeText("enabled")
        // Root shell lives outside the app process; all output is discarded, no SMS data is logged.
        // Stale lock is removed only when the previous PID is no longer alive.
        val pidFile = File(directory, "pid")
        val command = "if [ -f '${pidFile.absolutePath}' ] && kill -0 \$(cat '${pidFile.absolutePath}') 2>/dev/null && tr '\\000' ' ' < /proc/\$(cat '${pidFile.absolutePath}')/cmdline | grep -F '${script.absolutePath}' >/dev/null; then exit 0; fi; " +
            "rm -rf '${lock.absolutePath}'; nohup sh '${script.absolutePath}' </dev/null >/dev/null 2>&1 & echo \$! > '${pidFile.absolutePath}'"
        try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val finished = process.waitFor(8, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            finished && process.exitValue() == 0
        } catch (_: Exception) { false }
    }

    fun observedStatus(context: Context): String {
        val directory = File(context.filesDir, "root-watchdog")
        if (!File(directory, "enabled").exists()) return "未启用或已停止"
        val lastBeat = runCatching { File(directory, "heartbeat").readText().trim().toLong() }.getOrNull()
            ?: return "已请求启动，尚无心跳"
        val age = System.currentTimeMillis() / 1000 - lastBeat
        return if (age in 0..90) "最近90秒有守护心跳" else "心跳过期或设备时间变化，存活未确认"
    }

    fun stop(context: Context) {
        val directory = File(context.filesDir, "root-watchdog")
        File(directory, "enabled").delete()
        File(directory, "heartbeat").delete()
        val pidFile = File(directory, "pid")
        val lock = File(directory, "lock")
        val script = File(directory, "watch.sh")
        val existingPid = runCatching { pidFile.readText().trim().toLongOrNull() }.getOrNull()
        if (existingPid == null || existingPid <= 1L) {
            pidFile.delete()
            lock.delete()
            return
        }
        val killCommand = "if tr '\\000' ' ' < /proc/$existingPid/cmdline 2>/dev/null | grep -F '${script.absolutePath}' >/dev/null 2>&1; then " +
            "kill $existingPid 2>/dev/null; " +
            "fi; rm -f '${pidFile.absolutePath}'; rmdir '${lock.absolutePath}' 2>/dev/null"
        Thread({
            try {
                val proc = ProcessBuilder("su", "-c", killCommand).redirectErrorStream(true).start()
                if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                }
            } catch (_: Exception) {
            } finally {
                pidFile.delete()
                lock.delete()
            }
        }, "root-watchdog-stop").apply {
            isDaemon = true
            start()
        }
    }
}
