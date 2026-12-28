package com.nuvio.tv.ui.screens.settings
import org.junit.Assert.*
import org.junit.Test
class SettingsCatalogTest {
 @Test fun basicSettingsOrderAndVisibility() {
  val categories = visibleSettingsCategories(true, true, false, true)
  assertTrue(SettingsCategory.PROFILES in categories)
  assertTrue(SettingsCategory.CONNECT in categories)
  assertFalse(SettingsCategory.VPN in categories)
  assertFalse(SettingsCategory.EXPERIENCE in categories)
  assertEquals(SettingsCategory.CONTENT_DISCOVERY, categories[categories.indexOf(SettingsCategory.WATCH_PARTY) + 1])
  assertEquals(listOf(SettingsCategory.REMOTE_BUTTONS, SettingsCategory.SIDE_MENU, SettingsCategory.ADVANCED), categories.takeLast(3))
 }
 @Test fun advancedVpnIsLastAndRespectsDistribution() {
  val categories = visibleSettingsCategories(true, false, true)
  assertEquals(com.nuvio.tv.core.build.AppFeaturePolicy.vpnEnabled, SettingsCategory.VPN in categories)
  if (com.nuvio.tv.core.build.AppFeaturePolicy.vpnEnabled) assertEquals(SettingsCategory.VPN, categories.last())
 }
 @Test fun secondaryProfileCannotManageAccount() {
  val categories = visibleSettingsCategories(false, true, false)
  assertFalse(SettingsCategory.ACCOUNT in categories)
  assertTrue(SettingsCategory.PROFILES in categories)
  assertFalse(categories.startsNewGroup(0))
 }
 @Test fun unavailablePartyIsHidden() {
  assertFalse(SettingsCategory.WATCH_PARTY in visibleSettingsCategories(true, true, false, false))
 }
 @Test fun groupsAndVisibilityRemainConsistentAcrossConfigurations() {
  for (primary in listOf(true, false)) for (basic in listOf(true, false)) for (debug in listOf(true, false)) for (party in listOf(true, false)) {
   val categories = visibleSettingsCategories(primary, basic, debug, party)
   val runs = categories.map { it.group }.fold(mutableListOf<SettingsRailGroup>()) { groups, group -> if (groups.lastOrNull() != group) groups.add(group); groups }
   assertEquals(runs.distinct(), runs)
   assertEquals(primary, SettingsCategory.ACCOUNT in categories)
   assertEquals(party, SettingsCategory.WATCH_PARTY in categories)
   assertEquals(debug && !basic, SettingsCategory.DEBUG in categories)
   assertEquals(!basic, SettingsCategory.BACKUPS in categories)
   for (index in categories.indices) assertEquals(index > 0 && categories[index - 1].group != categories[index].group, categories.startsNewGroup(index))
  }
 }
}
