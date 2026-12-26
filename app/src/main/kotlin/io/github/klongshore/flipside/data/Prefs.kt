package io.github.klongshore.flipside.data

import android.content.Context
import android.content.SharedPreferences
import io.github.klongshore.flipside.core.ipp.PrinterAddress
import io.github.klongshore.flipside.core.layout.*
import io.github.klongshore.flipside.core.print.SendOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SavedPrinter(val host: String, val name: String, val port: Int = 631, val path: String = "/ipp/print", val canonPortOffset: Int = 0) {
    val address get() = PrinterAddress(host, port, path, canonPortOffset)
}

enum class BackTurn(val label: String, val value: Boolean?) {
    AUTOMATIC("As the printer asks", null), ALWAYS("Always turn", true), NEVER("Never turn", false)
}

/** Everything in Settings. The defaults are the cautious choices for an MX920. */
data class AppSettings(
    val printer: SavedPrinter? = null,
    val print: PrintSettings = PrintSettings(duplex = Duplex.LONG_EDGE),
    val photoType: PaperType = PaperType.PLUS_GLOSSY_II,
    val pagesPerJob: Int = 2,
    val backTurn: BackTurn = BackTurn.AUTOMATIC,
    val chooseCassette: Boolean = true,
    val flipLastFirst: Boolean = true,
    val flipOpposite: Boolean = false,
    val reconnectBetweenPages: Boolean = true,
    val europeanTanks: Boolean = false,
    val twoSidedTested: Boolean = false,
) {
    val send get() = SendOptions(pagesPerJob, backTurn.value, chooseCassette)
}

class Prefs(context: Context) {
    private val store: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = state.asStateFlow()
    val now get() = state.value

    @Synchronized
    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(state.value)
        state.value = next
        save(next)
    }

    private inline fun <reified T : Enum<T>> enum(key: String, default: T): T =
        store.getString(key, null)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            printer = store.getString("host", null)?.let {
                SavedPrinter(it, store.getString("name", null) ?: it, store.getInt("port", 631), store.getString("path", null) ?: "/ipp/print", store.getInt("offset", 0))
            },
            print = PrintSettings(
                paper = enum("paper", d.print.paper), type = enum("type", d.print.type), duplex = enum("duplex", d.print.duplex),
                color = store.getBoolean("color", true), quality = enum("quality", d.print.quality),
                guidedFlip = store.getBoolean("guidedFlip", false),
            ).checked().first,
            photoType = enum("photoType", d.photoType),
            pagesPerJob = store.getInt("pagesPerJob", d.pagesPerJob),
            backTurn = enum("backTurn", d.backTurn),
            chooseCassette = store.getBoolean("chooseCassette", d.chooseCassette),
            flipLastFirst = store.getBoolean("flipLastFirst", d.flipLastFirst),
            flipOpposite = store.getBoolean("flipOpposite", d.flipOpposite),
            reconnectBetweenPages = store.getBoolean("reconnect", d.reconnectBetweenPages),
            europeanTanks = store.getBoolean("europeanTanks", d.europeanTanks),
            twoSidedTested = store.getBoolean("twoSidedTested", d.twoSidedTested),
        )
    }

    private fun save(s: AppSettings) = store.edit().apply {
        val p = s.printer
        if (p == null) { remove("host"); remove("name") } else {
            putString("host", p.host); putString("name", p.name); putInt("port", p.port); putString("path", p.path); putInt("offset", p.canonPortOffset)
        }
        putString("paper", s.print.paper.name); putString("type", s.print.type.name); putString("duplex", s.print.duplex.name)
        putBoolean("color", s.print.color); putString("quality", s.print.quality.name); putBoolean("guidedFlip", s.print.guidedFlip)
        putString("photoType", s.photoType.name)
        putInt("pagesPerJob", s.pagesPerJob); putString("backTurn", s.backTurn.name)
        putBoolean("chooseCassette", s.chooseCassette); putBoolean("flipLastFirst", s.flipLastFirst); putBoolean("flipOpposite", s.flipOpposite)
        putBoolean("reconnect", s.reconnectBetweenPages); putBoolean("europeanTanks", s.europeanTanks); putBoolean("twoSidedTested", s.twoSidedTested)
    }.apply()
}
