package com.irremote.tv

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView

/** Pick the TV brand, or fall back to trying every code. */
class BrandsActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val adapter = ArrayAdapter(this, R.layout.item_brand, Codes.load(this).map { it.name }.sortedBy { it.lowercase() })
        val list = ListView(this).apply {
            this.adapter = adapter
            setOnItemClickListener { _, _, position, _ -> FinderActivity.start(this@BrandsActivity, adapter.getItem(position)) }
        }
        val search = EditText(this).apply {
            hint = getString(R.string.search_brand)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) = adapter.filter.filter(s.trim())
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
            })
        }
        val header = row().apply {
            addView(iconButton(R.drawable.ic_back, getString(R.string.key_back), 0) { finish() }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addWeighted(label(getString(R.string.choose_brand), 20f))
        }
        setInsetContent(column().apply {
            addFull(header)
            addFull(column().apply {
                setPadding(dp(16), 0, dp(16), dp(8))
                addFull(textButton(getString(R.string.not_listed)) { FinderActivity.start(this@BrandsActivity, null) })
                addFull(search, 8)
            })
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        })
    }
}
