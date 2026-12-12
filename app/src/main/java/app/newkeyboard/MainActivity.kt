package app.newkeyboard

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Burg Board app interface. Sections: Setup, Languages, GIF,
 * Updates, Support. The layouts URL is hardcoded — users never
 * paste anything.
 */
class MainActivity : Activity() {

    companion object {
        // Hardcoded. Language packs always come from here.
        const val LAYOUTS_URL =
            "https://raw.githubusercontent.com/a1cva1/burg-board/main/layouts"
        const val VERSION_URL =
            "https://raw.githubusercontent.com/a1cva1/burg-board/main/version.json"
        const val REPO_URL = "https://github.com/a1cva1/burg-board"
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.WHITE)
        }
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(8), 0, dp(8)) }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#202124"))
        setPadding(0, 0, 0, dp(8))
    }

    private fun body(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.parseColor("#5F6368"))
        setPadding(0, 0, 0, dp(10))
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(54)
            ).apply { setMargins(0, dp(4), 0, dp(4)) }
            setOnClickListener { onClick() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Crash.install(this)
        val prefs = getSharedPreferences(Layouts.PREFS, MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F1F3F4"))
            setPadding(dp(18), dp(28), dp(18), dp(28))
        }

        root.addView(TextView(this).apply {
            text = "Burg Board"
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#202124"))
        })
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        root.addView(body("Full-feature keyboard. Version $versionName. " +
            "English is built in; other languages download below."))

        status = TextView(this).apply {
            text = ""
            textSize = 15f
            setTextColor(Color.parseColor("#1A73E8"))
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(status)

        // ---------- Setup ----------
        val setup = card()
        setup.addView(sectionTitle("Setup"))
        setup.addView(actionButton("1. Enable keyboard") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        setup.addView(actionButton("2. Choose keyboard") {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        })
        setup.addView(actionButton("Allow microphone (voice typing)") {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
        })
        root.addView(setup)

        // ---------- Languages ----------
        val languages = card()
        languages.addView(sectionTitle("Languages"))
        val installed = Layouts.installedPacks(this).joinToString { it.name }
            .ifEmpty { "none yet" }
        languages.addView(body(
            "Downloaded packs: $installed\n" +
                "Packs download straight from GitHub — nothing to paste."
        ))
        fun downloadPack(file: String, label: String) {
            status.text = "Downloading $label…"
            Thread {
                val message = Layouts.download(this, "$LAYOUTS_URL/$file")
                handler.post {
                    status.text = message
                    recreate()
                }
            }.start()
        }
        languages.addView(actionButton("Download Bangla (জাতীয়) pack") {
            downloadPack("bn-jatiya.json", "Bangla জাতীয়")
        })
        languages.addView(actionButton("Download Bangla (Avro) pack") {
            downloadPack("bn-avro.json", "Bangla Avro")
        })
        languages.addView(actionButton("Use downloaded pack (globe key switches)") {
            val pack = Layouts.installedPacks(this).firstOrNull()
            if (pack == null) {
                status.text = "No pack downloaded yet."
            } else {
                Layouts.setActivePack(this, pack.id)
                status.text = "Active pack: ${pack.name}. " +
                    "On the keyboard, open the menu and tap the globe."
            }
        })
        root.addView(languages)

        // ---------- GIF ----------
        val gif = card()
        gif.addView(sectionTitle("GIF search (Tenor)"))
        gif.addView(body("GIF search uses Tenor, like Gboard. " +
            "Paste your free Tenor API key once."))
        val tenorInput = EditText(this).apply {
            hint = "Tenor API key"
            setText(prefs.getString(Layouts.KEY_TENOR_KEY, ""))
            textSize = 15f
        }
        gif.addView(tenorInput)
        gif.addView(actionButton("Save Tenor API key") {
            prefs.edit().putString(
                Layouts.KEY_TENOR_KEY, tenorInput.text.toString().trim()
            ).apply()
            status.text = "Tenor key saved. GIF search is in the emoji section."
        })
        root.addView(gif)

        // ---------- Updates ----------
        val updates = card()
        updates.addView(sectionTitle("Updates"))
        updates.addView(body("Check GitHub for a newer Burg Board build."))
        updates.addView(actionButton("Check for updates") { checkForUpdates() })
        root.addView(updates)

        // ---------- Support ----------
        val support = card()
        support.addView(sectionTitle("Support"))
        val crash = Crash.lastCrash(this)
        support.addView(body(
            if (crash == null) "No crashes recorded. Found a bug? Report it below."
            else "A crash was recorded. Copy it and attach it to your bug report."
        ))
        if (crash != null) {
            support.addView(actionButton("Copy last crash report") {
                val clipboard =
                    getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("crash", crash))
                status.text = "Crash report copied. Paste it into the bug report."
            })
            support.addView(actionButton("Clear crash report") {
                Crash.clear(this)
                recreate()
            })
        }
        support.addView(actionButton("Report a bug (GitHub)") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$REPO_URL/issues/new")))
        })
        root.addView(support)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun checkForUpdates() {
        status.text = "Checking for updates…"
        Thread {
            val message = try {
                val connection = URL(VERSION_URL).openConnection() as HttpsURLConnection
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                val text = connection.inputStream.bufferedReader().readText()
                val remote = JSONObject(text)
                val remoteCode = remote.optInt("versionCode", 0)
                val remoteName = remote.optString("versionName", "?")
                val localCode = packageManager
                    .getPackageInfo(packageName, 0).longVersionCode.toInt()
                if (remoteCode > localCode) {
                    "Update available: version $remoteName. " +
                        "Open $REPO_URL/actions and install the newest APK."
                } else {
                    "You are on the latest version."
                }
            } catch (e: Exception) {
                "Update check failed. Check internet and try again."
            }
            handler.post { status.text = message }
        }.start()
    }
}
