package io.zer0.muse.automation.executors

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.zer0.muse.R

@SuppressLint("SetTextI18n") // The fixture asserts fixed accessibility labels.
class TeachReplayFixtureActivity : Activity() {
    var openCount = 0
        private set
    var finishCount = 0
        private set
    var missingFinish = false
    var duplicates = false
    private var page = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    fun reset() {
        page = 0
        render()
    }

    fun render() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        fun addOpen() {
            layout.addView(
                Button(this).apply {
                    id = R.id.test_teach_open
                    text = "Open checklist"
                    setOnClickListener {
                        openCount++
                        page = 1
                        render()
                    }
                },
            )
        }
        when (page) {
            0 -> {
                addOpen()
                if (duplicates) addOpen()
            }
            1 -> if (missingFinish) {
                layout.addView(TextView(this).apply { text = "Checklist is unavailable" })
            } else {
                layout.addView(
                    Button(this).apply {
                        id = R.id.test_teach_finish
                        text = "Finish checklist"
                        setOnClickListener {
                            finishCount++
                            page = 2
                            render()
                        }
                    },
                )
            }
            else -> layout.addView(TextView(this).apply { text = "Checklist finished" })
        }
        setContentView(layout)
    }
}
