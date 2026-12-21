package com.vibecode.mouse

import java.io.File

/** Small diagnostic file written by the privileged process and read by the UI. */
object Diag {
    private const val PATH = "/data/user/0/com.vibecode.mouse/cache/vb_mouse_diag.txt"

    fun clear() {
        try {
            val file = File(PATH)
            file.parentFile?.mkdirs()
            file.writeText("")
        } catch (_: Throwable) {
        }
    }

    fun write(line: String) {
        try {
            val file = File(PATH)
            file.parentFile?.mkdirs()
            val stamp = (System.currentTimeMillis() % 1_000_000).toString().padStart(6, '0')
            file.appendText("$stamp $line\n")
        } catch (_: Throwable) {
        }
    }

    fun read(): String = try {
        val text = File(PATH).readText()
        if (text.isBlank()) "Nenhum diagnóstico ainda. Inicie o serviço e ative a câmera."
        else text.takeLast(3000)
    } catch (t: Throwable) {
        "Erro ao ler diagnóstico: ${t.message}"
    }
}
