package com.kiku.app.ui

import androidx.compose.ui.unit.dp

/**
 * The spacing scale shared by chrome surfaces. Screens previously chose 4/8/10/12/14/16/20 dp by eye;
 * these are the shared steps the design budget actually uses, so a new surface has nothing to invent.
 */
object KikuSpacing {
    val hairline = 4.dp
    val small = 8.dp
    val medium = 12.dp
    val large = 16.dp
    val screen = 16.dp
    val section = 24.dp
    val minTarget = 48.dp
    val recordTarget = 56.dp
}
