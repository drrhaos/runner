package com.runner.academy.debug

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.runner.academy.R

/**
 * The peripheral simulator screen (debug build only): pick a [PeripheralScenario], start the
 * [GattPeripheral], and pair this phone as a sensor from another one. Runs while the screen is
 * open (kept on); leaving it stops the server.
 */
class PeripheralActivity : AppCompatActivity() {

    private lateinit var peripheral: GattPeripheral
    private lateinit var scenarios: RadioGroup
    private lateinit var toggle: Button
    private lateinit var status: TextView
    private val scenarioIds = linkedMapOf<Int, PeripheralScenario>()

    private val permissions =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyArray()
        }

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) start() else status.setText(R.string.debug_peripheral_no_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_peripheral)
        val root = findViewById<android.view.View>(R.id.peripheral_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }
        scenarios = findViewById(R.id.peripheral_scenarios)
        toggle = findViewById(R.id.peripheral_toggle)
        status = findViewById(R.id.peripheral_status)
        for (scenario in PeripheralScenario.entries) {
            val button = RadioButton(this).apply {
                id = android.view.View.generateViewId()
                setText(label(scenario))
            }
            scenarioIds[button.id] = scenario
            scenarios.addView(button)
        }
        scenarios.check(scenarioIds.keys.first())
        peripheral = GattPeripheral(this, ::show)
        toggle.setOnClickListener { if (peripheral.running) peripheral.stop() else startWithPermissions() }
        show(GattPeripheral.Status(running = false, advertising = false, clients = 0))
    }

    override fun onDestroy() {
        peripheral.stop()
        super.onDestroy()
    }

    private fun startWithPermissions() {
        val missing = permissions.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) start() else askPermissions.launch(missing.toTypedArray())
    }

    private fun start() {
        val scenario = scenarioIds[scenarios.checkedRadioButtonId] ?: return
        if (!peripheral.start(scenario)) status.setText(R.string.debug_peripheral_unavailable)
    }

    private fun show(s: GattPeripheral.Status) {
        toggle.setText(if (s.running) R.string.debug_peripheral_stop else R.string.debug_peripheral_start)
        for (i in 0 until scenarios.childCount) scenarios.getChildAt(i).isEnabled = !s.running
        if (s.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = when {
            !s.running && s.error == GattPeripheral.SERVICE_FAILED -> getString(R.string.debug_peripheral_service_failed)
            !s.running -> getString(R.string.debug_peripheral_stopped)
            s.error != null -> getString(R.string.debug_peripheral_advertise_failed, s.error)
            else -> getString(
                R.string.debug_peripheral_running,
                getString(if (s.advertising) R.string.debug_peripheral_advertising else R.string.debug_peripheral_offline),
                s.clients
            )
        }
    }

    private fun label(scenario: PeripheralScenario): Int = when (scenario) {
        PeripheralScenario.STEADY -> R.string.debug_peripheral_steady
        PeripheralScenario.ONE_FOOT -> R.string.debug_peripheral_one_foot
        PeripheralScenario.NO_CONTACT -> R.string.debug_peripheral_no_contact
        PeripheralScenario.DROPOUTS -> R.string.debug_peripheral_dropouts
        PeripheralScenario.HEART_RATE_ONLY -> R.string.debug_peripheral_heart_rate_only
        PeripheralScenario.FOOT_POD_ONLY -> R.string.debug_peripheral_foot_pod_only
    }
}
