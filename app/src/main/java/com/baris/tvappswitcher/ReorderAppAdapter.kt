package com.baris.tvappswitcher

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

class ReorderAppAdapter(
    private val apps: MutableList<AppInfo>,
    private val onOrderChanged: (List<AppInfo>) -> Unit,
) : RecyclerView.Adapter<ReorderAppAdapter.ViewHolder>() {
    var grabbedPosition: Int = RecyclerView.NO_POSITION

    class ViewHolder(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        val tvRank: TextView = view.findViewById(R.id.tvOrderRank)
        val ivIcon: ImageView = view.findViewById(R.id.ivReorderAppIcon)
        val tvName: TextView = view.findViewById(R.id.tvReorderAppName)
        val tvHint: TextView = view.findViewById(R.id.tvReorderHint)
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): ViewHolder {
        val view =
            LayoutInflater
                .from(parent.context)
                .inflate(R.layout.item_reorder_app, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(
        holder: ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.isEmpty()) {
            super.onBindViewHolder(holder, position, payloads)
        } else {
            bindDynamicState(holder, position)
        }
    }

    override fun onBindViewHolder(
        holder: ViewHolder,
        position: Int,
    ) {
        val app = apps[position]
        holder.ivIcon.setImageDrawable(AppRepository.getAppIcon(holder.itemView.context, app))
        holder.tvName.text = app.name
        bindDynamicState(holder, position)

        holder.itemView.setOnClickListener { v ->
            val currentPos = holder.bindingAdapterPosition
            if (currentPos == RecyclerView.NO_POSITION) return@setOnClickListener
            v.playSoundEffect(SoundEffectConstants.CLICK)
            val prevGrab = grabbedPosition
            grabbedPosition = if (grabbedPosition == currentPos) RecyclerView.NO_POSITION else currentPos
            if (prevGrab != RecyclerView.NO_POSITION && prevGrab != currentPos) {
                notifyItemChanged(prevGrab, PAYLOAD_STATE)
            }
            notifyItemChanged(currentPos, PAYLOAD_STATE)
        }

        holder.itemView.setOnKeyListener { v, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val currentPos = holder.bindingAdapterPosition
            if (currentPos == RecyclerView.NO_POSITION || grabbedPosition != currentPos) {
                return@setOnKeyListener false
            }

            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (currentPos > 0) {
                        val nextPos = currentPos - 1
                        grabbedPosition = nextPos
                        moveItem(currentPos, nextPos)
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_UP)
                        (v.parent as? RecyclerView)?.scrollToPosition(nextPos)
                        v.post { v.requestFocus() }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (currentPos < apps.size - 1) {
                        val nextPos = currentPos + 1
                        grabbedPosition = nextPos
                        moveItem(currentPos, nextPos)
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN)
                        (v.parent as? RecyclerView)?.scrollToPosition(nextPos)
                        v.post { v.requestFocus() }
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    grabbedPosition = RecyclerView.NO_POSITION
                    notifyItemChanged(currentPos, PAYLOAD_STATE)
                    true
                }
                else -> false
            }
        }
    }

    private fun bindDynamicState(
        holder: ViewHolder,
        position: Int,
    ) {
        val ctx = holder.itemView.context
        val isGrabbed = position == grabbedPosition
        holder.tvRank.text = "#${position + 1}"
        holder.itemView.isActivated = isGrabbed
        holder.tvHint.text =
            ctx.getString(
                if (isGrabbed) R.string.reorder_hint_grabbed else R.string.reorder_hint_focus,
            )
        holder.tvHint.setTextColor(
            ContextCompat.getColor(
                ctx,
                if (isGrabbed) R.color.accent_primary else R.color.text_muted,
            ),
        )
        holder.itemView.setBackgroundResource(
            if (isGrabbed) R.drawable.bg_settings_row_focused else R.drawable.selector_app_list_item,
        )
        val scale = if (isGrabbed) 1.02f else 1.0f
        holder.itemView.scaleX = scale
        holder.itemView.scaleY = scale
    }

    fun moveItem(
        fromPos: Int,
        toPos: Int,
    ) {
        if (fromPos == toPos || fromPos !in 0 until apps.size || toPos !in 0 until apps.size) return
        val item = apps.removeAt(fromPos)
        apps.add(toPos, item)
        notifyItemMoved(fromPos, toPos)
        val minPos = minOf(fromPos, toPos)
        val count = maxOf(fromPos, toPos) - minPos + 1
        notifyItemRangeChanged(minPos, count, PAYLOAD_STATE)
        onOrderChanged(apps)
    }

    override fun getItemCount() = apps.size

    private companion object {
        const val PAYLOAD_STATE = "payload_state"
    }
}
