package app.calwidget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread

/** Sport widget setup: Health Connect access, demo data, and foreground refresh (opened by a tap on the widget). */
class SportActivity : Activity() {
    private val contract = PermissionController.createRequestPermissionResultContract()
    private lateinit var root: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        status = TextView(this).apply { textSize = 14f; setTextIsSelectable(true) }
        root.addView(status)
        setContentView(root)
        setFinishOnTouchOutside(false) // a stray tap must not close it mid-setup

        // show (once) the trace of the last crash, selectable so it can be copied and sent
        App.crashFile(this).takeIf { it.exists() }?.let { f ->
            root.addView(TextView(this).apply {
                text = "Erreur précédente (appui long pour copier) :\n" + f.readText()
                textSize = 10f
                setTextIsSelectable(true)
            }, 0)
            f.delete()
        }

        when {
            // Health Connect's "why does this app need access" links
            intent.action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" || intent.action == "android.intent.action.VIEW_PERMISSION_USAGE" ->
                status.text = "Le widget Sport lit tes séances, ta fréquence cardiaque, tes distances et ton dénivelé " +
                    "pour les afficher sur l'écran d'accueil. Ces données restent sur le téléphone."
            !Health.available(this) ->
                status.text = "Health Connect n'est pas disponible sur ce téléphone. Mets à jour Android ou installe Health Connect depuis le Play Store."
            intent.action == REFRESH && Health.connected(this) -> refresh(closeAfter = true)
            Health.connected(this) -> showConnected()
            else -> {
                status.text = "1. Dans Garmin Connect : Paramètres › Health Connect (ou Applis connectées), " +
                    "active le partage des activités et de la fréquence cardiaque.\n" +
                    "2. Autorise ensuite le widget à lire ces données."
                button("Autoriser l'accès") { startActivityForResult(contract.createIntent(this, Health.PERMISSIONS), 1) }
                button("Essayer avec des données fictives") {
                    Health.demo(this)
                    SportWidget.render(this)
                    finish()
                }
                // access may already have been granted from the Health Connect settings: then no button is needed
                thread {
                    val granted = runCatching {
                        runBlocking { HealthConnectClient.getOrCreate(this@SportActivity).permissionController.getGrantedPermissions() }
                    }.getOrDefault(emptySet())
                    if (Health.PERMISSIONS.first() in granted) runOnUiThread { onGranted() }
                }
            }
        }
    }

    @Deprecated("Plain Activity result API, to avoid pulling androidx.activity in")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val granted = contract.parseResult(resultCode, data)
        if (granted.isEmpty()) {
            status.text = "Accès refusé. Tu peux réessayer, ou l'autoriser dans Health Connect › Autorisations des applis."
            return
        }
        onGranted()
    }

    private fun onGranted() {
        if (isFinishing) return
        Health.enable(this)
        root.removeAllViews()
        root.addView(status)
        refresh(closeAfter = false)
    }

    private fun showConnected() {
        status.text = if (Health.isDemo(this)) "Le widget affiche des données fictives."
        else "Le widget lit tes séances depuis Health Connect et vérifie s'il y en a de nouvelles à chaque réveil du téléphone (et toutes les 5 min écran allumé)." +
            (Health.bgError(this)?.let {
                "\n\n⚠ L'actualisation automatique a échoué : $it\nDans Santé Connect › Calendrier, active « Accéder aux données en arrière-plan »."
            } ?: "")
        button("Actualiser") { refresh(closeAfter = true) }
        button(if (Health.isDemo(this)) "Quitter le mode démo" else "Déconnecter") {
            Health.disconnect(this)
            SportWidget.render(this)
            finish()
        }
    }

    private fun refresh(closeAfter: Boolean) {
        status.text = "Lecture de Health Connect…"
        thread {
            val msg = try {
                Health.sync(this)
                SportWidget.scheduleSync(this) // (re)starts the polling chain, e.g. after a reboot
                null
            } catch (e: Throwable) {
                "Lecture impossible :\n" + e.stackTraceToString().take(800)
            }
            SportWidget.render(this)
            runOnUiThread {
                if (msg == null && closeAfter) finish() else status.text = msg ?: "Widget Sport à jour ✓"
            }
        }
    }

    private fun button(label: String, onClick: () -> Unit) =
        root.addView(Button(this).apply { text = label; setOnClickListener { onClick() } })

    companion object {
        const val REFRESH = "app.calwidget.SPORT_REFRESH"
    }
}
