package app.calwidget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

/** Connects the sport widget to Strava, and receives the OAuth redirect calwidget://localhost?code=… */
class StravaActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val status = TextView(this).apply { textSize = 14f }
        root.addView(status)
        setContentView(root)

        val redirect = intent.data
        when {
            redirect != null -> {
                val code = redirect.getQueryParameter("code")
                if (code == null) {
                    status.text = "Connexion refusée par Strava."
                    return
                }
                status.text = "Connexion à Strava…"
                thread {
                    val msg = try {
                        Strava.exchange(this, code)
                        Strava.sync(this)
                        "Connecté à Strava ✓\nLe widget Sport est à jour."
                    } catch (e: Exception) {
                        "Échec de la connexion : ${e.message}\nVérifie l'ID client et le secret."
                    }
                    SportWidget.render(this)
                    runOnUiThread { status.text = msg }
                }
            }
            Strava.connected(this) -> {
                status.text = "Connecté à Strava" + Strava.athlete(this).let { if (it.isEmpty()) "" else " ($it)" } + "."
                root.addView(Button(this).apply {
                    text = "Déconnecter"
                    setOnClickListener {
                        Strava.disconnect(this@StravaActivity)
                        SportWidget.render(this@StravaActivity)
                        finish()
                    }
                })
            }
            else -> {
                status.text = "1. Sur strava.com/settings/api, crée une application. " +
                    "Mets « localhost » comme domaine de rappel (Authorization Callback Domain).\n" +
                    "2. Copie ici l'ID client et le secret client, puis connecte-toi."
                val id = EditText(this).apply {
                    hint = "ID client"
                    inputType = InputType.TYPE_CLASS_NUMBER
                    setText(Strava.clientId(this@StravaActivity))
                }
                val secret = EditText(this).apply {
                    hint = "Secret client"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                root.addView(id)
                root.addView(secret)
                root.addView(Button(this).apply {
                    text = "Connecter Strava"
                    setOnClickListener {
                        if (id.text.isBlank() || secret.text.isBlank()) return@setOnClickListener
                        Strava.saveClient(this@StravaActivity, id.text.toString(), secret.text.toString())
                        startActivity(Intent(Intent.ACTION_VIEW, Strava.authUrl(this@StravaActivity)))
                        // the redirect opens a fresh instance of this screen
                        finish()
                    }
                })
                root.addView(Button(this).apply {
                    text = "Essayer avec des données fictives"
                    setOnClickListener {
                        Strava.demo(this@StravaActivity)
                        SportWidget.render(this@StravaActivity)
                        finish()
                    }
                })
            }
        }
    }
}
