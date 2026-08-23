package com.droiddrop.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import kotlin.concurrent.thread

/**
 * DroidDrop MVP main screen.
 *
 * Flow: pick a folder (SAF document tree) -> press Start -> the app binds an
 * embedded HTTP server on the LAN port and shows the reachable URL -> Copy puts
 * the URL on the clipboard. The server lives only while this activity is around
 * (foreground serving); background serving is a deliberate future iteration.
 */
class MainActivity : Activity() {

    private lateinit var btnChoose: Button
    private lateinit var btnStartStop: Button
    private lateinit var btnCopy: Button
    private lateinit var txtFolder: TextView
    private lateinit var txtLanInfo: TextView
    private lateinit var txtUrl: TextView
    private lateinit var txtStatus: TextView

    private var server: HttpServer? = null
    private var selectedTree: Uri? = null

    private val prefs by lazy { getSharedPreferences("droiddrop", Context.MODE_PRIVATE) }
    private val rootUriKey = "root_tree_uri"

    private val pickFolderRequest = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnChoose = findViewById(R.id.btnChoose)
        btnStartStop = findViewById(R.id.btnStartStop)
        btnCopy = findViewById(R.id.btnCopy)
        txtFolder = findViewById(R.id.txtFolder)
        txtLanInfo = findViewById(R.id.txtLanInfo)
        txtUrl = findViewById(R.id.txtUrl)
        txtStatus = findViewById(R.id.txtStatus)

        // Restore a previously selected folder across process/activity recreation.
        selectedTree = prefs.getString(rootUriKey, null)?.let { Uri.parse(it) }
        selectedTree?.let { setFolder(it) }

        btnChoose.setOnClickListener { launchFolderPicker() }
        btnStartStop.setOnClickListener { toggleServer() }
        btnCopy.setOnClickListener { copyUrl() }

        refreshUi()
    }

    override fun onStop() {
        // Foreground-only MVP: stop serving whenever the activity is hidden.
        stopServer()
        super.onStop()
    }

    private fun launchFolderPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            // Prefer directories; accept the system picker's chosen root.
            putExtra("android.content.extra.SHOW_ADVANCED", true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        startActivityForResult(intent, pickFolderRequest)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickFolderRequest && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            stopServer()
            // Persist read access so the app can serve on future launches too.
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                // Non-fatal: still usable for this session.
            }
            prefs.edit().putString(rootUriKey, uri.toString()).apply()
            selectedTree = uri
            setFolder(uri)
            refreshUi()
        }
    }

    private fun setFolder(uri: Uri) {
        val displayName = try {
            androidx.documentfile.provider.DocumentFile.fromTreeUri(this, uri)?.name
                ?: uri.lastPathSegment
        } catch (e: Exception) {
            uri.lastPathSegment
        }
        txtFolder.text = "Hosting folder: ${displayName ?: uri}"
    }

    private fun toggleServer() {
        val current = server
        if (current != null && current.isRunning) {
            stopServer()
            txtStatus.text = "Server stopped."
        } else {
            startServer()
        }
        refreshUi()
    }

    private fun startServer() {
        val tree = selectedTree
        if (tree == null) {
            Toast.makeText(this, "Pick a folder first", Toast.LENGTH_SHORT).show()
            return
        }
        val ip = LanInfo.getLanIpv4(this)
        if (ip == null) {
            Toast.makeText(this, "Could not determine LAN IP address", Toast.LENGTH_LONG).show()
        }
        txtStatus.text = "Starting server…"

        thread {
            try {
                val newServer = HttpServer(this, tree)
                newServer.start(HttpServer.DEFAULT_PORT)
                val url = if (ip != null) "http://${ip}:${newServer.port}/" else null
                server = newServer

                runOnUiThread {
                    txtLanInfo.text = if (ip != null) "LAN IP: $ip" else "LAN IP: unknown"
                    txtUrl.text = url ?: "URL: (no LAN IP detected)"
                    txtStatus.text = "Serving. ${
                        if (ip != null) "Copy the URL and open it on another device on this network."
                        else "No LAN IP found; check your network connection."}"
                    refreshUi()
                }
            } catch (e: IOException) {
                runOnUiThread {
                    txtStatus.text = "Failed to start server: ${e.message}"
                    Toast.makeText(this, "Could not start server (port busy?)", Toast.LENGTH_LONG).show()
                    refreshUi()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    txtStatus.text = "Failed to start server: ${e.message}"
                    refreshUi()
                }
            }
        }
    }

    private fun stopServer() {
        server?.stop()
        server = null
        txtLanInfo.text = "LAN IP: --"
        txtUrl.text = "URL: (start the server to see it)"
        txtStatus.text = "Server stopped."
        refreshUi()
    }

    private fun copyUrl() {
        val url = txtUrl.text.toString()
        if (!url.startsWith("http")) return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("DroidDrop URL", url))
        Toast.makeText(this, "URL copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun refreshUi() {
        val running = server?.isRunning == true
        val hasFolder = selectedTree != null
        btnStartStop.isEnabled = hasFolder
        btnStartStop.text = if (running) "Stop server" else "Start server"
        btnCopy.isEnabled = running && txtUrl.text.startsWith("http")
    }
}
