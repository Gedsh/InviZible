/*
    This file is part of InviZible Pro.

    InviZible Pro is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    InviZible Pro is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with InviZible Pro.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2019-2026 by Garmatin Oleksandr invizible.soft@gmail.com
 */

package pan.alexander.tordnscrypt.settings.firewall.adapter

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.UiThread
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import pan.alexander.tordnscrypt.R
import pan.alexander.tordnscrypt.domain.preferences.PreferenceRepository
import pan.alexander.tordnscrypt.modules.ModulesStatus
import pan.alexander.tordnscrypt.settings.firewall.FirewallAppModel
import pan.alexander.tordnscrypt.settings.firewall.toIntSet
import pan.alexander.tordnscrypt.utils.apps.AppIconLoader
import pan.alexander.tordnscrypt.domain.apps.InstalledAppsRepository
import pan.alexander.tordnscrypt.utils.enums.OperationMode
import pan.alexander.tordnscrypt.utils.logger.Logger.loge
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.APPS_NEWLY_INSTALLED
import pan.alexander.tordnscrypt.utils.preferences.PreferenceKeys.FIREWALL_SHOWS_ALL_APPS
import java.util.Locale

class FirewallAdapter(
    context: Context,
    defaultPreferences: SharedPreferences,
    private val preferences: PreferenceRepository,
    appsRepository: dagger.Lazy<InstalledAppsRepository>,
    private val canEditApps: () -> Boolean,
    private val onLanClicked: (uid: Int) -> Unit,
    private val onWiFiClicked: (uid: Int) -> Unit,
    private val onGsmClicked: (uid: Int) -> Unit,
    private val onRoamingClicked: (uid: Int) -> Unit,
    private val onVpnClicked: (uid: Int) -> Unit,
    private val onSortFinished: () -> Unit,
    private val onItemsCommitted: () -> Unit = {}
) : RecyclerView.Adapter<FirewallAdapter.FirewallViewHolder>() {

    private val icons = AppIconLoader(
        context,
        appsRepository,
        iconSize = context.resources.getDimensionPixelSize(R.dimen.firewall_app_icon_size)
    )

    private val diff = AsyncListDiffer(this, FirewallAdapterRecyclerItemDiffCallback())
    private var submittedItems: List<AdapterItem> = emptyList()

    private val appsNewlyInstalledSavedSet =
        preferences.getStringSetPreference(APPS_NEWLY_INSTALLED).toIntSet()
            .toMutableSet()
            .also { preferences.setStringSetPreference(APPS_NEWLY_INSTALLED, setOf()) }
    private val showAllApps = defaultPreferences.getBoolean(FIREWALL_SHOWS_ALL_APPS, false)

    private val comparatorByName: Comparator<AdapterItem> = compareBy(
        { !it.bypassed || isRootMode() },
        { !it.newlyInstalled },
        { !it.hasAllowedTraffic() },
        { it.unselectedStateOrder() },
        { it.label.lowercase(Locale.getDefault()) }
    )

    private val comparatorByUid: Comparator<AdapterItem> = compareBy(
        { !it.bypassed || isRootMode() },
        { !it.newlyInstalled },
        { !it.hasAllowedTraffic() },
        { it.unselectedStateOrder() },
        { it.uid }
    )

    private fun isRootMode() = ModulesStatus.getInstance().mode == OperationMode.ROOT_MODE

    private fun AdapterItem.hasAllowedTraffic() =
        lan || wifi || gsm || roaming || (vpn && isRootMode())

    private fun AdapterItem.unselectedStateOrder() = when {
        (bypassed && !isRootMode()) || newlyInstalled || hasAllowedTraffic() -> 0
        archived -> 2
        disabled -> 1
        else -> 0
    }

    @UiThread
    fun updateItems(firewallApps: Set<FirewallAppModel>, sortMethod: SortMethod, scrollToTop: Boolean = true) {
        val discovered = preferences.getStringSetPreference(APPS_NEWLY_INSTALLED).toIntSet()
        if (discovered.isNotEmpty()) {
            appsNewlyInstalledSavedSet.addAll(discovered)
            preferences.setStringSetPreference(APPS_NEWLY_INSTALLED, setOf())
        }
        submitItems(
            firewallApps.map {
                AdapterItem(
                    uid = it.applicationData.uid,
                    label = it.applicationData.toString(),
                    pack = it.applicationData.pack,
                    system = it.applicationData.system,
                    archived = it.applicationData.archived,
                    disabled = it.applicationData.disabled,
                    user = it.applicationData.user,
                    hasInternetPermission = it.applicationData.hasInternetPermission,
                    lan = it.allowLan,
                    wifi = it.allowWifi,
                    gsm = it.allowGsm,
                    roaming = it.allowRoaming,
                    vpn = it.allowVPN,
                    newlyInstalled = appsNewlyInstalledSavedSet.contains(it.applicationData.uid),
                    bypassed = it.bypassVPN
                )
            }.filter {
                showAllApps || it.hasInternetPermission || it.system
            }.sortedWith(
                when (sortMethod) {
                    SortMethod.BY_NAME -> comparatorByName
                    SortMethod.BY_UID -> comparatorByUid
                }
            ), scrollToTop
        )
    }

    private fun submitItems(items: List<AdapterItem>, scrollToTop: Boolean) {
        submittedItems = items
        diff.submitList(items) {
            onItemsCommitted()
            if (scrollToTop) {
                onSortFinished()
            }
        }
    }

    fun sortByName() {
        submitItems(submittedItems.sortedWith(comparatorByName), scrollToTop = true)
    }

    fun sortByUid() {
        submitItems(submittedItems.sortedWith(comparatorByUid), scrollToTop = true)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FirewallViewHolder {
        val itemView = try {
            LayoutInflater.from(parent.context).inflate(R.layout.item_firewall, parent, false)
        } catch (e: Exception) {
            loge("FirewallAdapter onCreateViewHolder", e)
            throw e
        }

        val modulesStatus = ModulesStatus.getInstance()
        if (modulesStatus.mode == OperationMode.VPN_MODE) {
            itemView.findViewById<ImageButton>(R.id.btnVpnFirewall).visibility = View.GONE
        }

        return FirewallViewHolder(itemView)
    }

    override fun onBindViewHolder(holder: FirewallViewHolder, position: Int) {
        holder.bind(position)
    }

    override fun onViewAttachedToWindow(holder: FirewallViewHolder) {
        super.onViewAttachedToWindow(holder)
        holder.bindIcon()
    }

    override fun onViewDetachedFromWindow(holder: FirewallViewHolder) {
        holder.clearIcon()
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: FirewallViewHolder) {
        holder.clearIcon()
        super.onViewRecycled(holder)
    }

    fun refreshIcons(list: RecyclerView) {
        icons.clearCache()
        for (index in 0 until list.childCount) {
            (list.getChildViewHolder(list.getChildAt(index)) as? FirewallViewHolder)?.bindIcon()
        }
    }

    fun close() {
        icons.close()
    }

    override fun getItemCount(): Int {
        return diff.currentList.size
    }

    private fun getItem(position: Int): AdapterItem {
        return diff.currentList[position]
    }

    private val colorIconGreen by lazy {
        ContextCompat.getColor(context, R.color.colorIconGreen)
    }
    private val colorIconWhite by lazy {
        ContextCompat.getColor(context, R.color.colorWhite)
    }
    private val colorRed by lazy {
        ContextCompat.getColor(context, R.color.colorAlert)
    }
    private val colorBlack by lazy {
        ContextCompat.getColor(context, R.color.textModuleStatusColorStopped)
    }
    private val colorGreen by lazy {
        ContextCompat.getColor(context, R.color.userAppWithoutInternetPermission)
    }
    private val colorBrown by lazy {
        ContextCompat.getColor(context, R.color.systemAppWithoutInternetPermission)
    }

    inner class FirewallViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView),
        View.OnClickListener {
        val context: Context = itemView.context

        private val cardAppFirewall = itemView.findViewById<MaterialCardView>(R.id.cardAppFirewall)
        private val tvExcludedEntirely = itemView.findViewById<TextView>(R.id.tvExcludedEntirely)
        private val imgAppIconFirewall = itemView.findViewById<ImageView>(R.id.imgAppIconFirewall)
        private val btnLanFirewall = itemView.findViewById<AppCompatImageButton>(R.id.btnLanFirewall)
            ?.also { it.setOnClickListener(this) }
        private val btnWifiFirewall = itemView.findViewById<AppCompatImageButton>(R.id.btnWifiFirewall)
            ?.also { it.setOnClickListener(this) }
        private val btnGsmFirewall = itemView.findViewById<AppCompatImageButton>(R.id.btnGsmFirewall)
            ?.also { it.setOnClickListener(this) }
        private val btnRoamingFirewall = itemView.findViewById<AppCompatImageButton>(R.id.btnRoamingFirewall)
            ?.also { it.setOnClickListener(this) }
        private val btnVpnFirewall = itemView.findViewById<AppCompatImageButton>(R.id.btnVpnFirewall)
            ?.also { it.setOnClickListener(this) }
        private val tvAppName = itemView.findViewById<TextView>(R.id.tvAppName)

        fun bindIcon() {
            val view = imgAppIconFirewall ?: return
            val position = bindingAdapterPosition
            if (itemView.isAttachedToWindow && position != RecyclerView.NO_POSITION) {
                val item = getItem(position)
                icons.load(view, item.pack, item.uid)
            } else {
                icons.clear(view)
            }
        }

        fun clearIcon() {
            imgAppIconFirewall?.let { icons.clear(it) }
        }

        fun bind(position: Int) {

            if (position < 0 || position > itemCount - 1) {
                return
            }

            val appFirewall = getItem(position)

            cardAppFirewall?.strokeColor = if (appFirewall.bypassed) colorRed else Color.TRANSPARENT
            tvExcludedEntirely.visibility = if (appFirewall.bypassed) View.VISIBLE else View.GONE
            bindIcon()
            val description = StringBuilder().apply {
                append(appFirewall.label)
                if (appFirewall.user > 0) {
                    append(" ").append("\u00B7").append(" ")
                    append("User").append(" ").append(appFirewall.user)
                }
                if (appFirewall.uid >= 0) {
                    append(" ").append("\u00B7").append(" ")
                    append("UID").append(" ").append(appFirewall.uid)
                }
                if (appFirewall.archived) {
                    append(" · ").append(context.getString(R.string.app_state_archived))
                } else if (appFirewall.disabled) {
                    append(" · ").append(context.getString(R.string.app_state_disabled))
                }
            }
            if (android.os.Build.VERSION.SDK_INT > android.os.Build.VERSION_CODES.M) {
                tvAppName?.text = Html.fromHtml(description.toString(), Html.FROM_HTML_MODE_COMPACT)
            } else {
                @Suppress("DEPRECATION")
                tvAppName?.text = Html.fromHtml(description.toString())
            }
            when {
                appFirewall.system && appFirewall.hasInternetPermission ->
                    tvAppName?.setTextColor(colorRed)
                appFirewall.system -> tvAppName.setTextColor(colorBrown)
                !appFirewall.hasInternetPermission ->
                    tvAppName?.setTextColor(colorGreen)
                else -> tvAppName?.setTextColor(colorBlack)
            }

            btnLanFirewall?.apply {
                when{
                    appFirewall.bypassed -> {
                        setTint(colorIconGreen)
                    }
                    appFirewall.lan -> {
                        setTint(colorIconGreen)
                    }
                    else -> {
                        setTint(colorIconWhite)
                    }
                }
            }

            btnWifiFirewall?.apply {
                when{
                    appFirewall.bypassed -> {
                        setTint(colorIconGreen)
                    }
                    appFirewall.wifi -> {
                        setTint(colorIconGreen)
                    }
                    else -> {
                        setTint(colorIconWhite)
                    }
                }
            }

            btnGsmFirewall?.apply {
                when{
                    appFirewall.bypassed -> {
                        setTint(colorIconGreen)
                    }
                    appFirewall.gsm -> {
                        isEnabled = true
                        setTint(colorIconGreen)
                    }
                    else -> {
                        isEnabled = true
                        setTint(colorIconWhite)
                    }
                }
            }

            btnRoamingFirewall?.apply {
                when{
                    appFirewall.bypassed -> {
                        setTint(colorIconGreen)
                    }
                    appFirewall.roaming -> {
                        setTint(colorIconGreen)
                    }
                    else -> {
                        setTint(colorIconWhite)
                    }
                }
            }

            btnVpnFirewall?.apply {
                when{
                    appFirewall.bypassed -> {
                        setTint(colorIconGreen)
                    }
                    appFirewall.vpn -> {
                        setTint(colorIconGreen)
                    }
                    else -> {
                        setTint(colorIconWhite)
                    }
                }
            }
        }

        @SuppressLint("NotifyDataSetChanged")
        override fun onClick(v: View?) {
            if (!canEditApps()) {
                return
            }
            val id = v?.id
            val position = bindingAdapterPosition

            if (id == null || position < 0 || position > itemCount - 1) {
                return
            }

            val item = getItem(position)

            when (id) {
                R.id.btnLanFirewall -> {
                    item.lan = !item.lan
                    onLanClicked(item.uid)
                }
                R.id.btnWifiFirewall -> {
                    item.wifi = !item.wifi
                    onWiFiClicked(item.uid)
                }
                R.id.btnGsmFirewall -> {
                    item.gsm = !item.gsm
                    onGsmClicked(item.uid)
                }
                R.id.btnRoamingFirewall -> {
                    item.roaming = !item.roaming
                    onRoamingClicked(item.uid)
                }
                R.id.btnVpnFirewall -> {
                    item.vpn = !item.vpn
                    onVpnClicked(item.uid)
                }
                else -> {
                    loge("FirewallAdapter unknown id onclick $id"); return
                }
            }
            notifyItemChanged(position)
        }
    }

    private fun AppCompatImageButton.setTint(color: Int) {
        setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
    }

    enum class SortMethod {
        BY_NAME,
        BY_UID
    }

    data class AdapterItem(
        val uid: Int,
        val label: String,
        val pack: String,
        val system: Boolean,
        val archived: Boolean,
        val disabled: Boolean,
        val user: Int,
        val hasInternetPermission: Boolean,
        var lan: Boolean,
        var wifi: Boolean,
        var gsm: Boolean,
        var roaming: Boolean,
        var vpn: Boolean,
        val newlyInstalled: Boolean,
        val bypassed: Boolean
    )
}
