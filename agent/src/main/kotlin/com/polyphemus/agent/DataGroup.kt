package com.polyphemus.agent

import kotlinx.serialization.Serializable

/** What a server may be shown; each has its own switch on that server. */
@Serializable
enum class DataGroup {
    GLUCOSE, MEALS, INSULIN, ACTIVITY, MEASUREMENTS, MEDICATION, PHOTOS, REPORTS,
    STATS, TWIN, ROUTES, BASAL, MODELS, SENSORS, LINK, SETTINGS;

    companion object {
        val DEFAULT: Set<DataGroup> = entries.toSet()

        /** What a server stored before it recorded which switches it had been offered. */
        internal val FIRST: Set<DataGroup> =
            setOf(GLUCOSE, MEALS, INSULIN, ACTIVITY, MEASUREMENTS, MEDICATION, PHOTOS, REPORTS)
    }
}
