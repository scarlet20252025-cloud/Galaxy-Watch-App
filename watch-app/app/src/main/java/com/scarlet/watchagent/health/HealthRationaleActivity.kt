package com.scarlet.watchagent.health

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import com.scarlet.watchagent.R

/** Health Connect permission rationale page (shown by the system if needed). */
class HealthRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TextView(this).apply {
            setPadding(36, 36, 36, 36)
            gravity = Gravity.CENTER
            textSize = 14f
            text = "小腕只在本机读取你的心率、步数、睡眠、血氧等健康数据，用来回答你的健康问题和在异常时提醒你。数据不会上传到第三方健康记忆云，你也可以随时对一个小腕说“清空记忆”或关闭健康监测。"
            setOnClickListener { finish() }
        }
        setContentView(tv)
    }
}
