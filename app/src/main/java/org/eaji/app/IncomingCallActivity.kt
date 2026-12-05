package org.eaji.app

import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.lang.ref.WeakReference

/** Écran d'appel entrant plein écran, affiché même quand le téléphone est verrouillé. */
class IncomingCallActivity : AppCompatActivity() {

    companion object {
        private var showing: WeakReference<IncomingCallActivity>? = null
        fun closeIfShowing(callId: String) {
            showing?.get()?.let { a -> if (a.callId == null || a.callId == callId) a.runOnUiThread { a.finish() } }
        }
    }

    private var callId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true); setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* le bouton retour ne refuse pas l'appel */ }
        })

        val c = CallRingService.current
        if (c == null) { finish(); return }
        callId = c.id
        showing = WeakReference(this)
        setContentView(buildUi(c))
    }

    override fun onResume() {
        super.onResume()
        CallRingService.ensureRinging()
    }

    override fun onDestroy() {
        if (showing?.get() === this) showing = null
        super.onDestroy()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun buildUi(c: CallRingService.Call): LinearLayout {
        val name = c.callerName.ifEmpty { getString(R.string.someone) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(getColor(R.color.eaji_dark))
            setPadding(dp(24), dp(72), dp(24), dp(56))
        }
        root.addView(TextView(this).apply {
            text = getString(if (c.isVideo) R.string.incoming_video else R.string.incoming_audio)
            setTextColor(Color.parseColor("#B8C7D9")); textSize = 16f; gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = name.take(1).uppercase()
            setTextColor(Color.WHITE); textSize = 54f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(R.color.eaji_blue)) }
        }, LinearLayout.LayoutParams(dp(132), dp(132)).apply { topMargin = dp(40) })
        root.addView(TextView(this).apply {
            text = name; setTextColor(Color.WHITE); textSize = 28f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
        root.addView(TextView(this).apply { text = "Eaji"; setTextColor(Color.parseColor("#8FA3B8")); textSize = 15f; gravity = Gravity.CENTER })

        // espace
        root.addView(android.view.View(this), LinearLayout.LayoutParams(1, 0, 1f))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(roundButton("✕", R.color.eaji_red, getString(R.string.decline)) {
            CallActionReceiver.decline(applicationContext, c.id); finish()
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(roundButton("✆", R.color.eaji_green, getString(R.string.answer)) { answer(c) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return root
    }

    private fun roundButton(symbol: String, color: Int, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(TextView(context).apply {
                text = symbol; setTextColor(Color.WHITE); textSize = 30f; gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(color)) }
                contentDescription = label
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(dp(76), dp(76)))
            addView(TextView(context).apply { text = label; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0) })
        }

    private fun answer(c: CallRingService.Call) {
        // Téléphone verrouillé : Android demande le code/empreinte, puis Eaji s'ouvre et décroche.
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, null)
        }
        startActivity(CallRingService.answerActivityIntent(this, c))
        finish()
    }
}
