package town.aly.kirakira

import android.app.Activity
import android.os.Bundle
import android.view.Display
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE

/** Black backdrop behind Home's presentation when Android opens Recents on the main screen. */
class SecondaryHome : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (display.displayId == Display.DEFAULT_DISPLAY) {
            finish()
            return
        }
        // A stray touch must not move controller focus away from the task switcher.
        window.addFlags(FLAG_NOT_TOUCHABLE)
        Home.immersive(window)
    }
}
