package com.colamusic.core.network.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class SubsonicEnvelope<T>(
    @kotlinx.serialization.SerialName("subsonic-response")
    val response: T,
)

@Serializable
data class BaseResponse(
    val status: String,
    val version: String,
    val type: String? = null,
    val serverVersion: String? = null,
    val openSubsonic: Boolean = false,
    val error: SubsonicError? = null,
)

@Serializable
data class SubsonicError(val code: Int, val message: String)

@Serializable
data class OpenSubsonicExtensionsResponse(
    val status: String,
    val version: String,
    val serverVersion: String? = null,
    val openSubsonic: Boolean = false,
    val openSubsonicExtensions: List<OpenSubsonicExtension> = emptyList(),
    val error: SubsonicError? = null,
)

@Serializable
data class OpenSubsonicExtension(
    val name: String,
    val versions: List<Int>,
)

@Serializable
data class MusicFoldersResponse(
    val status: String,
    val version: String,
    val musicFolders: MusicFoldersBody? = null,
    val error: SubsonicError? = null,
)

@Serializable
data class MusicFoldersBody(
    val musicFolder: List<MusicFolderDto> = emptyList(),
)

/**
 * Navidrome / OpenSubsonic returns `id` as a JSON number (e.g. `1`, `2`) on some
 * versions and as a JSON string (`"1"`) on others; [JsonPrimitive] handles both cleanly.
 */
@Serializable
data class MusicFolderDto(
    val id: JsonPrimitive,
    val name: String? = null,
)

@Serializable
data class ScanStatusResponse(
    val status: String,
    val version: String,
    val scanStatus: ScanStatusBody? = null,
    val error: SubsonicError? = null,
)

@Serializable
data class ScanStatusBody(
    val scanning: Boolean = false,
    val count: Int? = null,
    val folderCount: Int? = null,
    val lastScan: String? = null,
)
