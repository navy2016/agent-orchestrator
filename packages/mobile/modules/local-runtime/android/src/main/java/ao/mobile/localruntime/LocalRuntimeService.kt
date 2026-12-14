package ao.mobile.localruntime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LocalRuntimeService : Service() {
  private val worker = Executors.newSingleThreadExecutor()
  @Volatile private var child: Process? = null
  @Volatile private var stopping = false
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onCreate() {
    super.onCreate()
    getSystemService(NotificationManager::class.java).createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "On-device runtime", NotificationManager.IMPORTANCE_LOW),
    )
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_KEEP_AWAKE -> {
        if (activeOperation == "running" && keepAwake(this)) acquireWakeLock() else releaseWakeLock()
        if (activeOperation.isEmpty()) stopSelf(startId)
      }
      ACTION_STOP -> {
        if (activeOperation == "installing") return START_NOT_STICKY
        if (!stopping) {
          stopping = true
          activeOperation = "stopping"
          enterForeground("Stopping AO and its local agents…")
          Thread { stopRuntime() }.start()
        }
      }
      ACTION_INSTALL, ACTION_START -> {
        enterForeground(if (activeOperation.isEmpty()) "Preparing the on-device environment…" else "AO is active on this phone")
        if (activeOperation.isEmpty()) {
          stopping = false
          activeOperation = if (intent.action == ACTION_INSTALL) "installing" else "starting"
          writeStatus(this, activeOperation, 0, "Preparing the on-device environment…", null)
          worker.execute { if (intent.action == ACTION_INSTALL) installEnvironment() else startDaemon() }
        }
      }
      else -> if (activeOperation.isEmpty()) stopSelf(startId)
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    child?.destroy()
    releaseWakeLock()
    worker.shutdownNow()
    activeOperation = ""
    super.onDestroy()
  }

  private fun enterForeground(message: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(NOTIFICATION_ID, notification(message), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(NOTIFICATION_ID, notification(message))
    }
  }

  private fun notification(message: String): Notification {
    val open = packageManager.getLaunchIntentForPackage(packageName)
    val pending = open?.let {
      PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    return Notification.Builder(this, CHANNEL_ID)
      .setContentTitle("Orchestrator on this phone")
      .setContentText(message)
      .setSmallIcon(android.R.drawable.stat_sys_download_done)
      .setOngoing(true)
      .setContentIntent(pending)
      .build()
  }

  private fun updateNotification(message: String) {
    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
  }

  @Synchronized private fun acquireWakeLock() {
    if (wakeLock?.isHeld == true) return
    wakeLock = getSystemService(PowerManager::class.java)
      .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ao:local-runtime").also {
        it.setReferenceCounted(false)
        it.acquire()
      }
  }

  @Synchronized private fun releaseWakeLock() {
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock = null
  }

  private fun finish() {
    releaseWakeLock()
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun installEnvironment() {
    val base = baseDir(this)
    val stage = File(base, "staging/rootfs")
    val rootfs = rootfsDir(this)
    val ubuntuArchive = File(base, "downloads/ubuntu-base-24.04.5-arm64.tar.gz")
    val nodeArchive = File(base, "downloads/node-v24.22.1-linux-arm64.tar.xz")
    try {
      check(supported(this)) { "Ubuntu requires Android 10 or newer, ARM64 and a build containing TAWCROOT." }
      check(!rootfs.exists()) { "Ubuntu is already installed." }
      check(guestPids(stage).isEmpty()) { "Restart the phone before retrying the interrupted installation." }
      base.mkdirs()
      check(base.usableSpace >= 3L * 1024 * 1024 * 1024) { "Free at least 3 GB before installing Ubuntu." }
      RuntimeFiles.deleteTree(stage)
      stage.mkdirs()
      writeStatus(this, "installing", 1, "Downloading Ubuntu 24.04.5…", null)
      download(UBUNTU_URL, ubuntuArchive, UBUNTU_SHA256, 1, 28, "Downloading Ubuntu")
      writeStatus(this, "installing", 30, "Extracting Ubuntu…", null)
      updateNotification("Extracting Ubuntu…")
      RuntimeFiles.extract(ubuntuArchive, stage)
      check(File(stage, "bin/bash").isFile && File(stage, "usr/bin/apt-get").isFile) { "The Ubuntu archive is incomplete." }
      val ao = File(stage, "usr/bin/ao")
      assets.open("ao-linux-arm64").use { input -> ao.outputStream().use { output -> input.copyTo(output) } }
      Os.chmod(ao.absolutePath, 0x1ed)
      configureResolver(stage)
      File(stage, "usr/sbin/policy-rc.d").apply {
        writeText("#!/bin/sh\nexit 101\n")
        Os.chmod(absolutePath, 0x1ed)
      }
      File(stage, "etc/apt/apt.conf.d/99ao-android").writeText("APT::Sandbox::User \"root\";\n")
      writeStatus(this, "installing", 40, "Downloading Node.js 24…", null)
      download(NODE_URL, nodeArchive, NODE_SHA256, 40, 55, "Downloading Node.js")
      RuntimeFiles.extract(nodeArchive, File(stage, "usr/local"), 1)
      writeStatus(this, "installing", 65, "Installing Git and Qwen Code…", null)
      val setup = "apt-get update; apt-get install -y --no-install-recommends ca-certificates git tmux python3 python3-venv; npm install --global @qwen-code/qwen-code@0.30.0; node --version; git --version; qwen --version; mkdir -p /root/.ao/data /root/projects"
      runSetup(stage, setup)
      writeMetadata(stage)
      rootfs.parentFile?.mkdirs()
      check(stage.renameTo(rootfs)) { "Could not activate the Ubuntu environment." }
      writeStatus(this, "installed", 100, "Ubuntu, Node.js and Qwen Code are ready.", null)
    } catch (error: Exception) {
      child?.destroyForcibly()
      child = null
      runCatching { if (guestPids(stage).isEmpty()) RuntimeFiles.deleteTree(stage) }
      writeStatus(this, "error", 0, "Ubuntu setup failed. Setup can be retried.", error.message ?: error.javaClass.simpleName)
    } finally {
      ubuntuArchive.delete()
      nodeArchive.delete()
      finish()
    }
  }

  private fun guestCommand(rootfs: File, environment: List<String>, command: List<String>): ProcessBuilder {
    File(rootfs, "tmp").mkdirs()
    File(rootfs, "root").mkdirs()
    return ProcessBuilder(listOf(
      engineFile(this).absolutePath, "-s", "-r", rootfs.absolutePath,
      "-b", "/dev:/dev", "-b", "/proc:/proc", "-b", "/sys:/sys:ro", "--",
      "/usr/bin/env", "-i", "HOME=/root", "USER=root", "LOGNAME=root", "SHELL=/bin/bash",
      "TMPDIR=/tmp", "LANG=C.UTF-8", "TERM=xterm-256color", "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
    ) + environment + command).directory(File(rootfs, "root")).also {
      it.environment().clear()
      it.environment()["TMPDIR"] = File(rootfs, "tmp").absolutePath
      it.redirectErrorStream(true)
    }
  }

  private fun startDaemon() {
    try {
      val rootfs = rootfsDir(this)
      check(installed(this)) { "Install Ubuntu before starting AO." }
      if (keepAwake(this)) acquireWakeLock()
      if (!daemonHealthy(this)) {
        check(ownedRunInfo(this) == null) { "The previous daemon is still alive. Stop it before starting AO." }
        configureResolver(rootfs)
        val nextDaemon = File(rootfs, "usr/bin/ao.next")
        assets.open("ao-linux-arm64").use { input -> nextDaemon.outputStream().use { output -> input.copyTo(output) } }
        Os.chmod(nextDaemon.absolutePath, 0x1ed)
        check(nextDaemon.renameTo(File(rootfs, "usr/bin/ao"))) { "Could not update the bundled AO daemon." }
        val appRunID = UUID.randomUUID().toString()
        val command = guestCommand(rootfs, listOf(
          "AO_DATA_DIR=/root/.ao/data", "AO_RUN_FILE=/root/.ao/running.json", "AO_PORT=3001",
          "AO_OWNER=app", "AO_APP_RUN_ID=$appRunID", "DO_NOT_TRACK=1", "AO_TELEMETRY_EVENTS=off",
          "AO_TELEMETRY_METRICS=off", "AO_TELEMETRY_REMOTE=off", "AO_HARNESS_UPDATE_CHECKS=off",
        ), listOf("/usr/bin/ao", "serve", "--foreground"))
        val log = File(baseDir(this), "daemon.log")
        child = command.redirectOutput(log).start()
        val deadline = System.currentTimeMillis() + 60_000
        while (!stopping && child?.isAlive == true && System.currentTimeMillis() < deadline && !daemonHealthy(this)) Thread.sleep(250)
        if (stopping) return
        check(daemonHealthy(this)) {
          log.bufferedReader().useLines { it.toList().takeLast(12).joinToString("\n") }.takeLast(2000).ifBlank { "The AO daemon did not become healthy." }
        }
      }
      activeOperation = "running"
      writeStatus(this, "running", 100, "AO is running on this phone.", null)
      updateNotification("AO is running on this phone")
      while (!stopping && ownedRunInfo(this) != null) Thread.sleep(500)
      if (!stopping) writeStatus(this, "installed", 100, "AO stopped.", null)
    } catch (error: Exception) {
      if (!stopping) {
        child?.destroy()
        writeStatus(this, "error", 100, "AO could not start.", error.message ?: error.javaClass.simpleName)
      }
    } finally {
      if (!stopping) finish()
    }
  }

  private fun stopRuntime() {
    try {
      writeStatus(this, "stopping", 100, "Stopping AO and its local agents…", null)
      val info = ownedRunInfo(this)
      if (info != null) {
        runCatching { disableMobileAccess(this) }
        runCatching { request(this, "POST", "/shutdown", JSONObject().put("stopAgents", true).put("appRunId", info.optString("appRunId"))) }
        val deadline = System.currentTimeMillis() + 90_000
        while (ownedRunInfo(this) != null && System.currentTimeMillis() < deadline) Thread.sleep(250)
      }
      val rootfs = rootfsDir(this)
      guestPids(rootfs).forEach { runCatching { Os.kill(it, OsConstants.SIGTERM) } }
      Thread.sleep(500)
      guestPids(rootfs).forEach { runCatching { Os.kill(it, OsConstants.SIGKILL) } }
      child?.waitFor(5, TimeUnit.SECONDS)
      check(guestPids(rootfs).isEmpty()) { "Some guest processes are still alive. Retry Stop before removing Ubuntu." }
      writeStatus(this, "installed", 100, "AO and its local agents stopped.", null)
    } catch (error: Exception) {
      writeStatus(this, "error", 100, "Could not finish stopping AO.", error.message)
    } finally {
      finish()
    }
  }

  private fun runSetup(rootfs: File, command: String) {
    val process = guestCommand(rootfs, listOf("DEBIAN_FRONTEND=noninteractive"), listOf("/bin/bash", "-euo", "pipefail", "-c", command)).start()
    child = process
    val lastLines = ArrayDeque<String>()
    var lastUpdate = 0L
    try {
      process.inputStream.bufferedReader().useLines { lines ->
        lines.forEach { line ->
          if (Thread.currentThread().isInterrupted) throw InterruptedException("Installation cancelled.")
          if (lastLines.size >= 12) lastLines.removeFirst()
          lastLines.addLast(line.take(400))
          val now = System.currentTimeMillis()
          if (line.isNotBlank() && now - lastUpdate >= 750) {
            writeStatus(this, "installing", 75, line.take(180), null)
            updateNotification(line.take(120))
            lastUpdate = now
          }
        }
      }
      check(process.waitFor() == 0) { "Package setup failed:\n${lastLines.joinToString("\n")}" }
    } finally {
      if (process.isAlive) process.destroyForcibly()
      child = null
    }
  }

  private fun download(url: String, target: File, sha256: String, from: Int, to: Int, label: String) {
    val part = File(target.parentFile, target.name + ".part")
    part.parentFile?.mkdirs()
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 20_000
    connection.readTimeout = 30_000
    var previousProgress = -1
    try {
      check(connection.responseCode == 200) { "Download failed (${connection.responseCode})." }
      val length = connection.contentLengthLong
      var total = 0L
      val digest = MessageDigest.getInstance("SHA-256")
      connection.inputStream.use { input ->
        FileOutputStream(part).use { output ->
          val buffer = ByteArray(64 * 1024)
          while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Installation cancelled.")
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            check(total <= 300L * 1024 * 1024) { "The runtime archive exceeded the size limit." }
            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
            val progress = from + if (length > 0) ((to - from) * (total.toDouble() / length).coerceIn(0.0, 1.0)).toInt() else 0
            if (progress != previousProgress) {
              writeStatus(this, "installing", progress, label, null)
              updateNotification(label)
              previousProgress = progress
            }
          }
        }
      }
      val actual = digest.digest().joinToString("") { "%02x".format(it) }
      check(actual == sha256) { "The runtime archive failed its SHA-256 check." }
      check(part.renameTo(target)) { "Could not save the verified runtime archive." }
    } finally {
      connection.disconnect()
      part.delete()
    }
  }

  private fun configureResolver(rootfs: File) {
    val resolv = File(rootfs, "etc/resolv.conf")
    resolv.delete()
    val connectivity = getSystemService(ConnectivityManager::class.java)
    val dns = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
    val servers = dns.mapNotNull { it.hostAddress }.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
    resolv.writeText(servers.joinToString(separator = "\n", postfix = "\n") { "nameserver $it" })
  }

  private fun writeMetadata(rootfs: File) {
    val metadata = JSONObject().put("schemaVersion", 1).put("distro", "ubuntu").put("version", "24.04.5")
      .put("engine", "tawcroot").put("nodeVersion", "v24.22.1").put("agent", "qwen-code@0.30.0")
      .put("installedAt", System.currentTimeMillis())
    File(rootfs, "root/.ao/local-runtime.json").writeText(metadata.toString())
  }

  companion object {
    const val ACTION_INSTALL = "ao.localruntime.INSTALL"
    const val ACTION_START = "ao.localruntime.START"
    const val ACTION_STOP = "ao.localruntime.STOP"
    const val ACTION_KEEP_AWAKE = "ao.localruntime.KEEP_AWAKE"
    private const val CHANNEL_ID = "ao_local_runtime"
    private const val NOTIFICATION_ID = 7291
    private const val UBUNTU_URL = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
    private const val UBUNTU_SHA256 = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
    private const val NODE_URL = "https://nodejs.org/dist/v24.22.1/node-v24.22.1-linux-arm64.tar.xz"
    private const val NODE_SHA256 = "dbabf7a1cbf947e6059ffad2c27b80041db97dea1e553b62afdee7f13fca336e"
    private const val STATE_FILE = "status.json"
    private const val PREFS = "local-runtime"
    private const val KEEP_AWAKE = "keep-awake"
    @Volatile private var activeOperation = ""

    fun baseDir(context: Context) = File(context.filesDir, ".ao/local-linux")
    fun rootfsDir(context: Context) = File(baseDir(context), "ubuntu-24.04/rootfs")
    fun engineFile(context: Context) = File(context.applicationInfo.nativeLibraryDir, "libtawcroot.so")
    private fun stateFile(context: Context) = File(baseDir(context), STATE_FILE)
    private fun installed(context: Context) = File(rootfsDir(context), "root/.ao/local-runtime.json").isFile
    private fun supported(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && android.os.Process.is64Bit() && Build.SUPPORTED_ABIS.contains("arm64-v8a") && engineFile(context).canExecute()

    private fun processBelongsTo(pid: Int, rootfs: File): Boolean {
      val directory = File("/proc/$pid")
      if (runCatching { Os.stat(directory.path).st_uid }.getOrNull() != android.os.Process.myUid()) return false
      val prefix = rootfs.absolutePath + "/"
      val maps = runCatching { File(directory, "maps").useLines { lines -> lines.any { it.contains(prefix) } } }
      val cwd = runCatching { Os.readlink(File(directory, "cwd").path).let { it == rootfs.absolutePath || it.startsWith(prefix) } }
      if (maps.getOrDefault(false) || cwd.getOrDefault(false)) return true
      check(maps.isSuccess || cwd.isSuccess || !directory.exists()) { "Cannot inspect local process $pid. Retry Stop before removing Ubuntu." }
      return false
    }

    private fun guestPids(rootfs: File): List<Int> {
      val processes = File("/proc").listFiles() ?: error("Cannot inspect local processes. Restart the phone before removing Ubuntu.")
      check(processes.any { it.name == android.os.Process.myPid().toString() }) { "Local process inspection is unavailable." }
      return processes.mapNotNull { it.name.toIntOrNull() }
        .filter { it != android.os.Process.myPid() && processBelongsTo(it, rootfs) }
    }

    private fun ownedRunInfo(context: Context): JSONObject? {
      val info = runCatching { JSONObject(File(rootfsDir(context), "root/.ao/running.json").readText()) }.getOrNull() ?: return null
      val port = info.optInt("port")
      return info.takeIf { port in 1..65535 && processBelongsTo(info.optInt("pid"), rootfsDir(context)) }
    }

    fun status(context: Context): Map<String, Any?> {
      val rootfs = rootfsDir(context)
      val installed = installed(context)
      val state = runCatching { JSONObject(stateFile(context).readText()) }.getOrNull()
      val healthy = daemonHealthy(context)
      val interrupted = activeOperation.isEmpty() && state?.optString("state") in listOf("installing", "starting", "stopping")
      val metadata = runCatching { JSONObject(File(rootfs, "root/.ao/local-runtime.json").readText()) }.getOrNull()
      return mapOf(
        "supported" to supported(context), "installed" to installed, "running" to healthy,
        "installing" to (activeOperation in listOf("installing", "starting", "stopping")),
        "state" to activeOperation.ifEmpty { if (healthy) "running" else if (installed) "installed" else "empty" },
        "mobileEnabled" to (healthy && runCatching { request(context, "GET", "/api/v1/mobile/status").optBoolean("enabled") }.getOrDefault(false)),
        "progress" to (state?.optInt("progress", 0) ?: 0),
        "message" to if (interrupted) "The previous operation was interrupted. Retry from this screen." else state?.optString("message") ?: "Ubuntu is not installed.",
        "error" to state?.optString("error")?.takeIf { it.isNotBlank() && it != "null" },
        "distro" to "Ubuntu 24.04", "engine" to "TAWCROOT", "nodeVersion" to metadata?.optString("nodeVersion"), "home" to "/root",
      )
    }

    fun enableMobileAccess(context: Context): Map<String, Any> {
      val response = request(context, "POST", "/api/v1/mobile/enable-lan-only")
      return mapOf("hostId" to response.optString("hostId"), "port" to response.optInt("port"), "password" to response.optString("password"))
    }

    fun disableMobileAccess(context: Context) { request(context, "POST", "/api/v1/mobile/disable") }

    private fun request(context: Context, method: String, path: String, body: JSONObject? = null): JSONObject {
      val info = ownedRunInfo(context) ?: error("The local AO daemon is not running.")
      val connection = URL("http://127.0.0.1:${info.getInt("port")}$path").openConnection() as HttpURLConnection
      connection.requestMethod = method
      connection.connectTimeout = 1_500
      connection.readTimeout = 3_000
      try {
        if (body != null) {
          connection.doOutput = true
          connection.setRequestProperty("Content-Type", "application/json")
          connection.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = connection.responseCode
        val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        check(code in 200..299) { "Local AO request failed ($code)." }
        return JSONObject(text)
      } finally { connection.disconnect() }
    }

    fun stopAndWait(context: Context) {
      check(activeOperation != "installing") { "Wait for Ubuntu installation to finish before stopping." }
      val requestedAt = System.currentTimeMillis()
      context.startForegroundService(Intent(context, LocalRuntimeService::class.java).setAction(ACTION_STOP))
      val deadline = requestedAt + 110_000
      while (System.currentTimeMillis() < deadline) {
        val state = runCatching { JSONObject(stateFile(context).readText()) }.getOrNull()
        if (state != null && state.optLong("updatedAt") >= requestedAt && activeOperation.isEmpty()) {
          check(state.optString("state") != "error") { state.optString("error", "AO could not stop.") }
          return
        }
        Thread.sleep(200)
      }
      error("AO did not finish stopping. Open the runtime settings and retry.")
    }

    fun keepAwake(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEEP_AWAKE, false)

    fun setKeepAwake(context: Context, enabled: Boolean) {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEEP_AWAKE, enabled).apply()
      if (activeOperation == "running") context.startService(Intent(context, LocalRuntimeService::class.java).setAction(ACTION_KEEP_AWAKE))
    }

    fun remove(context: Context) {
      check(activeOperation.isEmpty() && guestPids(rootfsDir(context)).isEmpty()) { "Stop AO and its local agents before removing Ubuntu." }
      RuntimeFiles.deleteTree(File(baseDir(context), "ubuntu-24.04"))
      writeStatus(context, "empty", 0, "Ubuntu is not installed.", null)
    }

    private fun daemonHealthy(context: Context): Boolean = runCatching { request(context, "GET", "/healthz").optString("status") == "ok" }.getOrDefault(false)

    @Synchronized fun writeStatus(context: Context, state: String, progress: Int, message: String, error: String?) {
      val file = stateFile(context)
      file.parentFile?.mkdirs()
      val temp = File(file.parentFile, "$STATE_FILE.tmp")
      temp.writeText(JSONObject().put("state", state).put("progress", progress.coerceIn(0, 100))
        .put("message", message).put("error", error ?: JSONObject.NULL).put("updatedAt", System.currentTimeMillis()).toString())
      check(temp.renameTo(file)) { "Could not save the runtime status." }
    }
  }
}
