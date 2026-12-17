package pan.alexander.tordnscrypt.connection_logs

import pan.alexander.tordnscrypt.App
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.modules.ModulesAux
import pan.alexander.tordnscrypt.utils.enums.ModuleState.STOPPED
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.enums.OperationMode.PROXY_MODE
import pan.alexander.tordnscrypt.utils.enums.OperationMode.VPN_MODE
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.OPERATION_MODE

internal class ConnectionLogModuleStates(useProxyMode: Boolean = false) : AutoCloseable {
    val status = ModulesStatus.getInstance()
    private val preferences = if (useProxyMode) {
        App.instance.daggerComponent.getPreferenceRepository().get()
    } else {
        null
    }
    private val savedMode = status.mode
    private val savedModePreference = preferences?.getStringPreference(OPERATION_MODE)
    private val savedDns = status.dnsCryptState
    private val savedDnsRunning = ModulesAux.isDnsCryptSavedStateRunning()
    private val savedTor = status.torState
    private val savedFirewall = status.firewallState
    private val firewall = ModulesStatus::class.java.getDeclaredField("firewallState").apply {
        isAccessible = true
    }

    fun setMode(mode: OperationMode) {
        preferences?.setStringPreference(OPERATION_MODE, mode.name)
        status.mode = mode
    }

    init {
        ModulesAux.saveDNSCryptStateRunning(false)
        if (preferences != null) {
            preferences.setStringPreference(OPERATION_MODE, PROXY_MODE.name)
            status.mode = PROXY_MODE
        } else {
            status.mode = VPN_MODE
        }
        status.dnsCryptState = STOPPED
        status.torState = STOPPED
        firewall.set(status, STOPPED)
    }

    override fun close() {
        ModulesAux.saveDNSCryptStateRunning(savedDnsRunning)
        status.dnsCryptState = savedDns
        status.torState = savedTor
        firewall.set(status, savedFirewall)
        if (preferences != null) {
            preferences.setStringPreference(OPERATION_MODE, savedModePreference.orEmpty())
        }
        status.mode = savedMode
    }
}
