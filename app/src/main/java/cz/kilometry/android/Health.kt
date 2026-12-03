package cz.kilometry.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager

/**
 * Kroky prvního nastavení, popsané tak, aby jim rozuměl každý.
 * (Přesné budíky se po uživateli nechtějí – report odejde i bez nich, nejvýš o pár minut později.)
 */
enum class Requirement(val title: String, val text: String, val action: String) {
    LOCATION(
        "Poloha", "Aplikace potřebuje vědět, kde jste, aby mohla počítat kilometry.", "Povolit polohu",
    ),
    BACKGROUND_LOCATION(
        "Poloha i v kapse", "Aby to fungovalo, i když je telefon zamčený. Na další obrazovce vyberte „Povolit vždy“.", "Povolit vždy",
    ),
    NOTIFICATIONS(
        "Upozornění", "Po jízdě se vás zeptáme, jestli byla pracovní. Stačí jedno klepnutí.", "Povolit upozornění",
    ),
    BATTERY(
        "Běh na pozadí", "Aby telefon aplikaci kvůli šetření baterie nevypínal.", "Povolit běh na pozadí",
    ),
    GPS_OFF(
        "Poloha v telefonu je vypnutá", "Zapněte polohu (GPS), jinak se jízdy nezapisují.", "Zapnout polohu",
    ),
    EMAIL(
        "Komu posílat přehled", "Ještě není nastaveno, kam se má každý měsíc poslat přehled kilometrů.", "Nastavit",
    ),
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

    fun notificationsAllowed(c: Context) =
        Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS)

    fun hasMotionSensor(c: Context) =
        c.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) != null

    /** Kroky průvodce prvním nastavením a zda jsou hotové. */
    fun setupSteps(c: Context): List<Pair<Requirement, Boolean>> = buildList {
        add(Requirement.LOCATION to hasLocation(c))
        if (Build.VERSION.SDK_INT >= 29) add(Requirement.BACKGROUND_LOCATION to hasBackgroundLocation(c))
        if (Build.VERSION.SDK_INT >= 33) add(Requirement.NOTIFICATIONS to notificationsAllowed(c))
        add(Requirement.BATTERY to batteryExempt(c))
    }

    fun emailMissing(c: Context) = Settings.smtpConfig(App.get(c).store) == null
}
