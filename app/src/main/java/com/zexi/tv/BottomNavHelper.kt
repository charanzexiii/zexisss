
package com.zexi.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.ImageViewCompat
import android.content.res.ColorStateList
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

enum class NavTab {
    HOME, SEARCH, LIVE_TV, MY_LIST, PROFILE
}

object BottomNavHelper {

    private val UNSELECTED = Color.parseColor("#8A8F98")

    private data class Tab(
        val tab: NavTab,
        val containerId: Int,
        val labelId: Int,
        val iconId: Int,
        val target: Class<out Activity>
    )

    private val tabs = listOf(
        Tab(
            NavTab.HOME,
            R.id.navHome,
            R.id.navHomeLabel,
            R.id.navHomeIcon,
            MainActivity::class.java
        ),
        Tab(
            NavTab.SEARCH,
            R.id.navSearch,
            R.id.navSearchLabel,
            R.id.navSearchIcon,
            SearchActivity::class.java
        ),
        Tab(
            NavTab.LIVE_TV,
            R.id.navLiveTv,
            R.id.navLiveTvLabel,
            R.id.navLiveTvIcon,
            LiveTvActivity::class.java
        ),
        Tab(
            NavTab.MY_LIST,
            R.id.navMyList,
            R.id.navMyListLabel,
            R.id.navMyListIcon,
            MyListActivity::class.java
        ),
        Tab(
            NavTab.PROFILE,
            R.id.navProfile,
            R.id.navProfileLabel,
            R.id.navProfileIcon,
            ProfileActivity::class.java
        )
    )

    // -------------------------------------------------
    // SETUP BOTTOM NAVIGATION
    // -------------------------------------------------

    fun setup(activity: Activity, selected: NavTab) {

        val selectedColor = AppConfig.accentColor

        // Check whether current activity is a tab screen
        val isTabScreen = tabs.any {
            it.target == activity::class.java
        }

        for (t in tabs) {

            val isSelected = t.tab == selected

            val color = if (isSelected) {
                selectedColor
            } else {
                UNSELECTED
            }

            // Label color
            val label = activity.findViewById<TextView>(
                t.labelId
            )

            label.setTextColor(color)

            label.setTypeface(
                null,
                if (isSelected) {
                    Typeface.BOLD
                } else {
                    Typeface.NORMAL
                }
            )

            // Icon color
            val icon = activity.findViewById<ImageView>(
                t.iconId
            )

            ImageViewCompat.setImageTintList(
                icon,
                ColorStateList.valueOf(color)
            )

            // Dynamic soft accent pill
            if (isSelected) {

                icon.setBackgroundResource(
                    R.drawable.bg_nav_pill
                )

                val softAccent = Color.argb(
                    46,
                    Color.red(selectedColor),
                    Color.green(selectedColor),
                    Color.blue(selectedColor)
                )

                icon.background?.setTint(softAccent)

            } else {

                icon.background = null
            }

            // Navigation click
            activity.findViewById<View>(
                t.containerId
            ).setOnClickListener {

                if (!isSelected) {

                    open(activity, t.tab)

                } else if (!isTabScreen) {

                    activity.finish()
                }
            }
        }

        // Back button behavior
        if (isTabScreen && activity is ComponentActivity) {

            activity.onBackPressedDispatcher.addCallback(
                activity,
                object : OnBackPressedCallback(true) {

                    override fun handleOnBackPressed() {

                        if (selected == NavTab.HOME) {

                            activity.finishAffinity()

                        } else {

                            open(activity, NavTab.HOME)
                        }
                    }
                }
            )
        }
    }

    // -------------------------------------------------
    // OPEN TAB
    // -------------------------------------------------

    @Suppress("DEPRECATION")
    fun open(activity: Activity, tab: NavTab) {

        val target = tabs.first {
            it.tab == tab
        }.target

        activity.startActivity(
            Intent(activity, target).addFlags(
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        )

        activity.overridePendingTransition(0, 0)
    }

    // -------------------------------------------------
    // RUN AFTER FIRST FRAME
    // -------------------------------------------------

    fun afterFirstFrame(
        activity: Activity,
        block: () -> Unit
    ) {

        val root = activity.findViewById<View>(
            android.R.id.content
        )

        root.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {

                override fun onPreDraw(): Boolean {

                    root.viewTreeObserver
                        .removeOnPreDrawListener(this)

                    root.post {
                        block()
                    }

                    return true
                }
            }
        )
    }
}
