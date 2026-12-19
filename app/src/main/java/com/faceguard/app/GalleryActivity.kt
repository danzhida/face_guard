package com.faceguard.app

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.faceguard.app.databinding.ActivityGalleryBinding

/** 人脸库独立页：列出本机已注册的模板，可逐个删除。 */
class GalleryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGalleryBinding
    private val gallery by lazy { Gallery(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBack.setOnClickListener { finish() }
        load()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        val names = gallery.names()
        binding.tvCount.text = "${names.size} 人"
        binding.personList.removeAllViews()
        binding.empty.visibility = if (names.isEmpty()) View.VISIBLE else View.GONE

        val dp = resources.displayMetrics.density
        for (name in names) {
            val row = layoutInflater.inflate(R.layout.item_gallery_person, binding.personList, false)
            val avatar = row.findViewById<TextView>(R.id.tvAvatar)
            avatar.text = name.take(1)
            avatar.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF3DDC84.toInt())
            }
            row.findViewById<TextView>(R.id.tvName).text = name
            row.findViewById<TextView>(R.id.tvMeta).text = "512 维特征 · 本机存储"
            row.findViewById<View>(R.id.btnDelete).setOnClickListener { confirmDelete(name) }
            binding.personList.addView(row)
        }
    }

    private fun confirmDelete(name: String) {
        android.app.AlertDialog.Builder(this, com.google.android.material.R.style.Theme_Material3_Dark_Dialog_Alert)
            .setTitle("删除 $name ？")
            .setMessage("删除后该人再出现在画面里会显示为陌生人，需要重新注册。")
            .setPositiveButton("删除") { _, _ ->
                gallery.remove(name)
                load()
                Toast.makeText(this, "已删除 $name", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
