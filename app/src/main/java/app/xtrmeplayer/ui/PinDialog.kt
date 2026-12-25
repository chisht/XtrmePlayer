package app.xtrmeplayer.ui

import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import app.xtrmeplayer.data.ParentalPin

private fun AppCompatActivity.askNumber(title: String, done: (String) -> Unit) {
    val field = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        isSingleLine = true
    }
    AlertDialog.Builder(this).setTitle(title).setView(field)
        .setPositiveButton("OK") { _, _ -> done(field.text.toString()) }
        .setNegativeButton("Cancel", null).show()
    field.requestFocus()
}

/** Runs [allowed] once the PIN has been typed, or straight away when none is set. */
fun AppCompatActivity.requirePin(allowed: () -> Unit) {
    val pin = ParentalPin(this)
    if (!pin.isSet) { allowed(); return }
    askNumber("Parental PIN") { typed ->
        if (pin.check(typed)) allowed()
        else Toast.makeText(this, if (pin.lockedFor() > 0) "Too many wrong PINs. Try again in a minute." else "Wrong PIN", Toast.LENGTH_LONG).show()
    }
}

/** Sets a PIN, or changes or removes the one there is (after asking for it). */
fun AppCompatActivity.managePin(changed: () -> Unit) {
    val pin = ParentalPin(this)
    fun choosePin() = askNumber("New PIN (4 to 8 digits)") { first ->
        if (!ParentalPin.isValid(first)) { Toast.makeText(this, "A PIN is 4 to 8 digits", Toast.LENGTH_LONG).show(); return@askNumber }
        askNumber("Type it again") { second ->
            if (first == second) { pin.set(first); changed() } else Toast.makeText(this, "The two PINs are different", Toast.LENGTH_LONG).show()
        }
    }
    if (!pin.isSet) { choosePin(); return }
    requirePin {
        showOptions(this, "Parental PIN", listOf(Option("Change the PIN") { choosePin() }, Option("Remove the PIN") { pin.clear(); changed() }), withSettings = false)
    }
}
