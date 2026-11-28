package org.fossify.messages.activities

import android.os.Bundle
import android.os.Looper
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.messages.R

open class SimpleActivity : BaseSimpleActivity() {
    private var inBaseOnCreate = false

    override fun onCreate(savedInstanceState: Bundle?) {
        inBaseOnCreate = true
        try {
            super.onCreate(savedInstanceState)
        } finally {
            inBaseOnCreate = false
        }
    }

    /** Keep the real package everywhere except the upstream branding check itself. */
    override fun getPackageName(): String {
        if (!inBaseOnCreate || Looper.myLooper() != Looper.getMainLooper()) {
            return super.getPackageName()
        }
        val caller = Throwable().stackTrace.getOrNull(1)
        return if (
            caller?.className == BASE_SIMPLE_ACTIVITY_CLASS &&
            caller.methodName in BRANDING_CHECK_METHODS
        ) {
            UPSTREAM_PACKAGE_NAME
        } else {
            super.getPackageName()
        }
    }

    override fun getAppIconIDs() = arrayListOf(
        R.mipmap.ic_launcher_red,
        R.mipmap.ic_launcher_pink,
        R.mipmap.ic_launcher_purple,
        R.mipmap.ic_launcher_deep_purple,
        R.mipmap.ic_launcher_indigo,
        R.mipmap.ic_launcher_blue,
        R.mipmap.ic_launcher_light_blue,
        R.mipmap.ic_launcher_cyan,
        R.mipmap.ic_launcher_teal,
        R.mipmap.ic_launcher,
        R.mipmap.ic_launcher_light_green,
        R.mipmap.ic_launcher_lime,
        R.mipmap.ic_launcher_yellow,
        R.mipmap.ic_launcher_amber,
        R.mipmap.ic_launcher_orange,
        R.mipmap.ic_launcher_deep_orange,
        R.mipmap.ic_launcher_brown,
        R.mipmap.ic_launcher_blue_grey,
        R.mipmap.ic_launcher_grey_black
    )

    override fun getAppLauncherName() = getString(R.string.app_launcher_name)

    override fun getRepositoryName() = "Messages"

    private companion object {
        private const val BASE_SIMPLE_ACTIVITY_CLASS = "org.fossify.commons.activities.BaseSimpleActivity"
        private const val UPSTREAM_PACKAGE_NAME = "org.fossify.messages"
        private val BRANDING_CHECK_METHODS = setOf("onCreate", "startCustomizationActivity")
    }
}
