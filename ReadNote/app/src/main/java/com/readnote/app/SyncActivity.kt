package com.readnote.app

import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.readnote.app.data.Settings.syncAutoLaunch
import com.readnote.app.data.Settings.syncCode
import com.readnote.app.data.Settings.syncHost
import com.readnote.app.data.Settings.syncLastAt
import com.readnote.app.data.Settings.syncPairCode
import com.readnote.app.data.Settings.syncServerOn
import com.readnote.app.sync.SyncClient
import com.readnote.app.sync.SyncServer
import com.readnote.app.ui.Eink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设备同步：上半区「本机作为服务器」（手机端），下半区「从手机同步」（墨水屏端）。
 */
class SyncActivity : AppCompatActivity() {

    private lateinit var switchServer: MaterialSwitch
    private lateinit var serverInfo: TextView
    private lateinit var inputHost: TextInputEditText
    private lateinit var inputCode: TextInputEditText
    private lateinit var btnSync: MaterialButton
    private lateinit var syncStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        Eink.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sync)

        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        switchServer = findViewById(R.id.switchServer)
        serverInfo = findViewById(R.id.serverInfo)
        inputHost = findViewById(R.id.inputHost)
        inputCode = findViewById(R.id.inputCode)
        btnSync = findViewById(R.id.btnSync)
        syncStatus = findViewById(R.id.syncStatus)

        // 服务端开关
        switchServer.isChecked = SyncServer.isRunning()
        refreshServerInfo()
        switchServer.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                val ok = SyncServer.start(applicationContext)
                syncServerOn = ok
                if (!ok) {
                    switchServer.isChecked = false
                    Toast.makeText(this, R.string.sync_server_fail, Toast.LENGTH_LONG).show()
                }
            } else {
                SyncServer.stop()
                syncServerOn = false
            }
            refreshServerInfo()
        }

        // 客户端
        inputHost.setText(syncHost)
        inputCode.setText(syncCode)
        if (syncLastAt > 0) {
            val t = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(syncLastAt))
            syncStatus.text = getString(R.string.sync_last_at_fmt, t)
        }
        btnSync.setOnClickListener { startSync() }

        // 启动时自动同步开关
        val switchAutoSync = findViewById<MaterialSwitch>(R.id.switchAutoSync)
        switchAutoSync.isChecked = syncAutoLaunch
        switchAutoSync.setOnCheckedChangeListener { _, checked ->
            syncAutoLaunch = checked
        }
    }

    private fun refreshServerInfo() {
        if (!SyncServer.isRunning()) {
            serverInfo.setText(R.string.sync_server_off_hint)
            return
        }
        val ips = localIpAddresses()
        val ipText = if (ips.isEmpty()) "?" else ips.joinToString("  /  ")
        serverInfo.text = getString(
            R.string.sync_server_on_fmt,
            ipText, SyncServer.PORT, syncPairCode, ips.firstOrNull() ?: "?",
        )
        selfTest()
    }

    /** 服务端自检：本机回环请求一次 ping，确认服务真的可达。 */
    private fun selfTest() {
        val code = syncPairCode
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val conn = URL("http://127.0.0.1:${SyncServer.PORT}/api/ping?token=$code")
                        .openConnection() as HttpURLConnection
                    conn.connectTimeout = 3000
                    conn.readTimeout = 3000
                    try {
                        conn.inputStream.readBytes()
                        conn.responseCode == 200
                    } finally {
                        conn.disconnect()
                    }
                } catch (_: Exception) {
                    false
                }
            }
            if (SyncServer.isRunning()) {
                serverInfo.append(
                    if (ok) getString(R.string.sync_selftest_ok)
                    else getString(R.string.sync_selftest_fail)
                )
            }
        }
    }

    /** 本机 IPv4 地址候选：WiFi/热点网卡优先，排除 VPN 与移动数据虚拟网卡。 */
    private fun localIpAddresses(): List<String> {
        val out = mutableListOf<Pair<Int, String>>()
        try {
            val ifs = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (ni in ifs) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("ppp") ||
                    name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("dummy")
                ) continue
                val priority = if (name.startsWith("wlan") || name.startsWith("ap") ||
                    name.startsWith("eth")
                ) 0 else 1
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { out += priority to it }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return out.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun startSync() {
        val host = inputHost.text.toString().trim()
        val code = inputCode.text.toString().trim()
        if (host.isEmpty() || code.isEmpty()) {
            Toast.makeText(this, R.string.sync_input_empty, Toast.LENGTH_SHORT).show()
            return
        }
        syncHost = host
        syncCode = code
        btnSync.isEnabled = false
        syncStatus.setText(R.string.sync_working)

        val activity = this
        lifecycleScope.launch {
            val result = SyncClient(applicationContext).sync(host, code) { msg ->
                // 回调来自后台线程，切主线程刷新进度
                activity.runOnUiThread { syncStatus.text = msg }
            }
            result
                .onSuccess { s ->
                    syncLastAt = System.currentTimeMillis()
                    syncStatus.text = getString(
                        R.string.sync_result_fmt, s.added, s.updated, s.deleted, s.failed,
                    )
                }
                .onFailure { e ->
                    syncStatus.text = describeError(e.message ?: "unknown")
                }
            btnSync.isEnabled = true
        }
    }

    /** 把底层异常翻译成用户能看懂的排查建议。 */
    private fun describeError(msg: String): String = when {
        msg.contains("配对码") || msg.contains("403") ->
            getString(R.string.sync_fail_bad_code)
        msg.contains("CLEARTEXT", ignoreCase = true) ->
            getString(R.string.sync_fail_cleartext)
        msg.contains("timeout", ignoreCase = true) ||
            msg.contains("failed to connect", ignoreCase = true) ||
            msg.contains("unreachable", ignoreCase = true) ||
            msg.contains("refused", ignoreCase = true) ->
            getString(R.string.sync_fail_unreachable)
        else -> getString(R.string.sync_failed_fmt, msg)
    }
}
