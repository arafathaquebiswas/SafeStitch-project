package com.safestitch.navigator

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.*
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class CampusPdfActivity : ComponentActivity() {
    private lateinit var file:File
    private lateinit var renderer:PdfRenderer
    private lateinit var picture: ImageView
    private lateinit var caption:TextView
    private lateinit var previous: Button
    private lateinit var next: Button
    private var index=0
    private val save=registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri!=null) lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(contentResolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
            } }.onSuccess { toast("PDF saved") }.onFailure { toast("Could not save the PDF") }
        }
    }
    private fun toast(s:String) = Toast.makeText(this,s,Toast.LENGTH_SHORT).show()

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val name=intent.getStringExtra("file").orEmpty()
        if (!Regex("campus-\\d+\\.pdf").matches(name)) {finish();return}
        file=File(File(cacheDir,"campus-files"),name)
        try { renderer=PdfRenderer(ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)) }
        catch (_:Exception) {toast("Cannot open this PDF");finish();return}
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v,i ->
            val b=i.getInsets(WindowInsetsCompat.Type.systemBars());v.setPadding(b.left,b.top,b.right,b.bottom);i
        }
        fun action(row:LinearLayout, label:String, run:()->Unit):Button =
            Button(this).apply {text=label;isAllCaps=false;setOnClickListener { run() };row.addView(this,LinearLayout.LayoutParams(0,-2,1f))}
        val actions=LinearLayout(this)
        action(actions,"Back") { finish() }
        action(actions,"Save") { save.launch(intent.getStringExtra("title") ?: "campus.pdf") }
        action(actions,"Share") {
            val share=Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM,CampusConnection.fileUri(this,file))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(share,"Share PDF"))
        }
        action(actions,"Print") { printPdf() }
        root.addView(actions)
        picture=ImageView(this).apply {scaleType=ImageView.ScaleType.FIT_CENTER;contentDescription="PDF page"}
        root.addView(picture,LinearLayout.LayoutParams(-1,0,1f))
        val nav=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL}
        previous=action(nav,"Previous") { showPage(index-1) }
        caption=TextView(this);nav.addView(caption)
        next=action(nav,"Next") { showPage(index+1) }
        root.addView(nav);setContentView(root);showPage(state?.getInt("page") ?: 0)
    }

    private fun showPage(which:Int) {
        index=which.coerceIn(0,renderer.pageCount-1)
        renderer.openPage(index).use { page ->
            val scale=1500.0/maxOf(page.width,page.height)
            val image=Bitmap.createBitmap(maxOf(1,(page.width*scale).toInt()),maxOf(1,(page.height*scale).toInt()),Bitmap.Config.ARGB_8888)
            image.eraseColor(android.graphics.Color.WHITE);page.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            picture.setImageBitmap(image)
        }
        caption.text=(index+1).toString()+" / "+renderer.pageCount
        previous.isEnabled=index>0;next.isEnabled=index+1<renderer.pageCount
    }

    private fun printPdf() {
        val manager=getSystemService(PrintManager::class.java)
        val title=intent.getStringExtra("title") ?: "campus.pdf"
        manager.print(title,object:PrintDocumentAdapter() {
            override fun onLayout(old:PrintAttributes?,new:PrintAttributes?,signal:CancellationSignal,cb:LayoutResultCallback,extras:Bundle?) {
                if (signal.isCanceled) cb.onLayoutCancelled()
                else cb.onLayoutFinished(PrintDocumentInfo.Builder(title).setPageCount(renderer.pageCount)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(),false)
            }
            override fun onWrite(pages:Array<out PageRange>,destination:ParcelFileDescriptor,signal:CancellationSignal,cb:WriteResultCallback) {
                lifecycleScope.launch {
                    runCatching { withContext(Dispatchers.IO) {
                        ParcelFileDescriptor.AutoCloseOutputStream(destination).use { out -> file.inputStream().use { it.copyTo(out) } }
                    } }.onSuccess {if(signal.isCanceled) cb.onWriteCancelled() else cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))}
                        .onFailure {cb.onWriteFailed("Could not print the PDF")}
                }
            }
        },null)
    }
    override fun onSaveInstanceState(state:Bundle) { state.putInt("page",index);super.onSaveInstanceState(state) }
    override fun onDestroy() { if (::renderer.isInitialized) renderer.close();super.onDestroy() }
}
