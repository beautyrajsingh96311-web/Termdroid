package com.example.linuxterm

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class MainActivity : Activity() {

    private val rootfsDir = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/"

    // Finds the current file name (e.g. ubuntu-base-24.04.3-base-arm64.tar.gz) from the directory listing.
    private fun resolveUrl(): String {
        val html = URL(rootfsDir).readText()
        val name = Regex("ubuntu-base-[0-9.]+-base-arm64\\.tar\\.gz").findAll(html).map { it.value }.distinct()
            .sortedBy { v -> v.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.joinToString(".") { it.padStart(4, '0') } }
            .lastOrNull() ?: throw Exception("No arm64 rootfs found at $rootfsDir")
        return rootfsDir + name
    }

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var output: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var chooser: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView

    private val rootfs get() = File(filesDir, "rootfs")
    private val archive get() = File(filesDir, "rootfs.tar.gz")
    private val marker get() = File(filesDir, "installed")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(16, 48, 16, 16) }
        status = TextView(this).apply { setTextColor(Color.WHITE) }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        output = TextView(this).apply { setTextColor(Color.GREEN); typeface = Typeface.MONOSPACE; textSize = 12f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(output) }
        output.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scroll.scrollTo(0, output.bottom) }
        input = EditText(this).apply {
            setTextColor(Color.WHITE); typeface = Typeface.MONOSPACE; hint = "$ command"
            setHintTextColor(Color.GRAY); imeOptions = EditorInfo.IME_ACTION_SEND; setSingleLine()
            visibility = View.GONE
            setOnEditorActionListener { _, _, _ -> send(text.toString() + "\n"); setText(""); true }
        }
        tabs = LinearLayout(this)
        tabScroll = HorizontalScrollView(this).apply { addView(tabs); visibility = View.GONE }
        chooser = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            addView(Button(this@MainActivity).apply { text = "Download Ubuntu (recommended)"; isAllCaps = false; setOnClickListener { beginInstall(null) } })
            addView(Button(this@MainActivity).apply { text = "Use my own Linux file"; isAllCaps = false; setOnClickListener { pickFile() } })
            addView(TextView(this@MainActivity).apply {
                setTextColor(Color.GRAY); gravity = Gravity.CENTER; setPadding(24, 16, 24, 0)
                text = "Your own Linux must be an arm64 root filesystem archive (.tar.gz, .tar.xz, .tar.bz2 or .tar)."
            })
        }
        root.addView(status); root.addView(progress); root.addView(tabScroll)
        root.addView(chooser, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); root.addView(input)
        setContentView(root)
        if (installed()) startShell() else { status.text = "Choose a Linux to use"; chooser.visibility = View.VISIBLE }
    }

    private fun ui(f: () -> Unit) = runOnUiThread(f)

    // ---------- install: download or pick your own ----------
    private fun installed() = marker.exists() || (File(rootfs, "bin").exists() && !archive.exists())

    private fun pickFile() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, 1)
    }

    @Deprecated("fine here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { beginInstall(it) }
    }

    private fun beginInstall(uri: Uri?) {
        chooser.visibility = View.GONE; progress.visibility = View.VISIBLE; progress.isIndeterminate = false; progress.progress = 0
        Thread {
            try {
                if (uri != null) copyPicked(uri) else { archive.delete(); download() }
                extract()
                marker.writeText("1"); archive.delete()
                ui { startShell() }
            } catch (e: Exception) {
                if (!marker.exists()) rmrf(rootfs)
                ui { status.text = "Error: ${e.message}"; progress.visibility = View.GONE; chooser.visibility = View.VISIBLE }
            }
        }.start()
    }

    private fun copyPicked(uri: Uri) {
        ui { status.text = "Copying your file…"; progress.isIndeterminate = true }
        val i = contentResolver.openInputStream(uri) ?: throw Exception("Can't open that file")
        i.use { inp -> FileOutputStream(archive).use { inp.copyTo(it, 64 * 1024) } }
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

    // Detects .tar.gz / .tar.xz / .tar.bz2 / .tar by file header
    private fun openTar(): TarArchiveInputStream {
        val bis = BufferedInputStream(FileInputStream(archive), 1 shl 16)
        bis.mark(8); val h = ByteArray(6); val n = bis.read(h); bis.reset()
        val b = { i: Int -> if (i < n) h[i].toInt() and 0xff else -1 }
        val raw: InputStream = when {
            b(0) == 0x1f && b(1) == 0x8b -> GzipCompressorInputStream(bis)
            b(0) == 0xfd && b(1) == 0x37 -> XZCompressorInputStream(bis)
            b(0) == 0x42 && b(1) == 0x5a -> BZip2CompressorInputStream(bis)
            b(0) == 0x28 && b(1) == 0xb5 -> throw Exception(".zst isn't supported. Use .tar.gz or .tar.xz")
            else -> bis
        }
        return TarArchiveInputStream(raw)
    }

    private fun extract() {
        ui { status.text = "Extracting… (can take several minutes)"; progress.isIndeterminate = true }
        rmrf(rootfs); rootfs.mkdirs()
        val root = rootfs.canonicalPath
        openTar().use { tar ->
            var e = tar.nextTarEntry
            while (e != null) {
                val f = File(rootfs, e.name).canonicalFile
                if (f.path == root || f.path.startsWith("$root/")) { // block path traversal
                    when {
                        e.isDirectory -> f.mkdirs()
                        e.isSymbolicLink -> { f.parentFile?.mkdirs(); f.delete(); Files.createSymbolicLink(f.toPath(), File(e.linkName).toPath()) }
                        e.isLink -> { f.parentFile?.mkdirs(); val t = File(rootfs, e.linkName)
                            if (t.exists()) { t.copyTo(f, true); if (t.canExecute()) f.setExecutable(true, false) } }
                        e.isFile -> { f.parentFile?.mkdirs(); FileOutputStream(f).use { tar.copyTo(it) }
                            f.setReadable(true, false); f.setWritable(true, true)
                            if (e.mode and 0b001001001 != 0) f.setExecutable(true, false) }
                    }
                }
                e = tar.nextTarEntry
            }
        }
        fun hasRoot() = Files.exists(File(rootfs, "bin").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) || File(rootfs, "usr").exists()
        if (!hasRoot()) { // archive wrapped in one top-level folder: move its contents up
            val kids = rootfs.listFiles() ?: emptyArray()
            if (kids.size == 1 && kids[0].isDirectory) {
                kids[0].listFiles()?.forEach { it.renameTo(File(rootfs, it.name)) }
                kids[0].delete()
            }
        }
        if (!hasRoot()) throw Exception("That doesn't look like a Linux root filesystem (no /bin or /usr).")
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/resolv.conf").apply { delete(); writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n") }
        ui { progress.isIndeterminate = false; progress.progress = 100 }
    }

    // rm -rf without following symlinks
    private fun rmrf(d: File) { try { ProcessBuilder("rm", "-rf", d.path).start().waitFor() } catch (_: Exception) {} }

    private fun resetLinux() {
        AlertDialog.Builder(this).setTitle("Delete this Linux?")
            .setMessage("All files inside it will be removed and you can choose another one.")
            .setPositiveButton("Delete") { _, _ ->
                sessions.forEach { it.proc?.destroy() }; sessions.clear(); counter = 0
                tabScroll.visibility = View.GONE; input.visibility = View.GONE; output.text = ""
                status.text = "Deleting…"
                Thread { rmrf(rootfs); marker.delete(); archive.delete()
                    ui { status.text = "Choose a Linux to use"; chooser.visibility = View.VISIBLE } }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------- terminal tabs ----------
    private class Session(val name: String) {
        var proc: Process? = null
        var stdin: OutputStream? = null
        val buf = StringBuilder()
    }
    private val sessions = mutableListOf<Session>()
    private var cur = 0
    private var counter = 0

    private fun startShell() {
        status.text = "Linux ready"; progress.visibility = View.GONE; chooser.visibility = View.GONE
        input.visibility = View.VISIBLE; tabScroll.visibility = View.VISIBLE
        newSession()
    }

    private fun newSession() {
        val s = Session("Tab ${++counter}")
        val lib = applicationInfo.nativeLibraryDir
        val tmp = File(cacheDir, "proot").apply { mkdirs() }
        val hasBash = File(rootfs, "bin/bash").exists() || File(rootfs, "usr/bin/bash").exists()
        val pb = ProcessBuilder(
            "$lib/libproot.so", "--link2symlink", "-0", "-r", rootfs.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
            "/usr/bin/env", "-i", "HOME=/root", "TERM=dumb", "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", if (hasBash) "/bin/bash" else "/bin/sh", "-i"
        )
        val libs = File(filesDir, "libs").apply { mkdirs() }
        File(libs, "libtalloc.so.2").let { if (!it.exists()) Files.createSymbolicLink(it.toPath(), File("$lib/libtalloc.so").toPath()) }
        pb.environment()["LD_LIBRARY_PATH"] = libs.path + ":" + lib
        pb.environment()["PROOT_TMP_DIR"] = tmp.path
        pb.environment()["PROOT_LOADER"] = "$lib/libproot-loader.so"
        pb.redirectErrorStream(true)
        val p = try { pb.start() } catch (e: Exception) { status.text = "Can't start proot: ${e.message}"; return }
        s.proc = p; s.stdin = p.outputStream
        sessions.add(s); select(sessions.size - 1)
        Thread {
            val r = p.inputStream.bufferedReader(); val buf = CharArray(2048); var n: Int
            while (r.read(buf).also { n = it } > 0) {
                appendOut(s, String(buf, 0, n).replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), ""))
            }
            appendOut(s, "\n[shell exited]\n")
        }.start()
    }

    private fun appendOut(s: Session, t: String) = ui {
        s.buf.append(t)
        if (s.buf.length > 100000) s.buf.delete(0, 50000)
        if (sessions.getOrNull(cur) === s) output.text = s.buf.toString()
    }

    private fun select(i: Int) {
        cur = i
        output.text = sessions[i].buf.toString()
        refreshTabs()
    }

    private fun refreshTabs() {
        tabs.removeAllViews()
        sessions.forEachIndexed { i, s ->
            tabs.addView(Button(this).apply {
                text = s.name; isAllCaps = false
                setTextColor(if (i == cur) Color.BLACK else Color.WHITE)
                setBackgroundColor(if (i == cur) Color.GREEN else Color.DKGRAY)
                setOnClickListener { select(i) }
            })
        }
        tabs.addView(Button(this).apply { text = "+"; setOnClickListener { if (sessions.size < 8) newSession() } })
        tabs.addView(Button(this).apply { text = "\u2715"; setOnClickListener { closeCurrent() } })
        tabs.addView(Button(this).apply { text = "Reset"; isAllCaps = false; setOnClickListener { resetLinux() } })
    }

    private fun closeCurrent() {
        if (sessions.isEmpty()) return
        val s = sessions.removeAt(cur)
        s.proc?.destroy()
        if (sessions.isEmpty()) newSession() else select(minOf(cur, sessions.size - 1))
    }

    private fun send(line: String) {
        val s = sessions.getOrNull(cur) ?: return
        appendOut(s, "> $line")
        Thread { try { s.stdin?.write(line.toByteArray()); s.stdin?.flush() } catch (_: Exception) {} }.start()
    }
}
