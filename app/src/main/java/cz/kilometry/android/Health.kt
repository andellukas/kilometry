package cz.kilometry.android

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager

/** Co je potřeba ke spolehlivému běhu. Pořadí = pořadí, ve kterém je uživatel provede. */
enum class Requirement(val blocking: Boolean, val title: String, val action: String) {
    LOCATION(true, "Povolte přístup k poloze", "Povolit polohu"),
    BACKGROUND_LOCATION(true, "Povolte polohu „Vždy“, aby se jízdy zaznamenaly i se zamčeným telefonem", "Povolit vždy"),
    NOTIFICATIONS(false, "Povolte oznámení – jinak se nedozvíte o jízdách k potvrzení", "Povolit oznámení"),
    BATTERY(true, "Vypněte optimalizaci baterie pro tuto aplikaci, jinak ji systém může ukončit", "Vypnout optimalizaci"),
    GPS_OFF(true, "Polohové služby v telefonu jsou vypnuté", "Zapnout polohu"),
    EXACT_ALARM(false, "Povolte přesné budíky, aby report odešel přesně v 7:00", "Povolit"),
    EMAIL(false, "Nastavte odesílání měsíčního reportu zaměstnavateli", "Nastavit"),
}

object Health {
    fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun hasLocation(c: Context) = has(c, Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasBackgroundLocation(c: Context) =
        Build.VERSION.SDK_INT < 29 || has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    fun canTrack(c: Context) = hasLocation(c) && hasBackgroundLocation(c)

    fun gpsEnabled(c: Context) =
        c.getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER)

    fun batteryExempt(c: Context) =
        c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

    fun exactAlarms(c: Context) =
        Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun notificationsAllowed(c: Context) =
        Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS)

    fun hasMotionSensor(c: Context) =
        c.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) != null

    fun missing(c: Context): List<Requirement> {
        val app = App.get(c)
        val out = ArrayList<Requirement>()
        if (!hasLocation(c)) out += Requirement.LOCATION
        else if (!hasBackgroundLocation(c)) out += Requirement.BACKGROUND_LOCATION
        if (!notificationsAllowed(c)) out += Requirement.NOTIFICATIONS
        if (!batteryExempt(c)) out += Requirement.BATTERY
        if (!gpsEnabled(c)) out += Requirement.GPS_OFF
        if (!exactAlarms(c)) out += Requirement.EXACT_ALARM
        if (Settings.smtpConfig(app.store) == null) out += Requirement.EMAIL
        return out
    }
}
