package com.kimigui.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import java.io.File

@Service(Service.Level.APP)
@State(name = "KimiGuiSettings", storages = [Storage("kimi-gui.xml")])
class KimiSettings : PersistentStateComponent<KimiSettings.StateBean> {

    class StateBean {
        /** Absolute path of the `kimi` executable. Empty means auto-detect. */
        var kimiPath: String = ""
    }

    private var state = StateBean()

    override fun getState(): StateBean = state

    override fun loadState(state: StateBean) {
        this.state = state
    }

    /** Resolved path to the kimi executable: configured value, then common locations, then PATH. */
    fun resolveKimiPath(): String {
        val configured = state.kimiPath.trim()
        if (configured.isNotEmpty() && File(configured).canExecute()) return configured

        val home = System.getProperty("user.home")
        val candidates = listOf(
            "$home/.kimi-code/bin/kimi",
            "/usr/local/bin/kimi",
            "/opt/homebrew/bin/kimi",
        )
        candidates.firstOrNull { File(it).canExecute() }?.let { return it }

        // Fall back to PATH lookup
        return runCatching {
            val p = ProcessBuilder("which", "kimi").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            if (p.waitFor() == 0 && out.isNotEmpty()) out else "kimi"
        }.getOrDefault("kimi")
    }

    companion object {
        fun getInstance(): KimiSettings =
            ApplicationManager.getApplication().getService(KimiSettings::class.java)
    }
}
