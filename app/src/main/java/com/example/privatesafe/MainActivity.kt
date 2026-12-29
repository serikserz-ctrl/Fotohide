package com.example.privatesafe

import android.content.ContentValues
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var layoutAuth: LinearLayout
    private lateinit var layoutVault: LinearLayout
    private lateinit var layoutViewer: FrameLayout
    private lateinit var tvAuthTitle: TextView
    private lateinit var etPassword: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var ivPreview: ImageView
    private lateinit var vvPreview: VideoView
    private lateinit var adapter: VaultAdapter

    private var currentPassword: String = ""
    private var tempFile: File? = null

    private val vaultDir: File by lazy {
        File(filesDir, "encrypted_vault").apply { if (!exists()) mkdirs() }
    }

    private val prefs by lazy {
        getSharedPreferences("vault_prefs", MODE_PRIVATE)
    }

    private val pickMediaLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) encryptSelectedFiles(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val err = Log.getStackTraceString(throwable)
            runOnUiThread {
                val tv = TextView(this).apply {
                    text = err
                    setPadding(32, 32, 32, 32)
                    setTextIsSelectable(true)
                }
                val scroll = ScrollView(this).apply { addView(tv) }
                setContentView(scroll)
            }
        }

        try {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
            setContentView(R.layout.activity_main)

            layoutAuth = findViewById(R.id.layoutAuth)
            layoutVault = findViewById(R.id.layoutVault)
            layoutViewer = findViewById(R.id.layoutViewer)
            tvAuthTitle = findViewById(R.id.tvAuthTitle)
            etPassword = findViewById(R.id.etPassword)
            progressBar = findViewById(R.id.progressBar)
            ivPreview = findViewById(R.id.ivPreview)
            vvPreview = findViewById(R.id.vvPreview)

            val savedHash = prefs.getString("pwd_hash", null)
            tvAuthTitle.text = if (savedHash == null) "Створіть пароль сейфа" else "Введіть пароль сейфа"

            findViewById<Button>(R.id.btnUnlock).setOnClickListener {
                handleAuth(savedHash)
            }

            findViewById<Button>(R.id.btnAddMedia).setOnClickListener {
                pickMediaLauncher.launch(arrayOf("image/*", "video/*"))
            }

            findViewById<Button>(R.id.btnLock).setOnClickListener {
                lockVault()
            }

            findViewById<Button>(R.id.btnCloseViewer).setOnClickListener {
                closeViewer()
            }

            val rvFiles = findViewById<RecyclerView>(R.id.rvFiles)
            rvFiles.layoutManager = LinearLayoutManager(this)
            adapter = VaultAdapter(
                onOpen = { file -> openFile(file) },
                onExport = { file -> exportFile(file) },
                onDelete = { file -> confirmDeleteFile(file) }
            )
            rvFiles.adapter = adapter
        } catch (e: Exception) {
            val tv = TextView(this).apply {
                text = Log.getStackTraceString(e)
                setPadding(32, 32, 32, 32)
                setTextIsSelectable(true)
            }
            setContentView(ScrollView(this).apply { addView(tv) })
        }
    }

    private fun handleAuth(savedHash: String?) {
        val pwd = etPassword.text.toString()
        if (pwd.length < 4) {
            Toast.makeText(this, "Мінімум 4 символи", Toast.LENGTH_SHORT).show()
            return
        }

        val inputHash = CryptoManager.hashPassword(pwd)
        if (savedHash == null) {
            prefs.edit().putString("pwd_hash", inputHash).apply()
            currentPassword = pwd
            openVaultUI()
        } else if (savedHash == inputHash) {
            currentPassword = pwd
            openVaultUI()
        } else {
            Toast.makeText(this, "Невірний пароль", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openVaultUI() {
        etPassword.text.clear()
        layoutAuth.visibility = View.GONE
        layoutVault.visibility = View.VISIBLE
        refreshList()
    }

    private fun lockVault() {
        closeViewer()
        currentPassword = ""
        layoutVault.visibility = View.GONE
        layoutAuth.visibility = View.VISIBLE
        tvAuthTitle.text = "Введіть пароль сейфа"
    }

    private fun refreshList() {
        val files = vaultDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
        adapter.submitList(files)
    }

    private fun encryptSelectedFiles(uris: List<Uri>) {
        progressBar.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            var count = 0
            for (uri in uris) {
                val originalName = getFileName(uri) ?: "file_${System.currentTimeMillis()}"
                val safeStorageName = "${UUID.randomUUID()}___$originalName.enc"
                val destFile = File(vaultDir, safeStorageName)

                contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output ->
                        CryptoManager.encryptStream(input, output, currentPassword)
                        count++
                    }
                }
            }
            withContext(Dispatchers.Main) {
                progressBar.visibility = View.GONE
                refreshList()
                Toast.makeText(
                    this@MainActivity,
                    "Зашифровано файлів: $count. Тепер можете видалити оригінали з галереї.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openFile(file: File) {
        progressBar.visibility = View.VISIBLE
        val displayName = getDisplayName(file).lowercase()
        val isVideo = displayName.endsWith(".mp4") || displayName.endsWith(".mkv") ||
                displayName.endsWith(".mov") || displayName.endsWith(".3gp") ||
                displayName.endsWith(".webm")

        lifecycleScope.launch(Dispatchers.IO) {
            clearTempFile()
            val ext = displayName.substringAfterLast('.', "tmp")
            val decryptedTemp = File(cacheDir, "view_${System.currentTimeMillis()}.$ext")
            decryptedTemp.outputStream().use { out ->
                CryptoManager.decryptFileToStream(file, out, currentPassword)
            }
            tempFile = decryptedTemp

            withContext(Dispatchers.Main) {
                progressBar.visibility = View.GONE
                layoutViewer.visibility = View.VISIBLE
                if (isVideo) {
                    ivPreview.visibility = View.GONE
                    vvPreview.visibility = View.VISIBLE
                    val mediaController = MediaController(this@MainActivity)
                    mediaController.setAnchorView(vvPreview)
                    vvPreview.setMediaController(mediaController)
                    vvPreview.setVideoPath(decryptedTemp.absolutePath)
                    vvPreview.start()
                } else {
                    vvPreview.visibility = View.GONE
                    ivPreview.visibility = View.VISIBLE
                    val bitmap = BitmapFactory.decodeFile(decryptedTemp.absolutePath)
                    ivPreview.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun closeViewer() {
        vvPreview.stopPlayback()
        ivPreview.setImageDrawable(null)
        layoutViewer.visibility = View.GONE
        clearTempFile()
    }

    private fun exportFile(file: File) {
        progressBar.visibility = View.VISIBLE
        val originalName = getDisplayName(file)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, originalName)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            CryptoManager.decryptFileToStream(file, out, currentPassword)
                        }
                    }
                } else {
                    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val outFile = File(downloads, originalName)
                    outFile.outputStream().use { out ->
                        CryptoManager.decryptFileToStream(file, out, currentPassword)
                    }
                }
                withContext(Dispatchers.Main) {
                    progressBar.visibility = View.GONE
                    Toast.makeText(this@MainActivity, "Збережено в папку Завантаження", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    progressBar.visibility = View.GONE
                    Toast.makeText(this@MainActivity, "Помилка: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun confirmDeleteFile(file: File) {
        AlertDialog.Builder(this)
            .setTitle("Видалити назавжди?")
            .setMessage("Файл буде стерто із сейфа без можливості відновлення.")
            .setPositiveButton("Видалити") { _, _ ->
                file.delete()
                refreshList()
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun clearTempFile() {
        tempFile?.let {
            if (it.exists()) it.delete()
        }
        tempFile = null
    }

    override fun onStop() {
        super.onStop()
        clearTempFile()
    }

    private fun getFileName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                return cursor.getString(nameIndex)
            }
        }
        return null
    }

    private fun getDisplayName(file: File): String {
        return file.name.substringAfter("___").removeSuffix(".enc")
    }

    inner class VaultAdapter(
        private val onOpen: (File) -> Unit,
        private val onExport: (File) -> Unit,
        private val onDelete: (File) -> Unit
    ) : RecyclerView.Adapter<VaultAdapter.ViewHolder>() {

        private var items: List<File> = emptyList()

        fun submitList(newItems: List<File>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvFileName)
            val btnExport: Button = view.findViewById(R.id.btnExport)
            val btnDelete: Button = view.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_vault, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val file = items[position]
            holder.tvName.text = getDisplayName(file)
            holder.itemView.setOnClickListener { onOpen(file) }
            holder.btnExport.setOnClickListener { onExport(file) }
            holder.btnDelete.setOnClickListener { onDelete(file) }
        }

        override fun getItemCount() = items.size
    }
}
