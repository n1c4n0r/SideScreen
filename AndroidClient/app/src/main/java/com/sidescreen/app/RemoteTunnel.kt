package com.sidescreen.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Llega al Mac desde otra red con el puente (carpeta remote), que se instala dentro de la app.
 * Sirve para una sola conexión.
 *
 * @param onSignInNeeded recibe la página para iniciar sesión, la primera vez.
 */
class RemoteTunnel(
    private val context: Context,
    private val onSignInNeeded: (url: String) -> Unit,
) {
    @Volatile private var process: Process? = null

    @Volatile private var opened = false

    /** Espera a tener al Mac al otro lado y devuelve el puerto local por el que se llega a él. */
    fun open(peer: String): Int {
        val program = File(context.applicationInfo.nativeLibraryDir, PROGRAM)
        if (!program.exists()) throw IOException("this build has no remote access")
        // Fuera de las copias de seguridad: guarda la identidad de esta tablet.
        val state = File(context.noBackupFilesDir, "remote")
        val started =
            ProcessBuilder(program.path, "-dir", state.path, "-hostname", "sidescreen-tablet", "-peer", peer)
                .redirectError(File("/dev/null"))
                .apply {
                    environment()["HOME"] = context.filesDir.path
                    environment()["TMPDIR"] = context.cacheDir.path
                }.start()
        process = started
        // Si nadie inicia sesión, no se queda esperando para siempre.
        thread(name = "RemoteTunnelTimeout", isDaemon = true) {
            Thread.sleep(TimeUnit.MINUTES.toMillis(OPEN_TIMEOUT_MINUTES))
            if (!opened) started.destroy()
        }

        for (line in started.inputStream.bufferedReader().lineSequence()) {
            val event = JSONObject(line)
            DiagLog.log("RT", "remote: ${event.optString("state")} ${event.optString("message")}")
            when (event.getString("state")) {
                "login" -> onSignInNeeded(event.getString("url"))
                "connected" -> {
                    opened = true
                    return event.getInt("port")
                }
                "error" -> throw IOException(event.optString("message"))
            }
        }
        throw IOException("remote access ended")
    }

    fun close() {
        process?.destroy()
        process = null
    }

    private companion object {
        const val PROGRAM = "libsidescreen_remote.so"
        const val OPEN_TIMEOUT_MINUTES = 5L
    }
}
