package com.nuvio.tv.ui.screens.settings
import com.nuvio.vpn.android.R as VpnR
internal val vpnSectionTitle = VpnR.string.vpn_profiles_title
internal fun SettingsSearchGroup.vpnSearchRows() {
    row(VpnR.string.vpn_wireguard_title, VpnR.string.vpn_wireguard_detail)
    row(VpnR.string.vpn_openvpn_title, VpnR.string.vpn_openvpn_detail)
    row(VpnR.string.vpn_scope_title)
    row(VpnR.string.vpn_apply_title)
    row(VpnR.string.vpn_allow_lan, VpnR.string.vpn_allow_lan_detail)
}
