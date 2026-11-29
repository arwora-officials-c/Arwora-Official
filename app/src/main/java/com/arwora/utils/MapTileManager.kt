package com.arwora.utils

import android.content.Context
import com.arwora.BuildConfig
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.MapTileIndex
import java.io.File

/**
 * Reliable High-Definition Map Tile Provider Manager for OSMDroid.
 * Supplies keyless tile sources for Satellite Hybrid, Esri Imagery, Esri Dark Gray Canvas,
 * OpenTopoMap Terrain, and Standard OSM without restricted API-key watermarks.
 */
object MapTileManager {

    /**
     * Google Hybrid Satellite Tile Source (High-definition Satellite Imagery + Street Labels)
     * URL pattern: https://mt1.google.com/vt/lyrs=y&x={x}&y={y}&z={z}
     */
    val GoogleHybridSatelliteTileSource: ITileSource = object : OnlineTileSourceBase(
        "GoogleHybridSatellite",
        1,
        20,
        256,
        "",
        arrayOf(
            "https://mt0.google.com/vt/lyrs=y&",
            "https://mt1.google.com/vt/lyrs=y&",
            "https://mt2.google.com/vt/lyrs=y&",
            "https://mt3.google.com/vt/lyrs=y&"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "${baseUrl}x=$x&y=$y&z=$zoom"
        }
    }

    /**
     * Esri World Imagery (HD Aerial Satellite)
     * URL pattern: https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}
     */
    val EsriSatelliteTileSource: ITileSource = object : OnlineTileSourceBase(
        "EsriWorldImagery",
        1,
        19,
        256,
        ".jpg",
        arrayOf(
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/",
            "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "$baseUrl$zoom/$y/$x"
        }
    }

    /**
     * Keyless Esri World Dark Gray Base (replaces CARTO dark_all which now renders
     * "API Key Required" watermarks on anonymous tile requests).
     * Uses distinct cache source name "EsriDarkGrayBase" so stale cached watermark tiles are bypassed.
     */
    val DarkBaseTileSource: ITileSource = object : OnlineTileSourceBase(
        "EsriDarkGrayBase",
        1,
        16,
        256,
        "",
        arrayOf(
            "https://services.arcgisonline.com/arcgis/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/",
            "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "$baseUrl$zoom/$y/$x"
        }
    }

    /**
     * Keyless Esri World Dark Gray Reference labels overlay (cities, borders, roads).
     */
    val DarkReferenceTileSource: ITileSource = object : OnlineTileSourceBase(
        "EsriDarkGrayReference",
        1,
        16,
        256,
        "",
        arrayOf(
            "https://services.arcgisonline.com/arcgis/rest/services/Canvas/World_Dark_Gray_Reference/MapServer/tile/",
            "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Reference/MapServer/tile/"
        )
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            val zoom = MapTileIndex.getZoom(pMapTileIndex)
            val x = MapTileIndex.getX(pMapTileIndex)
            val y = MapTileIndex.getY(pMapTileIndex)
            return "$baseUrl$zoom/$y/$x"
        }
    }

    /**
     * Backwards-compatible dark tile source property used by Weather Hub and Fake GPS Dark mode.
     */
    val CartoDarkTileSource: ITileSource = DarkBaseTileSource

    /**
     * OpenTopoMap Topographic Terrain
     */
    val OpenTopoTileSource: ITileSource = XYTileSource(
        "OpenTopoMap",
        1,
        17,
        256,
        ".png",
        arrayOf(
            "https://a.tile.opentopomap.org/",
            "https://b.tile.opentopomap.org/",
            "https://c.tile.opentopomap.org/"
        )
    )

    val StandardOsmTileSource: ITileSource = TileSourceFactory.MAPNIK

    /**
     * Configures osmdroid cache directory, tile size limit, and user agent header.
     */
    fun configureOsmdroid(context: Context) {
        try {
            Configuration.getInstance().apply {
                userAgentValue = "${context.packageName}/${BuildConfig.VERSION_NAME}"
                val basePath = File(context.cacheDir, "osmdroid")
                osmdroidBasePath = basePath
                osmdroidTileCache = File(basePath, "tiles")
                tileFileSystemCacheMaxBytes = 100L * 1024 * 1024 // 100 MB
                tileFileSystemCacheTrimBytes = 80L * 1024 * 1024
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
