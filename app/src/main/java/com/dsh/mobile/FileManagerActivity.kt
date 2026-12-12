package com.dsh.mobile

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class FileManagerActivity : AppCompatActivity() {
    private lateinit var listView: ListView
    private lateinit var pathText: TextView
    private var currentDir: File = File(filesDir, "home")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0f172a"))
        }
        
        pathText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(24, 48, 24, 24)
            setBackgroundColor(Color.parseColor("#1e293b"))
        }
        layout.addView(pathText)

        listView = ListView(this)
        layout.addView(listView, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
        
        setContentView(layout)
        loadDir(currentDir)
    }

    private fun loadDir(dir: File) {
        currentDir = dir
        pathText.text = dir.absolutePath.replace(filesDir.absolutePath, "~")
        
        val files = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: emptyList()
        val names = mutableListOf<String>()
        if (dir != File(filesDir, "home") && dir.parentFile != null) {
            names.add("../ (返回上级)")
        }
        files.forEach { f -> names.add(if (f.isDirectory) "📁 ${f.name}" else "📄 ${f.name}") }

        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, names) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(Color.parseColor("#e2e8f0"))
                v.textSize = 16f
                v.setPadding(24, 24, 24, 24)
                return v
            }
        }
        listView.adapter = adapter

        listView.setOnItemClickListener { _, _, position, _ ->
            if (names[position].startsWith("..")) {
                loadDir(dir.parentFile!!)
            } else {
                val file = files.getOrNull(if (dir == File(filesDir, "home")) position else position - 1)
                if (file != null) {
                    if (file.isDirectory) loadDir(file)
                    else showFileOptions(file)
                }
            }
        }
    }

    private fun showFileOptions(file: File) {
        val options = arrayOf("查看/编辑", "删除")
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options) { _, which ->
                if (which == 0) editFile(file)
                else {
                    file.delete()
                    loadDir(currentDir)
                }
            }.show()
    }

    private fun editFile(file: File) {
        if (file.length() > 1024 * 1024) {
            Toast.makeText(this, "文件过大，暂不支持编辑", Toast.LENGTH_SHORT).show()
            return
        }
        val content = try { file.readText() } catch (e: Exception) { "读取失败: ${e.message}" }
        val editText = EditText(this).apply {
            setText(content)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1e293b"))
            setPadding(24, 24, 24, 24)
            minLines = 10
        }
        AlertDialog.Builder(this)
            .setTitle("编辑: ${file.name}")
            .setView(editText)
            .setPositiveButton("保存") { _, _ ->
                try {
                    file.writeText(editText.text.toString())
                    Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "保存失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
