package com.example.myapplication2

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class AlertActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlertDialog.Builder(this)
            .setTitle("护眼提醒")
            .setMessage("您与屏幕距离过近。请稍微后退以保护眼睛。")
            .setCancelable(true)
            .setPositiveButton("知道了") { d, _ ->
                d.dismiss(); finish()
            }
            .show()
    }
}
