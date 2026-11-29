package com.offline.glosscam

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView

class PhotoAdapter : RecyclerView.Adapter<PhotoAdapter.VH>() {

    class VH(val iv: ImageView) : RecyclerView.ViewHolder(iv)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_photo, parent, false) as ImageView
        return VH(v)
    }

    override fun getItemCount(): Int = Vault.count

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = Vault.at(position)
        if (b != null && !b.isRecycled) holder.iv.setImageBitmap(b)
        else holder.iv.setImageDrawable(null)
    }

    override fun onViewRecycled(holder: VH) {
        holder.iv.setImageDrawable(null)
    }
}
