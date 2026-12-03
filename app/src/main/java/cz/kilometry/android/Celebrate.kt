package cz.kilometry.android

import android.content.Context
import cz.kilometry.core.Celebrations
import java.time.LocalDate

/**
 * Přání k svátku a narozeninám jako oznámení. Spouští se z hodinové kontroly, po startu telefonu
 * a při otevření aplikace. Pošle se jen jednou za rok a jen v rozumnou denní dobu.
 */
object Celebrate {

    fun check(c: Context, today: LocalDate = LocalDate.now(), hour: Int = java.time.LocalTime.now().hour, force: Boolean = false) {
        val app = App.get(c.applicationContext)
        app.io.execute {
            val name = app.store.get(cz.kilometry.core.Keys.EMPLOYEE) ?: Settings.DEFAULT_EMPLOYEE
            val wish = Celebrations.wish(name, today, Settings.birthday()) ?: return@execute
            // jen jednou za rok (klíč podle druhu + roku) a jen přes den, ať nebudí v noci
            val key = "wished_${wish.kind.name}"
            val stamp = "${today.year}"
            if (!force) {
                if (app.store.get(key) == stamp) return@execute
                if (hour !in 7..20) return@execute
            }
            app.store.put(key, stamp)
            Notifications.celebrate(c, wish)
        }
    }
}
