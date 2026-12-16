package com.polyphemus.agent

import kotlinx.serialization.Serializable

/** What a server may be shown; each has its own switch on that server. */
@Serializable
enum class DataGroup {
    GLUCOSE, MEALS, INSULIN, ACTIVITY, MEASUREMENTS, MEDICATION, PHOTOS, REPORTS;

    companion object {
        /** Photos and face reports are turned on by hand. */
        val DEFAULT: Set<DataGroup> = entries.toSet() - PHOTOS - REPORTS
    }
}
