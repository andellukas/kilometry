package cz.kilometry.core

import java.time.LocalDate
import java.time.MonthDay

/**
 * Pozdrav na hlavní obrazovce a přání k svátku a narozeninám – čistá logika bez Androidu,
 * aby se dala otestovat. Vše se vejde na jeden řádek.
 *
 * Běžně: „Zdar, Honzo 🚐“. Na svátek: „Všechno nejlepší, Honzo 🎂“.
 * Na narozeniny: „Všechno nejlepší k 46. narozeninám, Honzo 🎉“.
 */
object Celebrations {

    private const val VAN = "🚐"      // 🚐 dodávka
    private const val CAKE = "🎂"     // 🎂 dort (svátek)
    private const val PARTY = "🎉"    // 🎉 (narozeniny)

    /** Jméno v 5. pádu (oslovení). Rozšiřitelné; neznámé jméno se nechá beze změny. */
    private val VOCATIVE = mapOf(
        "Jan" to "Honzo", "Honza" to "Honzo", "Petr" to "Petře", "Pavel" to "Pavle", "Tomáš" to "Tomáši",
        "Lukáš" to "Lukáši", "Martin" to "Martine", "Jakub" to "Kubo", "Josef" to "Pepo", "Jiří" to "Jirko",
        "Michal" to "Michale", "David" to "Davide", "Ondřej" to "Ondro", "Karel" to "Karle", "Milan" to "Milane",
        "Václav" to "Václave", "Roman" to "Romane", "Zdeněk" to "Zdeňku", "Marek" to "Marku", "Filip" to "Filipe",
        "Radek" to "Radku", "Daniel" to "Dane", "Vojtěch" to "Vojto", "Adam" to "Adame", "Miroslav" to "Mirku",
    )

    /**
     * Den svátku podle křestního jména (český kalendář). Jen ověřená jména – neznámé jméno svátek nemá,
     * aby přání nepřišlo ve špatný den.
     */
    private val NAME_DAYS = mapOf(
        "Jan" to MonthDay.of(6, 24), "Honza" to MonthDay.of(6, 24),
    )

    fun firstName(fullName: String): String = fullName.trim().substringBefore(' ')

    fun vocative(fullName: String): String? = VOCATIVE[firstName(fullName)]

    private fun address(fullName: String): String {
        val v = vocative(fullName) ?: firstName(fullName)
        return if (v.isBlank()) "" else ", $v"
    }

    fun isBirthday(birthday: LocalDate?, today: LocalDate): Boolean =
        birthday != null && birthday.dayOfMonth == today.dayOfMonth && birthday.monthValue == today.monthValue

    fun isNameDay(fullName: String, today: LocalDate): Boolean =
        NAME_DAYS[firstName(fullName)] == MonthDay.of(today.monthValue, today.dayOfMonth)

    /** Věk, kterého člověk dosáhne v den narozenin daného roku. */
    fun age(birthday: LocalDate, today: LocalDate): Int = today.year - birthday.year

    /** Pozdrav do záhlaví (vždy na jeden řádek, s emoji). */
    fun greeting(fullName: String, today: LocalDate, birthday: LocalDate?): String {
        val a = address(fullName)
        return when {
            isBirthday(birthday, today) -> "Všechno nejlepší k ${age(birthday!!, today)}. narozeninám$a $PARTY"
            isNameDay(fullName, today) -> "Všechno nejlepší$a $CAKE"
            else -> "Zdar$a $VAN"
        }
    }

    /** Přání jako oznámení (druhá osoba – je to Honzův telefon), nebo null, když dnes není co slavit. */
    data class Wish(val kind: Kind, val title: String, val text: String) {
        enum class Kind { BIRTHDAY, NAMEDAY }
    }

    fun wish(fullName: String, today: LocalDate, birthday: LocalDate?): Wish? {
        val a = address(fullName)
        return when {
            isBirthday(birthday, today) ->
                Wish(Wish.Kind.BIRTHDAY, "Všechno nejlepší k ${age(birthday!!, today)}. narozeninám$a! $PARTY", "Hodně zdraví a ať to na stavbách jde od ruky.")
            isNameDay(fullName, today) ->
                Wish(Wish.Kind.NAMEDAY, "Všechno nejlepší k svátku$a! $CAKE", "Dnes slavíš svátek.")
            else -> null
        }
    }
}
