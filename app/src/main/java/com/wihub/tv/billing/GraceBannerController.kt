package com.wihub.tv.billing

import android.app.Activity
import android.view.View
import android.widget.TextView
import com.wihub.tv.R

/**
 * Binds a reusable `view_grace_banner.xml` instance to the current [BillingSnapshot].
 * Visible ONLY during [AccessState.GRACE_PERIOD] (days +1 to +7 after expiration).
 */
object GraceBannerController {

    fun bind(activity: Activity, bannerRoot: View?, snapshot: BillingSnapshot) {
        val root = bannerRoot ?: return
        if (!snapshot.shouldShowGraceBanner) {
            root.visibility = View.GONE
            return
        }

        val textView = root.findViewById<TextView>(R.id.graceBannerText)
        val actionBtn = root.findViewById<TextView>(R.id.btnGraceSupportNow)
        val days = snapshot.graceDaysRemaining.coerceAtLeast(1)
        val dayLabel = if (days == 1) "1 dia restante" else "$days dias restantes"
        textView?.text =
            "Seu mês terminou · $dayLabel de carência · Apoie com o valor que puder (a partir de R$ 1) para manter o streaming ativo"

        actionBtn?.setOnClickListener {
            BillingManager.openAccountOrSupport(activity)
        }
        root.visibility = View.VISIBLE
    }
}
