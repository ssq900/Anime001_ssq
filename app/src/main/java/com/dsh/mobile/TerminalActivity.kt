package com.dsh.mobile

import android.graphics.Color
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class TerminalActivity : AppCompatActivity() {
    private lateinit var outputView: TextView
    private lateinit var inputView: EditText
    private lateinit var scrollView: ScrollView
    private val nodeFile by lazy { TermuxInstaller.install(this) }
    private val homeDir by lazy { File(filesDir, "home") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        
        scrollView = ScrollView(this)
        outputView = TextView(this).apply {
            setTextColor(Color.parseColor("#00ff00")) // 极客绿
            textSize = 12f
            setPadding(16, 16, 16, 16)
            text = "=== DSH Native Terminal (via Node) ===\n"
        }
        scrollView.addView(outputView)
        layout.addView(scrollView, LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)

        inputView = EditText(this).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "输入命令回车执行..."
            setBackgroundColor(Color.parseColor("#1e293b"))
            setPadding(16, 16, 16, 16)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    execCommand(text.toString())
                    text.clear()
                    true
                } else false
            }
        }
        layout.addView(inputView)
        setContentView(layout)
    }

    private fun execCommand(cmd: String) {
        if (cmd.isBlank()) return
        outputView.append("\n$ $cmd\n")
        
        // 核心：用 Node.js 代理执行系统命令
        val jsCode = """
            const { exec } = require('child_process');
            exec(process.argv[1], { cwd: process.cwd(), env: { ...process.env, PATH: process.cwd() } }, (err, stdout, stderr) => {
                if (stdout) process.stdout.write(stdout);
                if (stderr) process.stderr.write(stderr);
                if (err) process.stderr.write(err.message);
            });
        """.trimIndent()

        // 将用户输入作为 argv[1] 传入，彻底杜绝 JS 字符串拼接注入
        val pb = ProcessBuilder(nodeFile.absolutePath, "-e", jsCode, cmd)
        pb.directory(homeDir)
        
        Thread {
            try {
                val process = pb.start()
                val reader = process.inputStream.bufferedReader()
                val errReader = process.errorStream.bufferedReader()
                
                var line = reader.readLine()
                while (line != null) {
                    val finalLine = line
                    runOnUiThread { 
                        outputView.append("$finalLine\n")
                        scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) } 
                    }
                    line = reader.readLine()
                }
                
                var errLine = errReader.readLine()
                while (errLine != null) {
                    val finalErr = errLine
                    runOnUiThread { 
                        outputView.append("$finalErr\n")
                        scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) } 
                    }
                    errLine = errReader.readLine()
                }
                process.waitFor()
            } catch (e: Exception) {
                runOnUiThread { outputView.append("执行异常: ${e.message}\n") }
            }
        }.start()
    }
}
