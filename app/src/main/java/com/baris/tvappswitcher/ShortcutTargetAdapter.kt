package com.baris.tvappswitcher

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.recyclerview.widget.RecyclerView

class ShortcutTargetAdapter(
    actions: List<SystemAction>,
    apps: List<AppInfo>,
    private val onClick: (ShortcutTarget) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    sealed class Item {
        data class Header(
            @param:StringRes val titleRes: Int,
        ) : Item()

        data class ActionItem(
            val action: SystemAction,
        ) : Item()

        data class AppItem(
            val app: AppInfo,
        ) : Item()
    }

    internal val items: List<Item> =
        buildList {
            if (actions.isNotEmpty()) {
                add(Item.Header(R.string.section_system_actions))
                actions.forEach { add(Item.ActionItem(it)) }
            }
            if (apps.isNotEmpty()) {
                add(Item.Header(R.string.section_apps))
                apps.forEach { add(Item.AppItem(it)) }
            }
        }

    class HeaderViewHolder(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        val tvHeader: TextView = view.findViewById(R.id.tvSectionHeader)
    }

    class TargetViewHolder(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.ivAppIcon)
        val tvName: TextView = view.findViewById(R.id.tvAppName)
    }

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is Item.Header -> VIEW_TYPE_HEADER
        is Item.ActionItem -> VIEW_TYPE_ACTION
        is Item.AppItem -> VIEW_TYPE_APP
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> {
                HeaderViewHolder(inflater.inflate(R.layout.item_section_header, parent, false))
            }
            else -> {
                TargetViewHolder(inflater.inflate(R.layout.item_app, parent, false))
            }
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
    ) {
        when (val item = items[position]) {
            is Item.Header -> {
                (holder as HeaderViewHolder).tvHeader.setText(item.titleRes)
            }
            is Item.ActionItem -> {
                val targetHolder = holder as TargetViewHolder
                val action = item.action
                val iconPadding = (8 * targetHolder.ivIcon.resources.displayMetrics.density).toInt()
                targetHolder.ivIcon.setTag(R.id.tag_icon_package, action.id)
                targetHolder.ivIcon.setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
                targetHolder.ivIcon.setImageResource(action.iconRes)
                targetHolder.tvName.setText(action.labelRes)
                targetHolder.itemView.setOnClickListener {
                    val pos = targetHolder.bindingAdapterPosition
                    val clicked = items.getOrNull(pos) as? Item.ActionItem ?: return@setOnClickListener
                    onClick(ShortcutTarget.Action(clicked.action))
                }
            }
            is Item.AppItem -> {
                val targetHolder = holder as TargetViewHolder
                val app = item.app
                targetHolder.ivIcon.setPadding(0, 0, 0, 0)
                AppRepository.bindAppIcon(targetHolder.ivIcon, app)
                targetHolder.tvName.text = app.name
                targetHolder.itemView.setOnClickListener {
                    val pos = targetHolder.bindingAdapterPosition
                    val clicked = items.getOrNull(pos) as? Item.AppItem ?: return@setOnClickListener
                    onClick(ShortcutTarget.App(clicked.app))
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_ACTION = 1
        const val VIEW_TYPE_APP = 2
    }
}
