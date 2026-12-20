package com.music.spotui.data.preferences

/*
 * Download preferences: availability and quality.
 */

import android.content.Context

// The stored file keeps its first name: renaming it would reset everyone's settings.
private const val PREF = "LosslessPref"
private const val KEY_HI_RES = "hires_24bit"
private const val KEY_ENABLED = "enabled"
private const val KEY_SMALL = "small_aac"
private const val KEY_ASK = "ask_each_time"
private const val KEY_PUBLIC = "public_music"
private const val KEY_FOLDER_URI = "custom_folder_uri"
private const val KEY_FOLDER_NAME = "custom_folder_name"

/**
 * Hi-res downloads (24-bit when the source has it: bigger files, ~3× a CD-quality FLAC).
 * Default off: CD quality is asked for.
 */
fun isHiRes(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_HI_RES, false)

fun setHiRes(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_HI_RES), on).apply()

/** Downloads on. Off: no downloads at all, "Downloaded" becomes Local Files only. */
fun isDownloadsEnabled(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_ENABLED, true)

fun setDownloadsEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_ENABLED), on).apply()

/** Downloads kept small: the checked FLAC re-encoded to AAC on the phone. */
fun isSmallDownloads(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_SMALL, false)

fun setSmallDownloads(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_SMALL), on).apply()

/** The quality is asked at each download (once for a whole list). */
fun isAskDownloadQuality(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_ASK, false)

fun setAskDownloadQuality(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_ASK), on).apply()

/**
 * Downloads saved as plain files in the phone's Download folder (Download/Orpheon), visible in the
 * file manager and playable by other apps — instead of encrypted in the app's private storage.
 * Default off: private, encrypted. Takes effect only with Android's "All files access" granted;
 * without it the store falls back to private (see OfflineStore.songAudioDir).
 */
fun isPublicDownloads(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_PUBLIC, false)

fun setPublicDownloads(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_PUBLIC), on).apply()

/**
 * Optional SAF document-tree URI chosen by the user for new downloads (no "All files access"
 * required). When set and still writable, new songs are written as plain tagged audio files into
 * that folder instead of Download/Ensemble or private app storage.
 */
fun downloadFolderUri(context: Context): String? =
    prefs(context).getString(ProfilePrefs.key(KEY_FOLDER_URI), null)?.takeIf { it.isNotBlank() }

/** Human-readable label for the chosen custom download folder, if any. */
fun downloadFolderName(context: Context): String? =
    prefs(context).getString(ProfilePrefs.key(KEY_FOLDER_NAME), null)?.takeIf { it.isNotBlank() }

fun setDownloadFolder(context: Context, uri: String?, name: String?) {
    val edit = prefs(context).edit()
    if (uri.isNullOrBlank()) {
        edit.remove(ProfilePrefs.key(KEY_FOLDER_URI)).remove(ProfilePrefs.key(KEY_FOLDER_NAME))
    } else {
        edit.putString(ProfilePrefs.key(KEY_FOLDER_URI), uri)
            .putString(ProfilePrefs.key(KEY_FOLDER_NAME), name.orEmpty())
    }
    edit.apply()
}

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
