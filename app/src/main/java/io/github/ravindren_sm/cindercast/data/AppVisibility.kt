package io.github.ravindren_sm.cindercast.data

/** Whether the app's screen is showing, so a background job can leave the portal to the app while someone is using it. */
object AppVisibility {
    @Volatile
    var onScreen: Boolean = false
}
