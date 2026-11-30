package com.cliptagger.app

import android.app.Application
import com.google.android.material.color.DynamicColors

class SidelineApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Use the phone's wallpaper colours (Material You), like Pixel's own apps.
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
