package ao.mobile.localruntime

import android.content.Context
import android.content.Intent
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class LocalRuntimeModule : Module() {
  private fun context(): Context = appContext.reactContext?.applicationContext
    ?: error("Android application context is unavailable")

  override fun definition() = ModuleDefinition {
    Name("AOLocalRuntime")

    AsyncFunction("getStatus") { LocalRuntimeService.status(context()) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("enableMobileAccess") { LocalRuntimeService.enableMobileAccess(context()) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("disableMobileAccess") { LocalRuntimeService.disableMobileAccess(context()) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("install") { request(context(), LocalRuntimeService.ACTION_INSTALL) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("start") { request(context(), LocalRuntimeService.ACTION_START) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("stop") { LocalRuntimeService.stopAndWait(context()) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("remove") { LocalRuntimeService.remove(context()) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("setKeepAwake") { enabled: Boolean -> LocalRuntimeService.setKeepAwake(context(), enabled) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("getKeepAwake") { LocalRuntimeService.keepAwake(context()) }.runOnQueue(Queues.DEFAULT)
    AsyncFunction("selfCheck") { selfCheck(context()) }.runOnQueue(Queues.DEFAULT)
  }

  private fun request(context: Context, action: String) {
    check(LocalRuntimeService.status(context)["supported"] == true) { "This runtime requires Android 10 or newer on ARM64." }
    context.startForegroundService(Intent(context, LocalRuntimeService::class.java).setAction(action))
  }

  private fun selfCheck(context: Context): Map<String, Any> {
    val status = LocalRuntimeService.status(context)
    if (status["supported"] != true) return mapOf("ok" to false, "message" to "This runtime requires Android 10 or newer on a 64-bit ARM device.")
    if (status["running"] == true) return mapOf("ok" to true, "message" to "Ubuntu and the AO daemon are responding.")
    if (status["installed"] != true) return mapOf("ok" to false, "message" to "Install the Ubuntu environment first.")
    val engine = LocalRuntimeService.engineFile(context)
    if (!engine.isFile || !engine.canExecute()) return mapOf("ok" to false, "message" to "The bundled TAWCROOT engine is unavailable.")
    val rootfs = LocalRuntimeService.rootfsDir(context)
    if (!java.io.File(rootfs, "usr/bin/ao").isFile) return mapOf("ok" to false, "message" to "The AO daemon is missing from Ubuntu.")
    return mapOf("ok" to true, "message" to "Ubuntu rootfs and TAWCROOT are ready. Start the engine to check the AO daemon.")
  }
}
