package ru.garickbox.gor4akovnet

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("gor4akovnet_v2_prefs", Context.MODE_PRIVATE)

    var routerHost: String
        get() = sp.getString("router_host", "") ?: ""
        set(v) = sp.edit().putString("router_host", v.trim()).apply()

    var rciUser: String
        get() = sp.getString("rci_user", "admin") ?: "admin"
        set(v) = sp.edit().putString("rci_user", v.trim()).apply()

    var rciPass: String
        get() = sp.getString("rci_pass", "") ?: ""
        set(v) = sp.edit().putString("rci_pass", v).apply()

    var sshPort: Int
        get() = sp.getInt("ssh_port", 222)
        set(v) = sp.edit().putInt("ssh_port", v).apply()

    var sshUser: String
        get() = sp.getString("ssh_user", "root") ?: "root"
        set(v) = sp.edit().putString("ssh_user", v.trim()).apply()

    var sshPass: String
        get() = sp.getString("ssh_pass", "keenetic") ?: "keenetic"
        set(v) = sp.edit().putString("ssh_pass", v).apply()

    var webpanelPort: Int
        get() = sp.getInt("webpanel_port", 8088)
        set(v) = sp.edit().putInt("webpanel_port", v).apply()

    var adguardPort: Int
        get() = sp.getInt("adguard_port", 3000)
        set(v) = sp.edit().putInt("adguard_port", v).apply()

    var nginxPort: Int
        get() = sp.getInt("nginx_port", 11111)
        set(v) = sp.edit().putInt("nginx_port", v).apply()

    var keendnsProxy: String
        get() = sp.getString("keendns_proxy", "test") ?: "test"
        set(v) = sp.edit().putString("keendns_proxy", v.trim().ifBlank { "test" }).apply()

    var deviceMac: String
        get() = sp.getString("device_mac", "24:d3:37:dd:a4:2e") ?: "24:d3:37:dd:a4:2e"
        set(v) = sp.edit().putString("device_mac", v.trim()).apply()

    var deviceStaticIp: String
        get() = sp.getString("device_static_ip", "192.168.1.50") ?: "192.168.1.50"
        set(v) = sp.edit().putString("device_static_ip", v.trim()).apply()

    var targetLanIp: String
        get() = sp.getString("target_lan_ip", "192.168.1.1") ?: "192.168.1.1"
        set(v) = sp.edit().putString("target_lan_ip", v.trim().ifBlank { "192.168.1.1" }).apply()

    var optAdguard: Boolean
        get() = sp.getBoolean("opt_adguard", true)
        set(v) = sp.edit().putBoolean("opt_adguard", v).apply()

    var optWarp: Boolean
        get() = sp.getBoolean("opt_warp", true)
        set(v) = sp.edit().putBoolean("opt_warp", v).apply()

    var optNginx: Boolean
        get() = sp.getBoolean("opt_nginx", true)
        set(v) = sp.edit().putBoolean("opt_nginx", v).apply()

    var wizardStep: Int
        get() = sp.getInt("wizard_step", 0)
        set(v) = sp.edit().putInt("wizard_step", v).apply()

    companion object {
        private fun of(c: Context) = Prefs(c)
        fun sshHost(c: Context): String = of(c).routerHost.ifBlank { "192.168.1.1" }
        fun sshPort(c: Context): Int = of(c).sshPort
        fun sshUser(c: Context): String = of(c).sshUser
        fun sshPass(c: Context): String = of(c).sshPass
    }
}
