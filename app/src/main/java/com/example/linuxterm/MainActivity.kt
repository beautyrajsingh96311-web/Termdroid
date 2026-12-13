package com.example.linuxterm

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class MainActivity : Activity() {

    // CHANGE ME: any arm64 rootfs .tar.gz (Ubuntu/Debian/Alpine/Kali "rootfs").
    private val rootfsDir = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/"

    // Finds the current file name (e.g. ubuntu-base-24.04.3-base-arm64.tar.gz) from the directory listing.
    private fun resolveUrl(): String {
        val html = URL(rootfsDir).readText()
        val name = Regex("ubuntu-base-[0-9.]+-base-arm64\\.tar\\.gz").findAll(html)
            .map { it.value }.distinct().sortedBy { v -> v.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.joinToString(".") { it.padStart(4, '0') } }
            .lastOrNull() ?: throw Exception("No arm64 rootfs found at $rootfsDir")
        return rootfsDir + name
    }

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var output: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private var shellIn: OutputStream? = null

    private val rootfs get() = File(filesDir, "rootfs")
    private val archive get() = File(filesDir, "rootfs.tar.gz")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(16, 48, 16, 16) }
        status = TextView(this).apply { setTextColor(Color.WHITE); text = "Starting…" }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        output = TextView(this).apply { setTextColor(Color.GREEN); typeface = Typeface.MONOSPACE; textSize = 12f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(output) }
        input = EditText(this).apply {
            setTextColor(Color.WHITE); typeface = Typeface.MONOSPACE; hint = "$ command"
            setHintTextColor(Color.GRAY); imeOptions = EditorInfo.IME_ACTION_SEND; setSingleLine()
            visibility = android.view.View.GONE
            setOnEditorActionListener { _, _, _ -> send(text.toString() + "\n"); setText(""); true }
        }
        root.addView(status); root.addView(progress)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); root.addView(input)
        setContentView(root)
        Thread { try { setup(); runOnUiThread { startShell() } } catch (e: Exception) { ui { status.text = "Error: ${e.message}" } } }.start()
    }

    private fun ui(f: () -> Unit) = runOnUiThread(f)

    private fun setup() {
        if (File(rootfs, "bin").exists()) return
        if (!archive.exists() || archive.length() == 0L) download()
        extract()
        archive.delete()
    }

    private fun download() {
        val tmp = File(filesDir, "rootfs.part")
        var have = if (tmp.exists()) tmp.length() else 0L
        val c = URL(resolveUrl()).openConnection() as HttpURLConnection
        if (have > 0) c.setRequestProperty("Range", "bytes=$have-") // resume
        c.connect()
        if (c.responseCode == 200) have = 0
        val total = have + c.contentLengthLong
        FileOutputStream(tmp, have > 0).use { out ->
            c.inputStream.use { inp ->
                val buf = ByteArray(64 * 1024); var done = have; var n: Int
                while (inp.read(buf).also { n = it } > 0) {
                    out.write(buf, 0, n); done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    ui { progress.progress = pct; status.text = "Downloading ${done shr 20} / ${total shr 20} MB" }
                }
            }
        }
        tmp.renameTo(archive)
    }

    private fun extract() {
        ui { status.text = "Extracting…"; progress.isIndeterminate = true }
        rootfs.mkdirs()
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            var e = tar.nextTarEntry
            while (e != null) {
                val f = File(rootfs, e.name).canonicalFile
                if (f.path.startsWith(rootfs.canonicalPath)) { // block path traversal
                    when {
                        e.isDirectory -> f.mkdirs()
                        e.isSymbolicLink -> { f.parentFile?.mkdirs(); f.delete(); Files.createSymbolicLink(f.toPath(), File(e.linkName).toPath()) }
                        e.isFile -> { f.parentFile?.mkdirs(); FileOutputStream(f).use { tar.copyTo(it) }
                            f.setReadable(true, false); f.setWritable(true, true)
                            if (e.mode and 0b001001001 != 0) f.setExecutable(true, false) }
                    }
                }
                e = tar.nextTarEntry
            }
        }
        // DNS inside the chroot
        File(rootfs, "etc/resolv.conf").apply { parentFile?.mkdirs(); writeText("nameserver 8.8.8.8\n") }
        ui { progress.isIndeterminate = false; progress.progress = 100 }
    }

    private fun startShell() {
        status.text = "Linux ready"; progress.visibility = android.view.View.GONE
        input.visibility = android.view.View.VISIBLE
        val lib = applicationInfo.nativeLibraryDir
        val tmp = File(cacheDir, "proot").apply { mkdirs() }
        val pb = ProcessBuilder(
            "$lib/libproot.so", "--link2symlink", "-0", "-r", rootfs.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
            "/usr/bin/env", "-i", "HOME=/root", "TERM=dumb", "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "/bin/bash", "-i"
        )
        // proot needs the soname libtalloc.so.2; link it to the bundled libtalloc.so
        val libs = File(filesDir, "libs").apply { mkdirs() }
        File(libs, "libtalloc.so.2").let { if (!it.exists()) Files.createSymbolicLink(it.toPath(), File("$lib/libtalloc.so").toPath()) }
        pb.environment()["LD_LIBRARY_PATH"] = libs.path + ":" + lib
        pb.environment()["PROOT_TMP_DIR"] = tmp.path
        pb.environment()["PROOT_LOADER"] = "$lib/libproot-loader.so"
        pb.redirectErrorStream(true)
        val p = try { pb.start() } catch (e: Exception) { status.text = "Can't start proot: ${e.message}"; return }
        shellIn = p.outputStream
        Thread {
            val r = p.inputStream.bufferedReader(); val buf = CharArray(2048); var n: Int
            while (r.read(buf).also { n = it } > 0) {
                val s = String(buf, 0, n).replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), "")
                ui { output.append(s); scroll.post { scroll.fullScroll(android.view.View.FOCUS_DOWN) } }
            }
            ui { status.text = "Shell exited" }
        }.start()
    }

    private fun send(s: String) { Thread { try { shellIn?.write(s.toByteArray()); shellIn?.flush() } catch (_: Exception) {} }.start() }
}
