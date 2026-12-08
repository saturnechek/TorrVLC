package com.torr.vlc.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.torr.vlc.R
import com.torr.vlc.data.RecentItem
import com.torr.vlc.util.Fmt

class RecentAdapter(
    private val click: (RecentItem) -> Unit,
    private val longClick: (RecentItem) -> Unit
) : RecyclerView.Adapter<RecentAdapter.VH>() {

    private val items = ArrayList<RecentItem>()

    fun submit(list: List<RecentItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_recent, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.badge.text = item.badge
        holder.title.text = item.displayTitle
        val sub = buildString {
            if (!item.episodeTitle.isNullOrBlank()) append(item.episodeTitle)
            else if (item.episode != null && item.season != null) {
                append("Сезон ").append(item.season).append(" · серия ").append(item.episode)
            }
            if (isEmpty() && item.title.isNotBlank() && item.title != item.displayTitle) append(item.title)
        }
        holder.subtitle.text = sub
        holder.subtitle.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
        holder.progress.progress = item.progress
        holder.remaining.text = when {
            item.durationMs <= 0 -> ""
            item.positionMs <= 5_000 -> "не начато"
            item.remaining < 60_000 -> "почти конец"
            else -> "ещё ${Fmt.time(item.remaining)}"
        }
        holder.itemView.setOnClickListener { click(item) }
        holder.itemView.setOnLongClickListener {
            longClick(item)
            true
        }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val badge: TextView = v.findViewById(R.id.badge)
        val title: TextView = v.findViewById(R.id.title)
        val subtitle: TextView = v.findViewById(R.id.subtitle)
        val progress: ProgressBar = v.findViewById(R.id.progress)
        val remaining: TextView = v.findViewById(R.id.remaining)
    }
}
