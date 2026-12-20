package com.example.linuxterm

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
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
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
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
    private lateinit var chooserHost: ScrollView
    private lateinit var hero: LinearLayout
    private lateinit var termPanel: FrameLayout
    private lateinit var bottomBar: LinearLayout
    private var fontSp = 13f
    private val history = mutableListOf<String>()
    private var histIdx = 0

    private val BG = Color.parseColor("#0B0F14")
    private val SURFACE = Color.parseColor("#151B23")
    private val PANEL = Color.parseColor("#0D1117")
    private val BORDER = Color.parseColor("#263041")
    private val ACCENT = Color.parseColor("#3DDC84")
    private val TEXT = Color.parseColor("#E6EDF3")
    private val MUTED = Color.parseColor("#8B949E")
    private lateinit var tabs: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView

    private val rootfs get() = File(filesDir, "rootfs")
    private val archive get() = File(filesDir, "rootfs.tar.gz")
    private val marker get() = File(filesDir, "installed")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(fill: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun chip(label: String, sel: Boolean = false, fg: Int = MUTED, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER
        setTextColor(if (sel) Color.BLACK else fg)
        background = box(if (sel) ACCENT else SURFACE, 18, if (sel) null else BORDER)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), 0) }
        setOnClickListener { onClick() }
    }

    private fun card(emoji: String, title: String, sub: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = box(SURFACE, 16, BORDER); setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(12)) }
        addView(TextView(context).apply { text = emoji; textSize = 28f; setPadding(0, 0, dp(16), 0) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply { text = title; textSize = 16f; setTypeface(null, Typeface.BOLD); setTextColor(TEXT) })
            addView(TextView(context).apply { text = sub; textSize = 12f; setTextColor(MUTED); setPadding(0, dp(2), 0, 0) })
        })
        setOnClickListener { onClick() }
    }

    private fun showChooser(on: Boolean) {
        chooserHost.visibility = if (on) View.VISIBLE else View.GONE
        hero.visibility = if (on) View.GONE else View.VISIBLE
        if (on) { status.setTextColor(MUTED); termPanel.visibility = View.GONE }
    }

    private fun doSend() { val t = input.text.toString(); send(t + "\n"); input.setText("") }

    private fun histMove(d: Int) {
        if (history.isEmpty()) return
        histIdx = (histIdx + d).coerceIn(0, history.size)
        input.setText(if (histIdx < history.size) history[histIdx] else ""); input.setSelection(input.text.length)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = BG; window.navigationBarColor = BG
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            setPadding(dp(14), dp(10), dp(14), dp(10)); fitsSystemWindows = true
        }
        // header
        status = TextView(this).apply { textSize = 12f; setTextColor(MUTED) }
        val logo = TextView(this).apply {
            text = ">_"; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 16f
            setTextColor(Color.BLACK); gravity = Gravity.CENTER; background = box(ACCENT, 12)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { setMargins(0, 0, dp(12), 0) }
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = "LinuxTerm"; textSize = 20f; setTypeface(null, Typeface.BOLD); setTextColor(TEXT) })
            addView(status)
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(12)); addView(logo); addView(titles) }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
            progressTintList = ColorStateList.valueOf(ACCENT); progressBackgroundTintList = ColorStateList.valueOf(BORDER)
            indeterminateTintList = ColorStateList.valueOf(ACCENT)
            layoutParams = LinearLayout.LayoutParams(-1, dp(6)).apply { setMargins(0, 0, 0, dp(10)) }
        }
        // tabs
        tabs = LinearLayout(this)
        tabScroll = HorizontalScrollView(this).apply { addView(tabs); isHorizontalScrollBarEnabled = false; setPadding(0, 0, 0, dp(10)); visibility = View.GONE }
        // setup hero (shown while installing)
        hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            addView(TextView(this@MainActivity).apply { text = "\uD83D\uDC27"; textSize = 64f; gravity = Gravity.CENTER })
            addView(TextView(this@MainActivity).apply { text = "Setting up your Linux"; textSize = 20f; setTypeface(null, Typeface.BOLD); setTextColor(TEXT); gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(4)) })
            addView(TextView(this@MainActivity).apply { text = "This can take a while. Keep the app open."; textSize = 13f; setTextColor(MUTED); gravity = Gravity.CENTER })
        }
        // chooser cards
        chooser = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = "Choose your Linux"; textSize = 24f; setTypeface(null, Typeface.BOLD); setTextColor(TEXT) })
            addView(TextView(this@MainActivity).apply { text = "Pick how to get started. You can switch later with Reset."; textSize = 13f; setTextColor(MUTED); setPadding(0, dp(4), 0, dp(20)) })
            addView(card("\u2B07\uFE0F", "Download Ubuntu", "Recommended \u00B7 Ubuntu 24.04 \u00B7 small download") { beginInstall(null) })
            addView(card("\uD83D\uDCE6", "Use my own Linux", "arm64 root filesystem (.tar.gz, .tar.xz, .tar.bz2, .tar)") { pickFile() })
            addView(card("\uD83D\uDCBF", "Use an ISO", "arm64 live ISO: Ubuntu, Debian, Kali") { pickIso() })
        }
        chooserHost = ScrollView(this).apply { addView(chooser); visibility = View.GONE; isVerticalScrollBarEnabled = false }
        // terminal panel
        output = TextView(this).apply {
            setTextColor(Color.parseColor("#9BE9A8")); typeface = Typeface.MONOSPACE; textSize = fontSp
            setTextIsSelectable(true); setLineSpacing(0f, 1.1f)
        }
        scroll = ScrollView(this).apply { addView(output); isVerticalScrollBarEnabled = false }
        output.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scroll.scrollTo(0, output.bottom) }
        termPanel = FrameLayout(this).apply {
            background = box(PANEL, 16, BORDER); setPadding(dp(12), dp(10), dp(12), dp(10)); visibility = View.GONE; addView(scroll)
        }
        // bottom bar: quick keys + input
        input = EditText(this).apply {
            setTextColor(TEXT); typeface = Typeface.MONOSPACE; textSize = 14f; hint = "type a command"; setHintTextColor(MUTED)
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(); setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, _, _ -> doSend(); true }
        }
        val keys = LinearLayout(this)
        for (k in listOf("/", "~", "-", "|", ">", "&", "*", "\"", "'", "\$")) {
            keys.addView(chip(k, fg = TEXT) { input.text.insert(input.selectionStart.coerceAtLeast(0), k) })
        }
        keys.addView(chip("\u2191", fg = ACCENT) { histMove(-1) })
        keys.addView(chip("\u2193", fg = ACCENT) { histMove(1) })
        keys.addView(chip("Clear") { sessions.getOrNull(cur)?.buf?.setLength(0); output.text = "" })
        keys.addView(chip("A\u2212") { fontSp = maxOf(9f, fontSp - 1); output.textSize = fontSp })
        keys.addView(chip("A+") { fontSp = minOf(24f, fontSp + 1); output.textSize = fontSp })
        keys.addView(chip("Copy") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("terminal", output.text))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        })
        val keysScroll = HorizontalScrollView(this).apply { addView(keys); isHorizontalScrollBarEnabled = false; setPadding(0, dp(10), 0, dp(8)) }
        val sendBtn = TextView(this).apply {
            text = "\u27A4"; textSize = 18f; setTextColor(Color.BLACK); gravity = Gravity.CENTER; background = box(ACCENT, 20)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)); setOnClickListener { doSend() }
        }
        val inputRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = box(SURFACE, 24, BORDER); setPadding(dp(16), dp(4), dp(6), dp(4))
            addView(TextView(this@MainActivity).apply { text = "\$"; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); setTextColor(ACCENT); textSize = 16f; setPadding(0, 0, dp(8), 0) })
            addView(input); addView(sendBtn)
        }
        bottomBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; addView(keysScroll); addView(inputRow) }

        root.addView(header); root.addView(progress); root.addView(tabScroll)
        root.addView(hero, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(chooserHost, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(termPanel, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(bottomBar)
        setContentView(root)
        if (installed()) startShell() else { status.text = "Choose a Linux to use"; showChooser(true) }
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
        if (resultCode != RESULT_OK) return
        if (requestCode == 1) data?.data?.let { beginInstall(it) }
        if (requestCode == 2) data?.data?.let { startIso(it) }
    }

    private fun beginInstall(uri: Uri?) {
        showChooser(false); progress.visibility = View.VISIBLE; progress.isIndeterminate = false; progress.progress = 0
        Thread {
            try {
                if (uri != null) copyPicked(uri) else { archive.delete(); download() }
                extract()
                marker.writeText("1"); archive.delete()
                ui { startShell() }
            } catch (e: Exception) {
                if (!marker.exists()) rmrf(rootfs)
                ui { status.text = "Error: ${e.message}"; progress.visibility = View.GONE; showChooser(true) }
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
        finalizeRoot()
        ui { progress.isIndeterminate = false; progress.progress = 100 }
    }

    private fun finalizeRoot() {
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
        // refuse images built for PC processors
        val probe = listOf("usr/bin/env", "bin/sh", "usr/bin/sh").map { File(rootfs, it) }.firstOrNull { it.isFile }
        if (probe != null) {
            val h = ByteArray(20); FileInputStream(probe).use { it.read(h) }
            val m = h[18].toInt() and 0xff
            if (h[0] == 0x7f.toByte() && (m == 0x3E || m == 0x03)) throw Exception("This Linux is built for PCs (x86), not for your phone's arm64 processor.")
        }
    }

    // ---------- ISO import (arm64 live ISOs: Ubuntu, Debian, Kali...) ----------
    private class SqFile(val dir: String, val name: String, val lba: Long, val size: Long)
    private class IsoEntry(val name: String, val lba: Long, var size: Long, val isDir: Boolean)

    private class Iso(private val ch: FileChannel) {
        private var joliet = false
        private var rootLba = 0L
        private var rootSize = 0L

        private fun le32(d: ByteArray, o: Int): Long =
            (d[o].toLong() and 0xff) or ((d[o + 1].toLong() and 0xff) shl 8) or
            ((d[o + 2].toLong() and 0xff) shl 16) or ((d[o + 3].toLong() and 0xff) shl 24)

        private fun readAt(pos: Long, len: Int): ByteArray {
            val bb = ByteBuffer.allocate(len); var p = pos
            while (bb.hasRemaining()) { val n = ch.read(bb, p); if (n < 0) break; p += n }
            return bb.array()
        }

        init {
            var sector = 16L
            while (sector < 64) {
                val d = readAt(sector * 2048, 2048)
                if (String(d, 1, 5, Charsets.US_ASCII) != "CD001") throw Exception("This isn't a valid ISO file")
                val type = d[0].toInt()
                if (type == 255) break
                if (type == 1 && !joliet) { rootLba = le32(d, 158); rootSize = le32(d, 166) }
                if (type == 2 && d[88] == '%'.code.toByte() && d[89] == '/'.code.toByte()) { joliet = true; rootLba = le32(d, 158); rootSize = le32(d, 166) }
                sector++
            }
            if (rootLba == 0L) throw Exception("Can't read this ISO")
        }

        private fun list(lba: Long, size: Long): List<IsoEntry> {
            val data = readAt(lba * 2048, size.toInt())
            val out = ArrayList<IsoEntry>(); var i = 0; var pendingMulti = false
            while (i < data.size) {
                val len = data[i].toInt() and 0xff
                if (len == 0) { i = (i / 2048 + 1) * 2048; continue }
                val nameLen = data[i + 32].toInt() and 0xff
                val nb = data.copyOfRange(i + 33, i + 33 + nameLen)
                val flags = data[i + 25].toInt()
                if (!(nameLen == 1 && (nb[0].toInt() == 0 || nb[0].toInt() == 1))) {
                    var name = if (joliet) String(nb, Charsets.UTF_16BE) else String(nb, Charsets.US_ASCII).lowercase()
                    name = name.substringBefore(';').removeSuffix(".")
                    val sz = le32(data, i + 10)
                    if (pendingMulti && out.isNotEmpty() && out.last().name == name) out.last().size += sz
                    else out.add(IsoEntry(name, le32(data, i + 2), sz, (flags and 2) != 0))
                    pendingMulti = (flags and 0x80) != 0
                }
                i += len
            }
            return out
        }

        private fun dir(path: String): List<IsoEntry>? {
            var lba = rootLba; var size = rootSize
            for (seg in path.split("/").filter { it.isNotEmpty() }) {
                val e = list(lba, size).firstOrNull { it.isDir && it.name.equals(seg, true) } ?: return null
                lba = e.lba; size = e.size
            }
            return list(lba, size)
        }

        fun checkArch() {
            val efi = dir("EFI/BOOT")?.map { it.name.lowercase() } ?: return
            if (efi.any { it.contains("x64") } && efi.none { it.contains("aa64") })
                throw Exception("This ISO is for PCs (x86_64). Your phone needs an arm64 ISO.")
        }

        fun squashfsFiles(): List<SqFile> = listOf("casper", "live").flatMap { d ->
            (dir(d) ?: emptyList()).filter { !it.isDir && it.name.endsWith(".squashfs", true) }.map { SqFile(d, it.name, it.lba, it.size) }
        }
    }

    private fun pickIso() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, 2)
    }

    private fun fail(e: Exception) {
        status.text = "Error: ${e.message}"; progress.visibility = View.GONE; showChooser(true)
    }

    private fun startIso(uri: Uri) {
        showChooser(false); progress.visibility = View.VISIBLE; progress.isIndeterminate = true
        status.text = "Reading ISO…"
        Thread {
            try {
                val items = contentResolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                    val iso = Iso(FileInputStream(pfd.fileDescriptor).channel)
                    iso.checkArch()
                    iso.squashfsFiles()
                }
                if (items.isEmpty()) throw Exception("No system image found in this ISO. Supported: Ubuntu, Debian, Kali and similar arm64 live ISOs.")
                val auto = items.firstOrNull { it.name.equals("filesystem.squashfs", true) }
                if (auto != null) runIsoInstall(uri, items, auto)
                else ui {
                    AlertDialog.Builder(this).setTitle("Which system image?")
                        .setItems(items.map { "${it.name} (${it.size shr 20} MB)" }.toTypedArray()) { _, w -> Thread { runIsoInstall(uri, items, items[w]) }.start() }
                        .setNegativeButton("Cancel") { _, _ -> status.text = "Choose a Linux to use"; progress.visibility = View.GONE; showChooser(true) }
                        .show()
                }
            } catch (e: Exception) { ui { fail(e) } }
        }.start()
    }

    private fun runIsoInstall(uri: Uri, items: List<SqFile>, target: SqFile) {
        val layer = File(filesDir, "layer.squashfs")
        try {
            val lib = applicationInfo.nativeLibraryDir
            if (!File(lib, "libunsquashfs.so").exists()) throw Exception("ISO import isn't available in this build.")
            // layered ISOs (Ubuntu desktop): minimal.squashfs -> minimal.standard.squashfs -> minimal.standard.live.squashfs
            val parts = target.name.substringBeforeLast(".").split(".")
            val chain = (1..parts.size).mapNotNull { k ->
                val n = parts.take(k).joinToString(".") + ".squashfs"
                items.firstOrNull { it.dir == target.dir && it.name.equals(n, true) }
            }
            val total = chain.sumOf { it.size }
            if (filesDir.usableSpace < total * 7 / 2) throw Exception("Not enough free storage. Need about ${total * 7 / 2 shr 30} GB free.")
            rmrf(rootfs); rootfs.mkdirs()
            contentResolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                val ch = FileInputStream(pfd.fileDescriptor).channel
                chain.forEachIndexed { idx, f ->
                    copyRange(ch, f, layer, "Copying ${f.name} (${idx + 1}/${chain.size})")
                    ui { status.text = "Extracting ${f.name}… this can take a long time"; progress.isIndeterminate = true }
                    unsquash(layer, rootfs)
                    layer.delete()
                }
            }
            finalizeRoot(); marker.writeText("1")
            ui { startShell() }
        } catch (e: Exception) {
            layer.delete(); if (!marker.exists()) rmrf(rootfs)
            ui { fail(e) }
        }
    }

    private fun copyRange(ch: FileChannel, f: SqFile, dest: File, label: String) {
        val buf = ByteBuffer.allocate(1 shl 20)
        var pos = f.lba * 2048; var left = f.size; val total = f.size
        FileOutputStream(dest).use { out ->
            while (left > 0) {
                buf.clear(); if (left < buf.capacity()) buf.limit(left.toInt())
                val n = ch.read(buf, pos); if (n <= 0) throw Exception("The ISO file ended early")
                out.write(buf.array(), 0, n); pos += n; left -= n
                val pct = ((total - left) * 100 / total).toInt(); val done = (total - left) shr 20
                ui { progress.isIndeterminate = false; progress.progress = pct; status.text = "$label: $done / ${total shr 20} MB" }
            }
        }
    }

    private fun unsquash(file: File, dest: File) {
        val lib = applicationInfo.nativeLibraryDir
        val libs = File(filesDir, "sqlibs").apply { mkdirs() }
        try {
            assets.open("sonames.txt").bufferedReader().forEachLine { l ->
                val p = l.trim().split(" ")
                if (p.size == 2) { val link = File(libs, p[0]); link.delete(); Files.createSymbolicLink(link.toPath(), File("$lib/${p[1]}").toPath()) }
            }
        } catch (_: Exception) {}
        val pb = ProcessBuilder("$lib/libunsquashfs.so", "-f", "-no-progress", "-no-xattrs", "-d", dest.path, file.path)
        pb.environment()["LD_LIBRARY_PATH"] = libs.path + ":" + lib
        pb.redirectErrorStream(true)
        val p = pb.start()
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { l -> tail.addLast(l); if (tail.size > 6) tail.removeFirst() }
        val code = p.waitFor()
        // device-node errors are expected without root; only fail if nothing was extracted
        if (code != 0 && !File(dest, "usr").exists() && !File(dest, "bin").exists())
            throw Exception("Extraction failed: " + tail.joinToString(" ").take(300))
    }

    // rm -rf without following symlinks
    private fun rmrf(d: File) { try { ProcessBuilder("rm", "-rf", d.path).start().waitFor() } catch (_: Exception) {} }

    private fun resetLinux() {
        AlertDialog.Builder(this).setTitle("Delete this Linux?")
            .setMessage("All files inside it will be removed and you can choose another one.")
            .setPositiveButton("Delete") { _, _ ->
                sessions.forEach { it.proc?.destroy() }; sessions.clear(); counter = 0
                tabScroll.visibility = View.GONE; bottomBar.visibility = View.GONE; termPanel.visibility = View.GONE; output.text = ""
                status.text = "Deleting…"
                Thread { rmrf(rootfs); marker.delete(); archive.delete()
                    ui { status.text = "Choose a Linux to use"; showChooser(true) } }.start()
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
        status.text = "Linux ready"; progress.visibility = View.GONE; showChooser(false)
        bottomBar.visibility = View.VISIBLE; termPanel.visibility = View.VISIBLE; hero.visibility = View.GONE; status.setTextColor(ACCENT); tabScroll.visibility = View.VISIBLE
        if (hasStoragePerm()) newSession()
        else requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 3)
    }

    private fun hasStoragePerm() = checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 3 && sessions.isEmpty()) newSession()
    }

    private fun newSession() {
        val s = Session("Tab ${++counter}")
        val lib = applicationInfo.nativeLibraryDir
        val tmp = File(cacheDir, "proot").apply { mkdirs() }
        val hasBash = File(rootfs, "bin/bash").exists() || File(rootfs, "usr/bin/bash").exists()
        val cmd = mutableListOf("$lib/libproot.so", "--link2symlink", "-0", "-r", rootfs.path, "-b", "/dev", "-b", "/proc", "-b", "/sys")
        if (hasStoragePerm() && File("/storage/emulated/0").exists()) {
            File(rootfs, "sdcard").mkdirs()
            cmd += listOf("-b", "/storage/emulated/0:/sdcard")   // tablet storage shows up as /sdcard
        }
        cmd += listOf("-w", "/root", "/usr/bin/env", "-i", "HOME=/root", "TERM=dumb", "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", if (hasBash) "/bin/bash" else "/bin/sh", "-i")
        val pb = ProcessBuilder(cmd)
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
        sessions.forEachIndexed { i, s -> tabs.addView(chip(s.name, sel = i == cur) { select(i) }) }
        tabs.addView(chip("+", fg = ACCENT) { if (sessions.size < 8) newSession() })
        tabs.addView(chip("\u2715") { closeCurrent() })
        tabs.addView(chip("Reset", fg = Color.parseColor("#FF7B72")) { resetLinux() })
    }

    private fun closeCurrent() {
        if (sessions.isEmpty()) return
        val s = sessions.removeAt(cur)
        s.proc?.destroy()
        if (sessions.isEmpty()) newSession() else select(minOf(cur, sessions.size - 1))
    }

    private fun send(line: String) {
        val s = sessions.getOrNull(cur) ?: return
        if (line.isNotBlank()) { history.add(line.trim()); histIdx = history.size }
        appendOut(s, "\u276F $line")
        Thread { try { s.stdin?.write(line.toByteArray()); s.stdin?.flush() } catch (_: Exception) {} }.start()
    }
}
