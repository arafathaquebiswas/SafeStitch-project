package com.safestitch.navigator

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.webkit.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.safestitch.app.qr.QrCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class CampusDeskActivity : ComponentActivity() {
    private lateinit var browser: WebView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private var service = ""
    private var callback: ValueCallback<Array<Uri>>? = null
    private var cameraFile: File? = null
    private var scanning = false
    private var opening = false
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val capture = cameraFile?.takeIf { it.isFile && it.length() > 0 }
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data ?: capture?.let { CampusConnection.fileUri(this,it) } else null
        if (scanning && uri != null) readLabel(uri)
        else callback?.onReceiveValue(uri?.let { arrayOf(it) })
        callback = null
        if (capture == null) cameraFile?.delete()
        cameraFile = null; scanning = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        service = intent.getStringExtra("origin")?.let { runCatching { CampusConnection.origin(it) }.getOrNull() }
            ?: CampusConnection.saved(this)
        val column = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(column) { view, insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom);insets
        }
        val bar = LinearLayout(this)
        fun button(text: String, action: ()->Unit) {
            bar.addView(Button(this).apply { this.text=text;isAllCaps=false;setOnClickListener { action() } },
                LinearLayout.LayoutParams(0,-2,1f))
        }
        button("Map") { finish() }
        button("Scan label") { scanning=true; chooseFile(listOf("image/*")) }
        button("Service") { configure() }
        column.addView(bar)
        status=TextView(this).apply { setPadding(20,10,20,10);visibility=View.GONE }
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { visibility=View.GONE }
        column.addView(status);column.addView(progress)
        browser=WebView(this)
        column.addView(browser,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(column)
        browser.settings.apply {
            javaScriptEnabled=true
            allowFileAccess=false;allowContentAccess=false
            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser,false)
        browser.webChromeClient=object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, value: Int) {
                progress.progress=value
                progress.visibility=if (value<100) View.VISIBLE else View.GONE
            }
            override fun onShowFileChooser(view: WebView, result: ValueCallback<Array<Uri>>, opts: FileChooserParams): Boolean {
                callback?.onReceiveValue(null);callback=result;scanning=false
                chooseFile(opts.acceptTypes.flatMap { it.split(',') }.map { it.trim() });return true
            }
        }
        browser.webViewClient=object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val uri=req.url
                if (!CampusConnection.sameOrigin(uri,service)) return true
                if (!req.isForMainFrame) return false
                val path=uri.path.orEmpty()
                val revision=Regex("/offline/([a-f0-9]{32})").matchEntire(path)?.groupValues?.get(1)
                if (revision!=null) {
                    setResult(Activity.RESULT_OK, Intent().putExtra("revision",revision).putExtra("origin",service));finish();return true
                }
                if (Regex("/(plans/[a-f0-9]{32}/blueprint|equipment/[a-f0-9]{32}/(manual|label)|inspections/[a-f0-9]{32}/report|incidents/[a-f0-9]{32}/report-reference)\\.pdf").matches(path)) {
                    openPdf(path);return true
                }
                return false
            }
            override fun onPageFinished(view: WebView, url: String?) { CookieManager.getInstance().flush() }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) message("Campus service unavailable. Check the Service address or return to Map to use downloaded floors.")
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { status.visibility=View.GONE }
        }
        onBackPressedDispatcher.addCallback(this,object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (browser.canGoBack()) browser.goBack() else finish() }
        })
        scanning=savedInstanceState?.getBoolean("scanning") ?: false
        cameraFile=savedInstanceState?.getString("cameraFile")?.let(::File)
        if (service.isEmpty()) configure()
        else if (savedInstanceState==null || browser.restoreState(savedInstanceState)==null) {
            val asset=intent.getStringExtra("asset")?.takeIf(CampusConnection.id::matches)
            browser.loadUrl(service + (asset?.let { "/equipment/"+it } ?: "/"))
        }
    }

    private fun message(text:String) { status.text=text;status.visibility=View.VISIBLE }

    private fun configure() {
        val edit=EditText(this).apply { setSingleLine();hint="https://campus.example.edu";setText(service);selectAll() }
        val dialog=AlertDialog.Builder(this).setTitle("Campus service address").setView(edit)
            .setNegativeButton("Cancel",null).setPositiveButton("Connect",null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching { CampusConnection.origin(edit.text.toString()) }.onFailure { edit.error=it.message }
                    .onSuccess { base ->
                        CampusConnection.save(this,base); service=base; intent.putExtra("origin",base)
                        browser.clearHistory();browser.loadUrl(base+"/");dialog.dismiss()
                    }
            }
        }
        dialog.show()
    }

    private fun chooseFile(types: List<String>) {
        val image=types.any { it.startsWith("image/") }
        val pdf=types.any { it=="application/pdf" }
        val doc=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        // Floor plans may be a PDF or a picture of the evacuation plan; offer both, and the camera.
        if (image && pdf) doc.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/pdf","image/*"))
        else doc.setType(if (image) "image/*" else "application/pdf")
        val chooser=Intent.createChooser(doc,when { image && pdf -> "Choose a floor plan (PDF or picture)"; image -> "Take or select a photo"; else -> "Choose a blueprint PDF" })
        if (image) {
            val camera=Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            if (camera.resolveActivity(packageManager)!=null) {
                val file=CampusConnection.temp(this,".jpg")
                cameraFile=file
                val uri=CampusConnection.fileUri(this,file)
                camera.putExtra(MediaStore.EXTRA_OUTPUT,uri)
                camera.clipData=ClipData.newRawUri("Photo",uri)
                camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,arrayOf(camera))
            }
        }
        try { picker.launch(chooser) } catch (_: android.content.ActivityNotFoundException) {
            callback?.onReceiveValue(null);callback=null;scanning=false;message("No document picker is available on this device.")
        }
    }

    private fun readLabel(uri: Uri) = lifecycleScope.launch {
        runCatching { withContext(Dispatchers.IO) {
            val bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,uri)) { decoder, info, _ ->
                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                val scale=minOf(1.0,1800.0/maxOf(info.size.width,info.size.height))
                decoder.setTargetSize(maxOf(1,(info.size.width*scale).toInt()),maxOf(1,(info.size.height*scale).toInt()))
            }
            try {
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                val text=QrCodec.decodeArgb(pixels,bitmap.width,bitmap.height) ?: error("No readable equipment QR code in that photo.")
                val link=Uri.parse(text)
                require(CampusConnection.sameOrigin(link,service)) { "This label belongs to a different campus service." }
                Regex("/equipment/([a-f0-9]{32})/manual\\.pdf").matchEntire(link.path.orEmpty())?.groupValues?.get(1)
                    ?: error("This is not a campus equipment label.")
            } finally { bitmap.recycle() }
        } }.onSuccess { browser.loadUrl(service+"/equipment/"+it) }.onFailure { message(it.message ?: "Cannot read QR label.") }
    }

    private fun openPdf(path:String) {
        if (opening) return
        opening=true;message("Opening PDF…")
        lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) {
                val file=CampusConnection.temp(this@CampusDeskActivity,".pdf")
                try { file.outputStream().use { CampusConnection.get(service,path,"application/pdf",20*1024*1024,it,true) };file }
                catch (e:Exception) {file.delete();throw e}
            } }.onSuccess {
                status.visibility=View.GONE
                startActivity(Intent(this@CampusDeskActivity,CampusPdfActivity::class.java)
                    .putExtra("file",it.name).putExtra("title",path.substringAfterLast('/')))
            }.onFailure { message(it.message ?: "Unable to open this PDF.") }
            opening=false
        }
    }

    override fun onSaveInstanceState(out:Bundle) {
        browser.saveState(out);out.putBoolean("scanning",scanning);out.putString("cameraFile",cameraFile?.path)
        super.onSaveInstanceState(out)
    }
    override fun onDestroy() { callback?.onReceiveValue(null);browser.destroy();super.onDestroy() }
}
