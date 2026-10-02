package com.tanisman.tracker.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.tanisman.tracker.notify.Notifications
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.tanisman.tracker.ui.contracts.ImportScreen
import com.tanisman.tracker.ui.day.DayScreen
import com.tanisman.tracker.ui.inbox.InboxScreen
import com.tanisman.tracker.ui.money.InventoryScreen
import com.tanisman.tracker.ui.money.MoneyScreen
import com.tanisman.tracker.ui.money.DistributionScreen
import com.tanisman.tracker.ui.money.MoneyGuideScreen
import com.tanisman.tracker.ui.money.PeopleScreen
import com.tanisman.tracker.ui.money.StatementScreen
import com.tanisman.tracker.ui.review.ReviewScreen
import com.tanisman.tracker.ui.search.SearchScreen
import com.tanisman.tracker.ui.settings.SettingsScreen
import com.tanisman.tracker.ui.triage.TriageScreen

/**
 * Five top-level destinations, and the deeper screens each one owns.
 *
 * Triage, import, review, reserves and the cascade are pushed rather than
 * tabbed: each is a task with a beginning and an end, and a tab bar invites
 * leaving one half-finished.
 */
@Composable
fun TrackerNavHost(
    /**
     * A route to open once, on first composition.
     *
     * The coverage notification's only useful action is "open the import
     * screen", and landing the user on the day view to find their own way there
     * is three taps of friction on the one notification that cannot be
     * dismissed.
     */
    openRoute: String? = null,
    /**
     * Called once the route has been navigated to.
     *
     * Without it the route would stay set, and coming back from the import
     * screen would immediately navigate to it again — the user would be unable
     * to leave.
     */
    onRouteConsumed: () -> Unit = {},
    /** The bubble's spend panel handing over: open the entry sheet on arrival. */
    openMoneyEntry: Boolean = false,
    onMoneyEntryConsumed: () -> Unit = {},
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination

    /**
     * A card inside Ayarlar that a notification asked for, if any.
     *
     * Some notifications are about a screen and some are about a thing on it.
     * "prayer_table" is the second kind: it is Ayarlar with the Namaz card
     * already open, because the list it is about is inside that card.
     */
    var settingsGroup by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<String?>(null)
    }

    androidx.compose.runtime.LaunchedEffect(openRoute) {
        if (openRoute != null) {
            val destination = when (openRoute) {
                Notifications.ROUTE_PRAYER_TABLE -> {
                    settingsGroup = "Namaz"
                    Routes.SETTINGS
                }
                else -> openRoute
            }
            // A route the graph does not know would crash the host; the widget
            // is an outside caller and its extra is whatever it was built with.
            if (destination !in Routes.ALL) {
                onRouteConsumed()
                return@LaunchedEffect
            }
            if (TopLevel.entries.any { it.route == destination }) {
                // A tab reached from outside has to arrive the way a tap on the
                // tab does. Pushed onto Bugün's stack instead, it was saved with
                // that stack and restored by the Bugün tab — which then opened
                // Ayarlar, or Para, and never the day again.
                navController.navigate(destination) {
                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            } else {
                navController.navigate(destination)
            }
            onRouteConsumed()
        }
    }

    val showBottomBar = TopLevel.entries.any { top ->
        currentRoute?.hierarchy?.any { it.route == top.route } == true
    }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopLevel.entries.forEach { destination ->
                        val selected = currentRoute?.hierarchy?.any { it.route == destination.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(iconFor(destination), destination.label) },
                            label = { Text(destination.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        // The app draws edge to edge, so the keyboard inset has to be consumed
        // here or it simply covers whatever is at the bottom of the screen.
        // Every screen with a text field is affected: triage could not reach
        // its "add topic" button, its priority chips or its save button while
        // the keyboard was up, and the money and import screens have the same
        // shape.
        //
        // And the insets this padding already covers are marked as used, so a
        // screen's own top bar does not pad for the status bar a second time —
        // every screen had a blank band the height of one above its title.
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            NavHost(navController = navController, startDestination = Routes.DAY) {
                composable(Routes.DAY) {
                    DayScreen(
                        onOpenReview = { navController.navigate(Routes.REVIEW) },
                        onOpenTriage = { navController.navigate(Routes.TRIAGE) },
                        onOpenImport = { navController.navigate(Routes.IMPORT) },
                    )
                }
                composable(Routes.INBOX) {
                    InboxScreen(onOpenTriage = { navController.navigate(Routes.TRIAGE) })
                }
                composable(Routes.SEARCH) { SearchScreen() }
                composable(Routes.MONEY) {
                    MoneyScreen(
                        openEntryOnLaunch = openMoneyEntry,
                        onEntryOpened = onMoneyEntryConsumed,
                        onOpenDistribution = { navController.navigate(Routes.ALLOCATION) },
                        onOpenInventory = { navController.navigate(Routes.INVENTORY) },
                        onOpenForecast = { navController.navigate(Routes.FORECAST) },
                        onOpenPeople = { navController.navigate(Routes.PEOPLE) },
                    )
                }
                composable(Routes.WIDGETS) {
                    com.tanisman.tracker.ui.widgets.WidgetEditorScreen(
                        onBack = { navController.popBackStack() },
                    )
                }

                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        onOpenImport = { navController.navigate(Routes.IMPORT) },
                        onOpenReview = { navController.navigate(Routes.REVIEW) },
                        onOpenAllocation = { navController.navigate(Routes.ALLOCATION) },
                        onOpenStatement = { navController.navigate(Routes.STATEMENT) },
                        onOpenGuide = { navController.navigate(Routes.MONEY_GUIDE) },
                        openGroup = settingsGroup,
                        onGroupConsumed = { settingsGroup = null },
                        onOpenWidgets = { navController.navigate(Routes.WIDGETS) },
                    )
                }

                composable(Routes.TRIAGE) {
                    TriageScreen(onFinished = { navController.popBackStack() })
                }
                composable(Routes.REVIEW) {
                    ReviewScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.IMPORT) {
                    ImportScreen(onBack = { navController.popBackStack() })
                }
                // Dağılım (D-091): one screen, three tabs. The old routes stay
                // and open their tab, so a widget or a notification built with
                // one still lands in the right place.
                listOf(Routes.ALLOCATION to 0, Routes.FORECAST to 1, Routes.PROJECTS to 2).forEach { (route, tab) ->
                    composable(route) {
                        DistributionScreen(
                            onBack = { navController.popBackStack() },
                            onOpenInventory = { navController.navigate(Routes.INVENTORY) },
                            initialTab = tab,
                        )
                    }
                }
                composable(Routes.INVENTORY) {
                    InventoryScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.PEOPLE) {
                    PeopleScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.STATEMENT) {
                    StatementScreen(onBack = { navController.popBackStack() })
                }
                composable(Routes.MONEY_GUIDE) {
                    MoneyGuideScreen(
                        onBack = { navController.popBackStack() },
                        onOpen = { route ->
                            if (TopLevel.entries.any { it.route == route }) {
                                navController.navigate(route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            } else {
                                navController.navigate(route)
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun iconFor(destination: TopLevel) = when (destination) {
    TopLevel.DAY -> Icons.Default.Today
    TopLevel.INBOX -> Icons.Default.Inbox
    TopLevel.SEARCH -> Icons.Default.Search
    TopLevel.MONEY -> Icons.Default.AccountBalanceWallet
    TopLevel.SETTINGS -> Icons.Default.Settings
}
