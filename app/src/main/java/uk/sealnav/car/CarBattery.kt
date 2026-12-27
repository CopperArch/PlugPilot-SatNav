package uk.sealnav.car

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import uk.sealnav.data.Store

/** Reading the battery level from the car through Android Auto. Works for any make that shares it. */
object CarBattery {
    const val PERMISSION = "com.google.android.gms.permission.CAR_FUEL"

    /** True once the connected car has sent a level. */
    val live = MutableStateFlow(false)

    fun allowed(c: Context) =
        c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun shouldAsk() = Store.text("askedBattery") == null

    fun asked() = Store.put("askedBattery", "1")
}
