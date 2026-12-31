package org.sysreplace.compass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import org.sysreplace.common.PrefChoice
import org.sysreplace.common.PrefSwitch
import org.sysreplace.common.Release
import org.sysreplace.common.SRActivity
import org.sysreplace.common.SRSettings
import org.sysreplace.common.SettingsScreen
import org.sysreplace.common.SettingsSection
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.sysreplace.common.SRAppTheme
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class MainActivity : SRActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SRAppTheme { App() } }
    }
}

/** Empty until the first public release; entries start from then on. */
private val CHANGELOG = emptyList<Release>()

@Composable
private fun App() {
    var settings by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current
    val keepOn = SRSettings.bool("compass_keep_on", true)
    LaunchedEffect(keepOn) { view.keepScreenOn = keepOn }
    if (settings) SettingsScreen("Compass", CHANGELOG, onBack = { settings = false }) {
        SettingsSection("Compass", "Screen on, smoothing") {
            PrefSwitch("compass_keep_on", true, "Keep screen on", "While the compass is open")
            PrefChoice("compass_smoothing", "off", "Smoothing",
                listOf("off" to "Off", "low" to "Low (fast, jittery)", "normal" to "Normal", "high" to "High (slow, steady)"))
        }
    } else Box {
        CompassScreen()
        IconButton(onClick = { settings = true }, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(4.dp)) {
            Icon(Icons.Outlined.Settings, "Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun smoothing() = when (SRSettings.string("compass_smoothing", "off")) { "low" -> 0.35f; "normal" -> 0.15f; "high" -> 0.06f; else -> 1f }

private val CARDINALS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

@Composable
private fun CompassScreen() {
    val ctx = LocalContext.current
    var azimuth by remember { mutableFloatStateOf(0f) }
    // The heading without the 359° -> 0° jump, so the dial turns the short way round.
    var unwrapped by remember { mutableFloatStateOf(0f) }
    var accuracy by remember { mutableIntStateOf(SensorManager.SENSOR_STATUS_ACCURACY_HIGH) }
    var hasSensor by remember { mutableIntStateOf(1) }

    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // Sensors run only while the compass is on screen: pressing Home stops them, so it uses no battery in the background.
    DisposableEffect(owner) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotation = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val grav = FloatArray(3); val geo = FloatArray(3)
        var haveG = false; var haveM = false
        val r = FloatArray(9); val o = FloatArray(3)
        val smooth = smoothing()
        fun publish(deg: Float) {
            // Low-pass filter that handles the 359° -> 0° wrap.
            var diff = deg - azimuth
            if (diff > 180) diff -= 360
            if (diff < -180) diff += 360
            azimuth = (azimuth + diff * smooth + 360) % 360
            var d = -azimuth - unwrapped
            while (d > 180) d -= 360
            while (d < -180) d += 360
            unwrapped += d
        }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(r, e.values)
                        SensorManager.getOrientation(r, o)
                        publish(((Math.toDegrees(o[0].toDouble()) + 360) % 360).toFloat())
                    }
                    Sensor.TYPE_ACCELEROMETER -> { System.arraycopy(e.values, 0, grav, 0, 3); haveG = true }
                    Sensor.TYPE_MAGNETIC_FIELD -> { System.arraycopy(e.values, 0, geo, 0, 3); haveM = true }
                }
                if (rotation == null && haveG && haveM && SensorManager.getRotationMatrix(r, null, grav, geo)) {
                    SensorManager.getOrientation(r, o)
                    publish(((Math.toDegrees(o[0].toDouble()) + 360) % 360).toFloat())
                }
            }
            override fun onAccuracyChanged(s: Sensor, a: Int) { if (s.type == Sensor.TYPE_MAGNETIC_FIELD || s.type == Sensor.TYPE_ROTATION_VECTOR) accuracy = a }
        }
        fun register() {
            if (rotation != null) sm.registerListener(listener, rotation, SensorManager.SENSOR_DELAY_UI)
            else if (accel != null) sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
            // With a rotation sensor the magnetometer only reports calibration, so it runs at the slow rate.
            if (mag != null) sm.registerListener(listener, mag, if (rotation != null) SensorManager.SENSOR_DELAY_NORMAL else SensorManager.SENSOR_DELAY_UI)
            else if (rotation == null) hasSensor = 0
        }
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> register()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> sm.unregisterListener(listener)
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); sm.unregisterListener(listener) }
    }

    // The dial follows with a spring. Sensor readings come about 60 times a second: they only move this
    // animation and turn the dial's layer; the screen itself redraws only when the shown degree changes.
    val dial = remember { Animatable(0f) }
    LaunchedEffect(Unit) { snapshotFlow { unwrapped }.collectLatest { dial.animateTo(it, spring(stiffness = 200f)) } }
    val deg by remember { derivedStateOf { azimuth.roundToInt() % 360 } }
    val cardinal by remember { derivedStateOf { CARDINALS[((azimuth + 22.5f) / 45f).toInt() % 8] } }

    val cs = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = cs.background) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp).fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text("$deg°", fontSize = 64.sp, fontWeight = FontWeight.Light)
            Text(cardinal, fontSize = 28.sp, color = cs.primary, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(24.dp))
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                Canvas(Modifier.matchParentSize()) {
                    val radius = size.minDimension / 2 * 0.92f
                    drawCircle(cs.surfaceContainerHigh, radius)
                    drawCircle(cs.primary.copy(alpha = 0.5f), radius, style = Stroke(3.dp.toPx()))
                }
                // The dial: drawn once per size, then only its layer turns.
                Spacer(Modifier.matchParentSize().graphicsLayer { rotationZ = dial.value }.drawWithCache {
                    val c = Offset(size.width / 2, size.height / 2)
                    val radius = size.minDimension / 2 * 0.92f
                    val paint = android.graphics.Paint().apply {
                        isAntiAlias = true; textSize = 22.sp.toPx(); textAlign = android.graphics.Paint.Align.CENTER
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                    }
                    val ticks = (0 until 360 step 5).map { i ->
                        val a = Math.toRadians(i.toDouble() - 90)
                        val len = if (i % 30 == 0) 18.dp.toPx() else 8.dp.toPx()
                        Triple(i, Offset(c.x + (radius - len) * cos(a).toFloat(), c.y + (radius - len) * sin(a).toFloat()),
                            Offset(c.x + radius * cos(a).toFloat(), c.y + radius * sin(a).toFloat()))
                    }
                    onDrawBehind {
                        ticks.forEach { (i, inner, outer) ->
                            drawLine(if (i == 0) Color(0xFFD32F2F) else cs.onSurface.copy(alpha = 0.6f), inner, outer, if (i % 30 == 0) 3f else 1.5f)
                        }
                        listOf("N" to 0, "E" to 90, "S" to 180, "W" to 270).forEach { (t, d) ->
                            val a = Math.toRadians(d.toDouble() - 90)
                            val rr = radius - 40.dp.toPx()
                            paint.color = (if (t == "N") Color(0xFFD32F2F) else cs.onSurface).toArgb()
                            drawContext.canvas.nativeCanvas.drawText(t, c.x + rr * cos(a).toFloat(), c.y + rr * sin(a).toFloat() + paint.textSize / 3, paint)
                        }
                    }
                })
                // Fixed needle pointing to the top of the phone.
                Spacer(Modifier.matchParentSize().drawWithCache {
                    val c = Offset(size.width / 2, size.height / 2)
                    val radius = size.minDimension / 2 * 0.92f
                    val n = Path().apply {
                        moveTo(c.x, c.y - radius * 0.55f); lineTo(c.x + 14.dp.toPx(), c.y); lineTo(c.x - 14.dp.toPx(), c.y); close()
                    }
                    val south = Path().apply {
                        moveTo(c.x, c.y + radius * 0.55f); lineTo(c.x + 14.dp.toPx(), c.y); lineTo(c.x - 14.dp.toPx(), c.y); close()
                    }
                    onDrawBehind {
                        drawPath(n, Color(0xFFD32F2F)); drawPath(south, cs.onSurface.copy(alpha = 0.35f))
                        drawCircle(cs.surface, 6.dp.toPx(), c)
                    }
                })
            }
            Spacer(Modifier.height(24.dp))
            if (hasSensor == 0) {
                Info("This phone has no magnetic sensor.")
            } else if (accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                Info("Low accuracy. Calibrate by moving the phone in a figure-8 a few times, away from metal and magnets.")
            } else {
                Text("Magnetic north · hold the phone flat", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Info(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Text(text, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}
