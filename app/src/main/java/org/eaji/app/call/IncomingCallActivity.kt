package org.eaji.app.call

import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.eaji.app.R
import java.lang.ref.WeakReference

/** Écran d'appel plein écran (téléphone verrouillé compris) : nom de l'appelant, Répondre, Refuser. */
class IncomingCallActivity : AppCompatActivity() {
    companion object {
        private var open: WeakReference<IncomingCallActivity>? = null
        fun closeIfOpen() { open?.get()?.let { a -> a.runOnUiThread { a.finish() } } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open = WeakReference(this)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) } else { oldLockFlags() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val d = RingingService.currentCall ?: run { finish(); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(48, 48, 48, 48) }
        box.addView(ImageView(this).apply { setImageResource(R.drawable.splash_logo) }, LinearLayout.LayoutParams(320, 320))
        box.addView(TextView(this).apply { text = d["callerName"] ?: "Eaji"; textSize = 30f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(0, 40, 0, 8) })
        box.addView(TextView(this).apply { text = if (d["callKind"] == "video") "🎥 Appel vidéo Eaji" else "📞 Appel audio Eaji"; textSize = 18f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 160, 0, 0) }
        row.addView(Button(this).apply { text = getString(R.string.refuser); setBackgroundColor(Color.parseColor("#D93025")); setTextColor(Color.WHITE)
            setOnClickListener { CallActionReceiver.decline(this@IncomingCallActivity); finish() } }, LinearLayout.LayoutParams(0, 180, 1f).apply { marginEnd = 40 })
        row.addView(Button(this).apply { text = getString(R.string.repondre); setBackgroundColor(Color.parseColor("#1E8E3E")); setTextColor(Color.WHITE)
            setOnClickListener {
                // Déverrouillage demandé seulement pour répondre (comme WhatsApp)
                if (Build.VERSION.SDK_INT >= 26) getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this@IncomingCallActivity, null)
                CallActionReceiver.answer(this@IncomingCallActivity); finish()
            } }, LinearLayout.LayoutParams(0, 180, 1f))
        box.addView(row)
        setContentView(box)
    }

    @Suppress("DEPRECATION")
    private fun oldLockFlags() {
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    }

    override fun onDestroy() { if (open?.get() === this) open = null; super.onDestroy() }
}
