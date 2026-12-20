/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.youradio

/**
 * Manages YouRadio's four predefined stations and their independent persisted configurations.
 */
class StationManager(
    initialConfigs: Map<StationType, StationConfig> = emptyMap(),
) {
    private val configs = StationType.entries.associateWith { type ->
        initialConfigs[type]?.clamped() ?: type.defaultConfig
    }.toMutableMap()

    @Synchronized
    fun allStations(): List<RadioStation> = StationType.entries.map { stationOf(it) }

    @Synchronized
    fun stationOf(type: StationType): RadioStation = RadioStation(
        id = type.stationId,
        name = type.displayName,
        description = type.tagline,
        type = type,
        config = configs[type] ?: type.defaultConfig,
        createdAtMs = 0L,
    )

    @Synchronized
    fun configOf(type: StationType): StationConfig = configs[type] ?: type.defaultConfig

    @Synchronized
    fun updateConfig(type: StationType, config: StationConfig): RadioStation {
        configs[type] = config.clamped()
        return stationOf(type)
    }

    @Synchronized
    fun resetConfig(type: StationType): RadioStation {
        configs[type] = type.defaultConfig
        return stationOf(type)
    }

    @Synchronized
    fun exportConfigs(): Map<StationType, StationConfig> = configs.toMap()
}
