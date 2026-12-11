package com.rjw.audioprofile.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.widget.LinearLayout
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.rjw.audioprofile.BuildConfig
import com.rjw.audioprofile.R
import com.rjw.audioprofile.databinding.ActivityAboutBinding
import com.rjw.audioprofile.databinding.ItemAboutRowBinding
import java.util.Date

/** Shows the app's version and build details, and the Android build the phone is running. */
class AboutActivity : AppCompatActivity() {

    /** View binding for activity_about.xml. */
    private lateinit var binding: ActivityAboutBinding

    /** Builds the two detail lists: app version and build date, then the phone's Android version and build. */
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.scroll.padForSystemBars()
        binding.toolbar.setNavigationOnClickListener { finish() }

        addRow(
            binding.appDetails,
            R.string.about_version,
            getString(R.string.about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
        )
        addRow(binding.appDetails, R.string.about_build_date, buildDate())

        addRow(
            binding.deviceDetails,
            R.string.about_android_version,
            getString(R.string.about_android_version_value, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
        )
        // The same value Settings shows under About phone > Build number.
        addRow(binding.deviceDetails, R.string.about_android_build, Build.DISPLAY)
    }

    /** The build time in the phone's date format and 12/24-hour setting. */
    private fun buildDate(): String {
        val date = Date(BuildConfig.BUILD_TIME)
        return getString(
            R.string.about_build_date_value,
            DateFormat.getMediumDateFormat(this).format(date),
            DateFormat.getTimeFormat(this).format(date),
        )
    }

    /** Inflates one label and value row into the given list. */
    private fun addRow(container: LinearLayout, label: Int, value: String) {
        val row = ItemAboutRowBinding.inflate(layoutInflater, container, true)
        row.label.setText(label)
        row.value.text = value
    }

    /** Factory for the launch intent. */
    companion object {
        /** Creates the intent that opens the About screen. */
        fun intent(context: Context) = Intent(context, AboutActivity::class.java)
    }
}
