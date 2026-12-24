package com.example.app

import android.os.Bundle
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {
    private var highGlow = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<RelativeLayout>(R.id.rootGreenContainer)
        val tvHola = findViewById<TextView>(R.id.tvHolaCenter)
        val tvBadge = findViewById<TextView>(R.id.tvGlowBadge)
        val btnToggle = findViewById<MaterialButton>(R.id.btnToggleGlow)

        val pulse = AlphaAnimation(0.88f, 1.0f).apply {
            duration = 1400
            repeatMode = Animation.REVERSE
            repeatCount = Animation.INFINITE
        }
        tvHola.startAnimation(pulse)

        btnToggle.setOnClickListener {
            highGlow = !highGlow
            if (highGlow) {
                root.setBackgroundResource(R.drawable.bg_green_glow)
                tvBadge.text = getString(R.string.status_glow_active)
            } else {
                root.setBackgroundColor(ContextCompat.getColor(this, R.color.green_primary))
                tvBadge.text = "VERDE SOLIDO ACTIVO"
            }
        }
    }
}
