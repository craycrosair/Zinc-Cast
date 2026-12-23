package com.zinccast.app.ui.screens

import android.content.Context
import android.text.method.LinkMovementMethod
import androidx.core.text.HtmlCompat
import com.zinccast.app.R
import com.zinccast.app.core.Edition
import com.zinccast.app.core.Licences
import com.zinccast.app.core.PrivacyPolicy
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins

private fun asset(context: Context, name: String): String? =
    runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()

/** The store version carries every licence text (scripts/store_licences.py); other builds the notices that must be there. */
internal fun showLicences(context: Context) {
    val all = asset(context, Licences.FILE)?.let(Licences::parse).orEmpty()
    ZincSheet(context, "Licences").apply {
        for (e in Licences.NOTICES) {
            body.addView(Zui.text(context, ZType.BODY_STRONG, value = e.parts).margins(top = 8, bottom = 2))
            body.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, e.text).apply { setTextIsSelectable(true) }.margins(bottom = 8))
        }
        if (all.isNotEmpty()) body.addView(Zui.text(context, ZType.BODY_STRONG, value = "All licence texts").margins(top = 16, bottom = 8))
        for (e in all) {
            body.addView(Zui.listRow(context, null, e.licence, e.parts) {
                ZincSheet(context, e.licence, e.parts, fullHeight = true).apply {
                    body.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, e.text).apply { setTextIsSelectable(true) })
                }.show()
            }.margins(bottom = 8))
        }
    }.show()
}

/** The same text as on the web page that Play links to: both come from privacy-policy.html. */
internal fun showPrivacyPolicy(context: Context) {
    val html = PrivacyPolicy.body(asset(context, PrivacyPolicy.FILE) ?: return, Edition.NAME, Edition.publisher, Edition.publisherEmail)
    ZincSheet(context, "Privacy policy", Edition.privacyPolicyUrl.ifEmpty { null }, fullHeight = true).apply {
        body.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "").apply {
            text = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT)
            setLinkTextColor(context.getColor(R.color.zinc_accent_text))
            movementMethod = LinkMovementMethod.getInstance()
        })
    }.show()
}
