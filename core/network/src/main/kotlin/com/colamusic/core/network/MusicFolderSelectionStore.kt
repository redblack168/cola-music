package com.colamusic.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the active music-folder filter (`null` = All Folders, the default so
 * Navidrome multi-library / two-folder setups search and browse both folders
 * seamlessly out of the box).
 */
@Singleton
class MusicFolderSelectionStore @Inject constructor() {
    private val _selectedFolderId = MutableStateFlow<String?>(null)
    val selectedFolderId: StateFlow<String?> = _selectedFolderId.asStateFlow()

    fun current(): String? = _selectedFolderId.value

    fun select(folderId: String?) {
        _selectedFolderId.value = folderId?.takeIf { it.isNotBlank() }
    }

    fun clear() {
        _selectedFolderId.value = null
    }
}
