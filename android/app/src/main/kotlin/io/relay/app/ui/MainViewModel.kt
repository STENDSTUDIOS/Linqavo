package io.relay.app.ui

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import io.relay.app.core.ConnectionState
import io.relay.app.core.WarningCode
import io.relay.app.net.UsbLink
import io.relay.app.net.VpnLockdown
import io.relay.app.net.wg.WgForwarderProvider
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.InstallSource
import io.relay.app.service.LocalLog
import io.relay.app.service.Settings
import io.relay.app.service.SharingService
import androidx.lifecycle.viewModelScope
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import io.relay.app.R
import io.relay.app.core.GitHubRelease
import io.relay.app.service.UpdateFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow

class MainViewModel(application: Application) : AndroidViewModel(application) {


    private val settings = Settings(application)

    val state: StateFlow<ConnectionState> = ConnectionRepository.state
    val warnings: StateFlow<Set<WarningCode>> = ConnectionRepository.warnings
    val logs: StateFlow<List<LocalLog.Entry>> = LocalLog.entries

    private val _offer = MutableStateFlow<GitHubRelease.Offer?>(null)
    internal val availableRelease = _offer.asStateFlow()
    private var lastCheck: Long? = null
    private var checking = false
    private var reportResult = false

    fun checkForUpdate(manual: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!manual && lastCheck?.let { now - it < 6 * 60 * 60_000L } == true) return
        if (manual) reportResult = true
        if (checking) return
        checking = true
        lastCheck = now
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val version = requireNotNull(app.packageManager.getPackageInfo(app.packageName, 0).versionName)
                _offer.value = UpdateFetcher.latest(version, "arm64-v8a" in Build.SUPPORTED_ABIS)
                if (_offer.value == null && reportResult) Toast.makeText(app, R.string.update_current, Toast.LENGTH_SHORT).show()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _offer.value = null
                if (reportResult) Toast.makeText(app, R.string.update_failed, Toast.LENGTH_LONG).show()
            } finally {
                checking = false
                reportResult = false
            }
        }
    }

    // --- the cable ----------------------------------------------------------

    private val _cable = MutableStateFlow(UsbLink.Cable.Absent)

    /**
     * What the USB cable is doing, for the offer and the "over USB" line.
     * Absent while the offer stands dismissed, so the screen needs no second
     * flag to consult.
     */
    val cable: StateFlow<UsbLink.Cable> = _cable.asStateFlow()

    /** Applies the dismissal rule; see [UsbLink.Offer]. */
    private val offer = UsbLink.Offer()

    /**
     * Polls the cable for as long as the screen is in front of someone.
     *
     * Polling rather than listening, because neither half of this has a
     * broadcast worth trusting: a USB interface appearing is not a
     * ConnectivityManager network this app is ever told about, and the one
     * broadcast that would say a host is on the other end of the cable is
     * @hide. Twice a second would be a waste; every two seconds is faster than
     * anyone can plug a cable in and look up.
     *
     * Suspends forever by design — the caller runs it inside repeatOnLifecycle,
     * so it starts when the screen appears and is cancelled when it leaves.
     */
    suspend fun watchCable() {
        while (true) {
            // Interface enumeration is a syscall; the battery read crosses a
            // binder. Neither belongs on the frame-drawing thread.
            val now = withContext(Dispatchers.IO) { UsbLink.read(getApplication()) }
            _cable.value = offer.observe(now)
            delay(CABLE_POLL_MS)
        }
    }

    /**
     * Hides the offer until the cable situation changes.
     *
     * Deliberately not remembered across launches. The signal behind the offer
     * is a guess (see [UsbLink.cableToComputer]), so a person dismissing it once
     * on a wall charger should not lose the feature on the day they actually
     * plug into their PC.
     */
    fun dismissUsbOffer() {
        offer.dismiss()
        _cable.value = UsbLink.Cable.Absent
    }

    /** Opens the one screen with the USB tethering switch on it. */
    fun openTetheringSettings() = UsbLink.openTetheringSettings(getApplication())

    /**
     * Opens Android's VPN list. Not the page with the switch on it — Android
     * exports no activity for that one. See [VpnLockdown.openVpnSettings].
     */
    fun openVpnSettings() = VpnLockdown.openVpnSettings(getApplication())

    private val _batteryExempt = MutableStateFlow(readBatteryExempt())
    val batteryExempt: StateFlow<Boolean> = _batteryExempt

    private val _themeMode = MutableStateFlow(settings.themeMode)
    val themeMode: StateFlow<String> = _themeMode

    val peers = ConnectionRepository.peers
    private val _maximumClients = MutableStateFlow(settings.maximumClients)
    val maximumClients: StateFlow<Int> = _maximumClients
    fun setMaximumClients(value: Int) {
        if (state.value !is ConnectionState.Idle && state.value !is ConnectionState.Error) return
        settings.maximumClients = value
        _maximumClients.value = value
    }
    private val _allowPrivateSubnets = MutableStateFlow(settings.allowPrivateSubnets)
    val allowPrivateSubnets: StateFlow<Boolean> = _allowPrivateSubnets
    fun setAllowPrivateSubnets(value: Boolean) {
        if (state.value !is ConnectionState.Idle && state.value !is ConnectionState.Error) return
        settings.allowPrivateSubnets = value
        _allowPrivateSubnets.value = value
    }
    fun peerAction(request: io.relay.app.core.PeerActionRequest) = SharingService.peerAction(getApplication(), request)

    /**
     * Whether this build shipped the WireGuard forwarder at all.
     *
     * Since ADR-0009 there is no second transport to fall back to, so a build
     * without it cannot share anything. That is a packaging failure rather than
     * a user choice, and the screen says so up front instead of letting someone
     * press Start and collect an error.
     */
    val fullModeAvailable: Boolean = WgForwarderProvider.isAvailable

    fun refreshBatteryExempt() {
        _batteryExempt.value = readBatteryExempt()
    }

    fun startSharing() = SharingService.start(getApplication())

    fun stopSharing() = SharingService.stop(getApplication())

    /** Error → Idle; the service is already stopped when an error is showing. */
    fun dismissError() {
        ConnectionRepository.dispatch("dismiss") { ConnectionState.Idle }
    }

    fun retry() {
        ConnectionRepository.dispatch("dismiss") { ConnectionState.Idle }
        startSharing()
    }

    fun dismissWarning(code: WarningCode) = ConnectionRepository.setWarning(code, active = false)

    fun setThemeMode(mode: String) {
        settings.themeMode = mode
        _themeMode.value = mode
    }

    fun clearLogs() = LocalLog.clear()

    private companion object {
        /** How often [watchCable] looks, while the screen is in front of someone. */
        const val CABLE_POLL_MS = 2000L
    }

    private fun readBatteryExempt(): Boolean {
        val app = getApplication<Application>()
        val powerManager = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(app.packageName)
    }
}
