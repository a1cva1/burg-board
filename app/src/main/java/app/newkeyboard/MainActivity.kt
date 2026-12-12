package app.newkeyboard

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val handler = Handler(Looper.getMainLooper())
        val prefs = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 64, 64, 64)
        }

        root.addView(TextView(this).apply {
            text = "Burg Board\n\nOnly English is built in. Every other language " +
                "layout (Bangla জাতীয়, even Avro) downloads from GitHub.\n"
            textSize = 18f
        })

        root.addView(Button(this).apply {
            text = "1. Enable keyboard"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        })

        root.addView(Button(this).apply {
            text = "2. Choose keyboard"
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        })

        root.addView(Button(this).apply {
            text = "Allow microphone (voice typing)"
            setOnClickListener {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
            }
        })

        val status = TextView(this).apply {
            text = "\nDownloaded packs: " +
                Layouts.installedPacks(this@MainActivity).joinToString { it.name }
                    .ifEmpty { "none yet" } +
                "\nTap a download button below to get a language pack:"
            textSize = 16f
        }
        root.addView(status)

        val urlInput = EditText(this).apply {
            hint = "Layouts folder URL"
            setText(
                prefs.getString(
                    Layouts.KEY_LAYOUT_URL,
                    "https://raw.githubusercontent.com/a1cva1/burg-board/main/layouts"
                )
            )
            textSize = 14f
        }
        root.addView(urlInput)

        fun downloadPack(file: String, label: String) {
            val base = urlInput.text.toString().trim().trimEnd('/')
            status.text = "Downloading $label…"
            Thread {
                val message = Layouts.download(this@MainActivity, "$base/$file")
                handler.post { status.text = message }
            }.start()
        }
        root.addView(Button(this).apply {
            text = "3. Download Bangla (জাতীয়) pack"
            setOnClickListener { downloadPack("bn-jatiya.json", "Bangla জাতীয়") }
        })
        root.addView(Button(this).apply {
            text = "Download Bangla (Avro) pack"
            setOnClickListener { downloadPack("bn-avro.json", "Bangla Avro") }
        })
        root.addView(Button(this).apply {
            text = "Use downloaded pack (globe key switches)"
            setOnClickListener {
                val pack = Layouts.installedPacks(this@MainActivity).firstOrNull()
                if (pack == null) {
                    status.text = "No pack downloaded yet."
                } else {
                    Layouts.setActivePack(this@MainActivity, pack.id)
                    status.text = "Active pack: ${pack.name}. Tap the globe key on the keyboard."
                }
            }
        })

        val tenorInput = EditText(this).apply {
            hint = "Tenor API key (for GIF search, free from Google Cloud)"
            setText(prefs.getString(Layouts.KEY_TENOR_KEY, ""))
            textSize = 14f
        }
        root.addView(tenorInput)
        root.addView(Button(this).apply {
            text = "Save Tenor API key"
            setOnClickListener {
                prefs.edit().putString(
                    Layouts.KEY_TENOR_KEY, tenorInput.text.toString().trim()
                ).apply()
                status.text = "Tenor key saved. GIF search is in the emoji section."
            }
        })

        setContentView(root)
    }
}
