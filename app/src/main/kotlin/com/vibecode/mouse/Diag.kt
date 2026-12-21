package com.vibecode.mouse

import java.io.File

/**
 * Diagnostic log. The privileged process may not be allowed to write into the
 * app's private data directory, so it also writes to /data/local/tmp, which the
 * app can read back.
 */
object Diag {
    private val PATHS = listOf(
        "/data/user/0/com.vibecode.mouse/cache/vb_mouse_diag.txt",
        "/data/local/tmp/vb_mouse_diag.txt"
    )

    fun clear() {
        for (path in PATHS) {
            try {
                val file = File(path)
                file.parentFile?.mkdirs()
                file.writeText("")
            } catch (_: Throwable) {
            }
        }
    }

    fun write(line: String) {
        val stamp = (System.currentTimeMillis() % 1_000_000).toString().padStart(6, '0')
        for (path in PATHS) {
            try {
                val file = File(path)
                file.parentFile?.mkdirs()
                file.appendText("$stamp $line\n")
                return
            } catch (_: Throwable) {
            }
        }
    }

    fun read(): String {
        val parts = PATHS.mapNotNull { path ->
            try {
                val text = File(path).readText()
                if (text.isNotBlank()) "[$path]\n${text.takeLast(2000)}" else null
            } catch (_: Throwable) {
                null
            }
        }
        return if (parts.isEmpty()) {
            "Nenhum diagnóstico ainda. Inicie o serviço e ative a câmera."
        } else {
            parts.joinToString("\n\n")
        }
    }
}
