package com.example.wifimapper.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.wifimapper.R
import com.example.wifimapper.data.NetworkItem
import com.example.wifimapper.databinding.ItemNetworkBinding
import com.example.wifimapper.util.WifiUtils

/** Adaptador de la lista de redes (con animaciones automáticas al cambiar). */
class NetworkAdapter(
    private val onClick: (NetworkItem) -> Unit,
) : ListAdapter<NetworkItem, NetworkAdapter.Holder>(DIFF) {

    /** Hora de referencia para los textos "hace X". */
    var nowMs: Long = System.currentTimeMillis()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemNetworkBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position), nowMs, onClick)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_TIME)) {
            holder.bindTime(getItem(position), nowMs)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    /** Refresca solo los textos de tiempo, sin redibujar toda la fila. */
    fun refreshTimes(now: Long) {
        nowMs = now
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, PAYLOAD_TIME)
    }

    class Holder(private val b: ItemNetworkBinding) : RecyclerView.ViewHolder(b.root) {

        fun bind(item: NetworkItem, now: Long, onClick: (NetworkItem) -> Unit) {
            val ctx = b.root.context
            val bandColor = ContextCompat.getColor(ctx, UiFormat.bandColorRes(item.band))

            b.bandStripe.setBackgroundColor(bandColor)
            b.tvSsid.text = UiFormat.ssid(ctx, item.ssid)
            b.tvRssi.text = ctx.getString(R.string.rssi_value, item.rssi)
            b.tvBssid.text = item.bssid
            b.tvBand.text = UiFormat.bandLabel(ctx, item.band)
            b.tvChannel.text = if (item.channel > 0) ctx.getString(R.string.channel_value, item.channel) else ""
            b.tvChannel.visibility = if (item.channel > 0) View.VISIBLE else View.GONE

            val risky = WifiUtils.isRisky(item.security)
            val secColor = if (risky) {
                ContextCompat.getColor(ctx, R.color.wm_risk)
            } else {
                ContextCompat.getColor(ctx, R.color.wm_on_surface_variant)
            }
            val icon = when {
                WifiUtils.isOpen(item.security) -> R.drawable.ic_lock_open_small
                risky -> R.drawable.ic_warning_small
                else -> R.drawable.ic_lock_small
            }
            b.tvSecurity.text = UiFormat.securityLabel(ctx, item.security)
            b.tvSecurity.setTextColor(secColor)
            b.tvSecurity.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            TextViewCompat.setCompoundDrawableTintList(b.tvSecurity, ColorStateList.valueOf(secColor))

            b.tvStandard.text = item.standard ?: ""
            b.tvStandard.visibility = if (item.standard.isNullOrEmpty()) View.GONE else View.VISIBLE

            b.signal.level = if (item.inRange) WifiUtils.signalLevel(item.rssi) else 0
            bindTime(item, now)

            b.root.contentDescription = ctx.getString(
                R.string.network_row_description,
                UiFormat.ssid(ctx, item.ssid),
                item.rssi,
                UiFormat.bandLabel(ctx, item.band),
                UiFormat.securityLabel(ctx, item.security),
            )
            b.root.setOnClickListener { onClick(item) }
        }

        fun bindTime(item: NetworkItem, now: Long) {
            val ctx = b.root.context
            b.tvDistance.text = if (item.inRange) {
                ctx.getString(R.string.distance_value, WifiUtils.formatDistance(item.distanceM))
            } else {
                ctx.getString(R.string.seen_ago, UiFormat.duration(ctx, now - item.lastSeenMs))
            }
            b.root.alpha = if (item.inRange) 1f else 0.55f
        }
    }

    companion object {
        private const val PAYLOAD_TIME = "tiempo"

        private val DIFF = object : DiffUtil.ItemCallback<NetworkItem>() {
            override fun areItemsTheSame(oldItem: NetworkItem, newItem: NetworkItem) = oldItem.bssid == newItem.bssid
            override fun areContentsTheSame(oldItem: NetworkItem, newItem: NetworkItem) = oldItem == newItem
        }
    }
}
