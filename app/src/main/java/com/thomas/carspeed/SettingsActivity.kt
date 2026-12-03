package com.thomas.carspeed

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar

/** 设置中心：按使用场景分组，避免录像、雷达、地图和诊断入口散落在首页。 */
class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        findViewById<android.view.View>(R.id.cardRecording).setOnClickListener {
            startActivity(Intent(this, DashcamSettingsActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardTriggers).setOnClickListener {
            startActivity(
                Intent(this, DashcamSettingsActivity::class.java)
                    .putExtra(DashcamSettingsActivity.EXTRA_SCROLL_TO_TRIGGERS, true)
            )
        }
        findViewById<android.view.View>(R.id.cardRadar).setOnClickListener {
            startActivity(Intent(this, RadarAlertSettingsActivity::class.java))
        }
        findViewById<android.view.View>(R.id.cardMaps).setOnClickListener {
            startActivity(
                Intent(this, RadarAlertSettingsActivity::class.java)
                    .putExtra(RadarAlertSettingsActivity.EXTRA_SCROLL_TO_MAP, true)
            )
        }
        findViewById<android.view.View>(R.id.cardSystem).setOnClickListener {
            startActivity(Intent(this, StatusActivity::class.java))
        }
    }
}
