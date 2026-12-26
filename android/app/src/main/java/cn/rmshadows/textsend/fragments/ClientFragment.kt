package cn.rmshadows.textsend.fragments

import android.os.Bundle
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import cn.rmshadows.textsend.ButtonFeel
import cn.rmshadows.textsend.Lang
import cn.rmshadows.textsend.LanAuth
import cn.rmshadows.textsend.LanDiscover
import cn.rmshadows.textsend.R
import cn.rmshadows.textsend.databinding.FragmentClientBinding
import cn.rmshadows.textsend.databinding.ItemConnectedServerBinding
import cn.rmshadows.textsend.viewmodels.ClientFragmentViewModel
import cn.rmshadows.textsend.viewmodels.TextsendViewModel
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import protocol.TsClient
import protocol.TsServer
import protocol.TsUri

/**
 * A simple [Fragment] subclass as the default destination in the navigation.
 */
class ClientFragment : Fragment() {
    private var _binding: FragmentClientBinding? = null
    private var toast: Toast? = null
    private var peerSig = ""
    private var authBusy = false
    private var authWaitHost: String? = null
    private var authCancelEarly = false
    private var probeBreath: ObjectAnimator? = null
    /** 等待允许时，设备列表上常驻显示的核对码。 */
    private val authSasByHost = LinkedHashMap<String, String>()

    // This property is only valid between onCreateView and onDestroyView.
    private val binding get() = _binding!!
    private val tsviewModel: TextsendViewModel by activityViewModels()
    private lateinit var viewModel: ClientFragmentViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel = ViewModelProvider(this)[ClientFragmentViewModel::class.java]
        setFragmentResultListener("QRCODE") { _, bundle ->
            viewModel.connect(bundle.getString("ScanResult"), afterScan = true)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentClientBinding.inflate(inflater, container, false)
        peerSig = ""
        if (!TsServer.isRunningCurrent()) {
            tsviewModel.update(1, false, false, null, null, null, -1)
        }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.fab.setOnClickListener {
            findNavController().navigate(R.id.action_ClientFragment_to_qrScannerFragment)
        }

        binding.lanProbeBtn.setOnClickListener {
            LanDiscover.probeNow()
            peerSig = ""
            showToast("正在探测…")
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { TsClient.state.collect(::renderConnections) }
                launch { viewModel.errors.collect(::showToast) }
                LanDiscover.snap.collect { snap ->
                    renderLanPeers(snap)
                }
            }
        }
    }

    private fun renderConnections(state: TsClient.State) {
        val servers = state.connected
        val pending = state.connecting
        binding.fab.isEnabled = pending == null
        binding.connectedTitle.text = getString(R.string.client_connected_servers, servers.size)
        binding.connectedEmpty.visibility = if (!state.active) View.VISIBLE else View.GONE
        val list = binding.connectedList
        list.removeAllViews()
        if (pending != null) {
            val row = ItemConnectedServerBinding.inflate(layoutInflater, list, true)
            row.openServer.isEnabled = false
            row.openServer.text = getString(R.string.client_connecting_to, pending.address)
            row.disconnect.setText(android.R.string.cancel)
            row.disconnect.setOnClickListener { TsClient.disconnect(pending) }
        }
        for (session in state.sessions) {
            val row = ItemConnectedServerBinding.inflate(layoutInflater, list, true)
            val reconnecting = session in state.reconnecting
            row.openServer.isEnabled = !reconnecting
            row.openServer.text = if (reconnecting) {
                getString(R.string.client_reconnecting, session.address)
            } else session.address
            row.openServer.setOnClickListener {
                val nav = findNavController()
                if (nav.currentDestination?.id != R.id.ClientFragment ||
                    TsClient.find(session.address) !== session) return@setOnClickListener
                val args = Bundle().apply { putString(MessengerFragment.ARG_ADDRESS, session.address) }
                nav.navigate(R.id.action_ClientFragment_to_messengerFragment, args)
            }
            row.disconnect.contentDescription = getString(R.string.client_disconnect_server, session.address)
            row.disconnect.setOnClickListener { TsClient.disconnect(session) }
        }
    }

    private fun renderLanPeers(snap: LanDiscover.Snapshot) {
        if (_binding == null) {
            return
        }
        syncProbeBreath(snap.probing)
        if (!snap.enabled) {
            peerSig = ""
            binding.lanPeerBox.visibility = View.GONE
            binding.lanPeerList.removeAllViews()
            return
        }
        binding.lanPeerBox.visibility = View.VISIBLE
        if (snap.bindError.isNotBlank()) {
            peerSig = "err:${snap.bindError}"
            binding.lanPeerTitle.text = snap.bindError
            binding.lanPeerList.removeAllViews()
            return
        }
        val manual = !snap.auto
        binding.lanProbeBtn.visibility = if (manual) View.VISIBLE else View.GONE
        val sig = buildString {
            append(if (snap.probing) "probing" else "idle")
            append(':').append(snap.udpPort).append(':').append(snap.auto).append('|')
            append(snap.peers.joinToString("|") {
                val sas = authSasByHost[it.host] ?: authSasByHost[normalizePeerHost(it.host)] ?: ""
                "${it.idKey}\u0000${it.name}\u0000${it.host}:${it.tcpPort}\u0000$sas"
            })
        }
        if (sig == peerSig) {
            return
        }
        peerSig = sig
        binding.lanPeerTitle.setText(
            when {
                snap.peers.isNotEmpty() -> R.string.client_lan_peers
                snap.probing -> R.string.client_lan_scanning
                manual -> R.string.client_lan_manual_idle
                else -> R.string.client_lan_scanning
            }
        )
        binding.lanPeerList.removeAllViews()
        if (snap.peers.isEmpty()) {
            return
        }
        val density = resources.displayMetrics.density
        val groups = LinkedHashMap<String, MutableList<LanDiscover.Peer>>()
        for (peer in snap.peers) {
            val key = if (peer.idKey.isBlank()) "solo:${peer.host}:${peer.tcpPort}" else peer.idKey
            groups.getOrPut(key) { mutableListOf() }.add(peer)
        }
        var colorIdx = 0
        for ((_, members) in groups) {
            if (members.size > 1) {
                val box = sameDeviceBox(groupColors[colorIdx % groupColors.size], density)
                colorIdx++
                for (peer in members) {
                    box.addView(peerButton(peer, density, 0))
                }
                binding.lanPeerList.addView(box)
            } else {
                binding.lanPeerList.addView(peerButton(members[0], density, (6 * density).toInt()))
            }
        }
    }

    private val groupColors = intArrayOf(0xFF3D7EFF.toInt(), 0xFFE08A2E.toInt(), 0xFF2E9B62.toInt(), 0xFFB15CFF.toInt())

    /** 探测进行中，标题前一颗灯慢慢亮灭。 */
    private fun syncProbeBreath(on: Boolean) {
        val light = _binding?.lanProbeLight ?: return
        if (!on) {
            probeBreath?.cancel()
            probeBreath = null
            light.alpha = 1f
            light.visibility = View.GONE
            return
        }
        light.visibility = View.VISIBLE
        if (probeBreath?.isRunning == true) {
            return
        }
        if (light.background == null) {
            val ta = light.context.obtainStyledAttributes(
                intArrayOf(com.google.android.material.R.attr.colorPrimary)
            )
            val color = ta.getColor(0, 0xFF5C00FF.toInt())
            ta.recycle()
            light.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
        }
        probeBreath = ObjectAnimator.ofFloat(light, View.ALPHA, 0.15f, 1f).apply {
            duration = 850
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun sameDeviceBox(color: Int, density: Float): LinearLayout {
        val box = LinearLayout(requireContext())
        box.orientation = LinearLayout.VERTICAL
        val pad = (8 * density).toInt()
        box.setPadding(pad, pad, pad, pad)
        box.background = GradientDrawable().apply {
            setColor((color and 0x00FFFFFF) or 0x22000000)
            setStroke((2 * density).toInt(), color)
            cornerRadius = 0f
        }
        box.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (8 * density).toInt() }
        return box
    }

    private fun peerButton(peer: LanDiscover.Peer, density: Float, top: Int): MaterialButton {
        val btn = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        val base = if (peer.name.isBlank()) {
            "${peer.host}:${peer.tcpPort}"
        } else {
            "${peer.name}  ${peer.host}:${peer.tcpPort}"
        }
        val sas = authSasByHost[peer.host] ?: authSasByHost[normalizePeerHost(peer.host)]
        btn.text = if (sas.isNullOrBlank()) base else "$base\n" + Lang.s(R.string.L_check_1_s_tap_again_to_cancel, sas)
        btn.isAllCaps = false
        btn.cornerRadius = 0
        btn.insetTop = 0
        btn.insetBottom = 0
        btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        btn.isSingleLine = false
        btn.maxLines = 3
        btn.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        btn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = top }
        ButtonFeel.arm(btn)
        btn.setOnClickListener {
            if (authBusy) {
                requestAuthAndConnect(peer.host, peer.tcpPort)
            } else if (!viewModel.connectPaired(peer.host, peer.tcpPort)) {
                binding.fab.performClick()
            }
        }
        // 长按保留旧版的临时授权入口。
        btn.setOnLongClickListener {
            requestAuthAndConnect(peer.host, peer.tcpPort)
            true
        }
        return btn
    }

    private fun normalizePeerHost(host: String): String {
        return host.trim().lowercase().removePrefix("::ffff:")
    }

    private fun rememberSas(host: String, code: String) {
        if (code.isBlank()) {
            return
        }
        authSasByHost[host] = code
        authSasByHost[normalizePeerHost(host)] = code
        peerSig = ""
        view?.post {
            if (isAdded && _binding != null) {
                renderLanPeers(LanDiscover.snap.value)
            }
        }
    }

    private fun clearSas(host: String) {
        authSasByHost.remove(host)
        authSasByHost.remove(normalizePeerHost(host))
        peerSig = ""
    }

    private fun requestAuthAndConnect(host: String, tcpPort: Int) {
        if (authBusy && (LanAuth.isWaiting(host) || host == authWaitHost)) {
            authCancelEarly = true
            LanAuth.cancelActive()
            return
        }
        if (authBusy) {
            showToast("正在请求授权…再点正在等的那一台可取消")
            return
        }
        if (TsClient.state.value.connecting != null || TsClient.find("$host:$tcpPort") != null) {
            showToast("已连接或正在连接")
            return
        }
        if (!LanDiscover.isEnabled()) {
            showToast("请先在设置里打开局域网探测")
            return
        }
        authBusy = true
        authWaitHost = host
        authCancelEarly = false
        showToast("正在请求授权 $host…")
        val udpPort = LanDiscover.getPort()
        val onSas: (String) -> Unit = { code -> rememberSas(host, code) }
        Thread({
            try {
                if (authCancelEarly) {
                    throw LanAuth.AuthCancelledException()
                }
                val grant = try {
                    LanDiscover.requestAuthTcp(host, tcpPort, onSas)
                } catch (tcpErr: Exception) {
                    if (LanAuth.isDenied(tcpErr) || LanAuth.isCancelled(tcpErr)) {
                        throw tcpErr
                    }
                    LanDiscover.requestAuth(host, udpPort, onSas)
                }
                val port = if (grant.tcpPort > 0) grant.tcpPort else tcpPort
                val psk = grant.pskB64()
                view?.post {
                    if (!isAdded || _binding == null) {
                        authBusy = false
                        return@post
                    }
                    authBusy = false
                    clearSas(host)
                    renderLanPeers(LanDiscover.snap.value)
                    viewModel.connect(TsUri.format(host, port, psk))
                }
            } catch (e: Exception) {
                if (LanAuth.isCancelled(e)) {
                    view?.post {
                        authBusy = false
                        clearSas(host)
                        if (_binding != null) {
                            renderLanPeers(LanDiscover.snap.value)
                        }
                        showToast("已取消授权申请")
                    }
                    return@Thread
                }
                var msg = e.message ?: "授权失败"
                val cause = e.cause
                val denied = findDenied(e)
                if (e is java.util.concurrent.TimeoutException
                    || cause is java.util.concurrent.TimeoutException
                    || e is java.util.concurrent.ExecutionException && cause is java.util.concurrent.TimeoutException
                ) {
                    msg = "等待服务端允许超时"
                } else if (denied != null) {
                    msg = denied.message ?: msg
                } else if (e is java.util.concurrent.ExecutionException && cause != null) {
                    msg = cause.message ?: msg
                }
                val tip = msg
                val waitSec = denied?.waitSec ?: -1
                view?.post {
                    authBusy = false
                    clearSas(host)
                    if (_binding != null) {
                        renderLanPeers(LanDiscover.snap.value)
                    }
                    if (!isAdded) {
                        return@post
                    }
                    if (waitSec > 0) {
                        showCooldownDialog(waitSec)
                    } else if (denied != null) {
                        showDeniedDialog(tip)
                    } else {
                        showToast(tip)
                    }
                }
            } finally {
                if (authWaitHost == host) {
                    authWaitHost = null
                }
            }
        }, "ts-lan-auth").start()
    }

    override fun onDestroyView() {
        probeBreath?.cancel()
        probeBreath = null
        super.onDestroyView()
        _binding = null
    }

    private fun findDenied(e: Throwable?): LanAuth.AuthDeniedException? {
        var cur = e
        while (cur != null) {
            if (cur is LanAuth.AuthDeniedException) {
                return cur
            }
            cur = cur.cause
        }
        return null
    }

    private fun showCooldownDialog(waitSec: Int) {
        if (!isAdded) {
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(Lang.s(R.string.L_still_cooling_down))
            .setMessage(Lang.s(R.string.L_access_was_just_denied_you_can_tap_t, waitSec))
            .setPositiveButton(Lang.s(R.string.L_ok_2), null)
            .show()
    }

    private fun showDeniedDialog(message: String) {
        if (!isAdded) {
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(Lang.s(R.string.L_access_denied))
            .setMessage(Lang.user(message))
            .setPositiveButton(Lang.s(R.string.L_ok_2), null)
            .show()
    }

    private fun showToast(text: String) {
        if (toast == null) {
            toast = Toast.makeText(this.context, Lang.user(text), Toast.LENGTH_LONG)
        } else {
            toast?.setText(Lang.user(text))
        }
        toast?.show()
    }
}
