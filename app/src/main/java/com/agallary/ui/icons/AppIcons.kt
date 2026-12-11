package com.agallary.ui.icons

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * Self-contained Material 24x24 vector icons replacing `material-icons-extended` (~11 MB DEX saved).
 * Uses classic Compose backing fields instead of `by lazy` to avoid generating 30+ synthetic
 * `Function0` lambda classes in `classes.dex` and to keep `AppIcons` 100% `@Immutable`.
 * Core icons (`Add`, `ArrowBack`, `Check`, `Close`, `Delete`, `Edit`, `Info`, `Lock`, `MoreVert`,
 * `PlayArrow`, `Refresh`, `Search`, `Settings`, `Share`, `Star`) remain on `material-icons-core`.
 */
@Immutable
object AppIcons {

    private fun vector(
        name: String,
        vararg paths: String,
        autoMirror: Boolean = false,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror,
    ).apply {
        val brush = SolidColor(Color.Black)
        for (d in paths) {
            addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                pathFillType = PathFillType.NonZero,
                fill = brush,
            )
        }
    }.build()

    private var _arrowBack: ImageVector? = null
    val ArrowBack: ImageVector
        get() = _arrowBack ?: vector(
            "ArrowBack",
            "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z",
            autoMirror = true,
        ).also { _arrowBack = it }

    private var _backspace: ImageVector? = null
    val Backspace: ImageVector
        get() = _backspace ?: vector(
            "Backspace",
            "M22,3H7c-0.69,0 -1.23,0.35 -1.59,0.88L0,12l5.41,8.11c0.36,0.53 0.9,0.89 1.59,0.89h15c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm-3,12.59L17.59,17 14,13.41 10.41,17 9,15.59 12.59,12 9,8.41 10.41,7 14,10.59 17.59,7 19,8.41 15.41,12 19,15.59z",
            autoMirror = true,
        ).also { _backspace = it }

    private var _bookmark: ImageVector? = null
    val Bookmark: ImageVector
        get() = _bookmark ?: vector(
            "Bookmark",
            "M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2z",
        ).also { _bookmark = it }

    private var _bookmarkBorder: ImageVector? = null
    val BookmarkBorder: ImageVector
        get() = _bookmarkBorder ?: vector(
            "BookmarkBorder",
            "M17,3H7c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3V5c0,-1.1 -0.9,-2 -2,-2zm0,15l-5,-2.18L7,18V5h10v13z",
        ).also { _bookmarkBorder = it }

    private var _bookmarkRemove: ImageVector? = null
    val BookmarkRemove: ImageVector
        get() = _bookmarkRemove ?: vector(
            "BookmarkRemove",
            "M21,7h-6V5h6V7zM19,10.9c-0.32,0.07 -0.66,0.1 -1,0.1c-2.76,0 -5,-2.24 -5,-5c0,-1.13 0.37,-2.16 1,-3L7,3C5.9,3 5,3.9 5,5v16l7,-3l7,3V10.9z",
        ).also { _bookmarkRemove = it }

    private var _calendarToday: ImageVector? = null
    val CalendarToday: ImageVector
        get() = _calendarToday ?: vector(
            "CalendarToday",
            "M20,3h-1V1h-2v2H7V1H5v2H4c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm0,18H4V10h16v11zm0,-13H4V5h16v3z",
        ).also { _calendarToday = it }

    private var _chevronRight: ImageVector? = null
    val ChevronRight: ImageVector
        get() = _chevronRight ?: vector(
            "ChevronRight",
            "M9.29,6.71c-0.39,0.39 -0.39,1.02 0,1.41L13.17,12l-3.88,3.88c-0.39,0.39 -0.39,1.02 0,1.41 0.39,0.39 1.02,0.39 1.41,0l4.59,-4.59c0.39,-0.39 0.39,-1.02 0,-1.41L10.7,6.7c-0.38,-0.38 -1.02,-0.38 -1.41,0.01z",
            autoMirror = true,
        ).also { _chevronRight = it }

    private var _collections: ImageVector? = null
    val Collections: ImageVector
        get() = _collections ?: vector(
            "Collections",
            "M20,4v12H8V4h12m0,-2H8c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zm-8.5,9.67l1.69,2.26 2.48,-3.1L19,15H9zM2,6v14c0,1.1 0.9,2 2,2h14v-2H4V6H2z",
        ).also { _collections = it }

    private var _deleteForever: ImageVector? = null
    val DeleteForever: ImageVector
        get() = _deleteForever ?: vector(
            "DeleteForever",
            "M14.12,10.47L12,12.59l-2.13,-2.12 -1.41,1.41L10.59,14l-2.12,2.12 1.41,1.41L12,15.41l2.12,2.12 1.41,-1.41L13.41,14l2.12,-2.12zM15.5,4l-1,-1h-5l-1,1H5v2h14V4zM6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM8,9h8v10H8V9z",
        ).also { _deleteForever = it }

    private var _folder: ImageVector? = null
    val Folder: ImageVector
        get() = _folder ?: vector(
            "Folder",
            "M10,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2z",
        ).also { _folder = it }

    private var _folderOutlined: ImageVector? = null
    val FolderOutlined: ImageVector
        get() = _folderOutlined ?: vector(
            "FolderOutlined",
            "M9.17,6l2,2H20v10H4V6h5.17M10,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2z",
        ).also { _folderOutlined = it }

    private var _folderOff: ImageVector? = null
    val FolderOff: ImageVector
        get() = _folderOff ?: vector(
            "FolderOff",
            "M20,6h-8l-2,-2H7.17l4,4H20v9.17l1.76,1.76C21.91,18.65 22,18.34 22,18V8C22,6.9 21.1,6 20,6zM2.1,2.1L0.69,3.51l1.56,1.56C2.1,5.35 2.01,5.66 2.01,6L2,18c0,1.1 0.9,2 2,2h13.17l3.31,3.31l1.41,-1.41L2.1,2.1z",
        ).also { _folderOff = it }

    private var _forward10: ImageVector? = null
    val Forward10: ImageVector
        get() = _forward10 ?: vector(
            "Forward10",
            "M18,13c0,3.31 -2.69,6 -6,6s-6,-2.69 -6,-6s2.69,-6 6,-6v4l5,-5l-5,-5v4c-4.42,0 -8,3.58 -8,8c0,4.42 3.58,8 8,8s8,-3.58 8,-8H18z",
            "M10.9,16h-0.85v-3.26l-1.01,0.31v-0.69l1.77,-0.63h0.09V16z",
            "M15.17,14.24c0,0.32 -0.03,0.6 -0.1,0.82s-0.17,0.42 -0.29,0.57s-0.28,0.26 -0.45,0.33s-0.37,0.1 -0.59,0.1s-0.41,-0.03 -0.59,-0.1s-0.33,-0.18 -0.46,-0.33s-0.23,-0.34 -0.3,-0.57s-0.11,-0.5 -0.11,-0.82v-0.74c0,-0.32 0.03,-0.6 0.1,-0.82s0.17,-0.42 0.29,-0.57s0.28,-0.26 0.45,-0.33s0.37,-0.1 0.59,-0.1s0.41,0.03 0.59,0.1s0.33,0.18 0.46,0.33s0.23,0.34 0.3,0.57s0.11,0.5 0.11,0.82V14.24zM14.32,13.38c0,-0.19 -0.01,-0.35 -0.04,-0.48s-0.07,-0.23 -0.12,-0.31s-0.11,-0.14 -0.19,-0.17s-0.16,-0.05 -0.25,-0.05s-0.18,0.02 -0.25,0.05s-0.14,0.09 -0.19,0.17s-0.09,0.18 -0.12,0.31s-0.04,0.29 -0.04,0.48v0.97c0,0.19 0.01,0.35 0.04,0.48s0.07,0.24 0.12,0.32s0.11,0.14 0.19,0.17s0.16,0.05 0.25,0.05s0.18,-0.02 0.25,-0.05s0.14,-0.09 0.19,-0.17s0.09,-0.19 0.11,-0.32s0.04,-0.29 0.04,-0.48V13.38z",
        ).also { _forward10 = it }

    private var _gridView: ImageVector? = null
    val GridView: ImageVector
        get() = _gridView ?: vector(
            "GridView",
            "M3,3h8v8H3V3zM3,13h8v8H3V13zM13,3h8v8H13V3zM13,13h8v8H13V13z",
        ).also { _gridView = it }

    private var _history: ImageVector? = null
    val History: ImageVector
        get() = _history ?: vector(
            "History",
            "M13,3c-4.97,0 -9,4.03 -9,9H1l3.89,3.89 0.07,0.14L9,12H6c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zm-1,5v5l4.28,2.54 0.72,-1.21 -3.5,-2.08V8H12z",
        ).also { _history = it }

    private var _lockOpen: ImageVector? = null
    val LockOpen: ImageVector
        get() = _lockOpen ?: vector(
            "LockOpen",
            "M12,17c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zm6,-9h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6h1.9c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zm0,12H6V10h12v10z",
        ).also { _lockOpen = it }

    private var _musicNote: ImageVector? = null
    val MusicNote: ImageVector
        get() = _musicNote ?: vector(
            "MusicNote",
            "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z",
        ).also { _musicNote = it }

    private var _musicNoteOutlined: ImageVector? = null
    val MusicNoteOutlined: ImageVector
        get() = _musicNoteOutlined ?: vector(
            "MusicNoteOutlined",
            "M12,3l0.01,10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55C7.79,13 6,14.79 6,17s1.79,4 4.01,4S14,19.21 14,17V7h4V3h-6zm-1.99,16c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2z",
        ).also { _musicNoteOutlined = it }

    private var _musicNoteRounded: ImageVector? = null
    val MusicNoteRounded: ImageVector
        get() = _musicNoteRounded ?: vector(
            "MusicNoteRounded",
            "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h2c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2h-4z",
        ).also { _musicNoteRounded = it }

    private var _pause: ImageVector? = null
    val Pause: ImageVector
        get() = _pause ?: vector(
            "Pause",
            "M6,19h4V5H6v14zm8,-14v14h4V5h-4z",
        ).also { _pause = it }

    private var _photo: ImageVector? = null
    val Photo: ImageVector
        get() = _photo ?: vector(
            "Photo",
            "M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z",
        ).also { _photo = it }

    private var _photoOutlined: ImageVector? = null
    val PhotoOutlined: ImageVector
        get() = _photoOutlined ?: vector(
            "PhotoOutlined",
            "M19,5v14H5V5h14m0,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm-4.86,8.86l-3,3.87L9,13.14 6,17h12l-3.86,-5.14z",
        ).also { _photoOutlined = it }

    val ImageOutlined: ImageVector get() = PhotoOutlined

    private var _photoAlbum: ImageVector? = null
    val PhotoAlbum: ImageVector
        get() = _photoAlbum ?: vector(
            "PhotoAlbum",
            "M18,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4C20,2.9 19.1,2 18,2zM11,4h5v7l-2.5,-1.5L11,11V4zM7,18l2.38,-3.17L11,17l2.62,-3.5L17,18H7z",
        ).also { _photoAlbum = it }

    private var _photoAlbumOutlined: ImageVector? = null
    val PhotoAlbumOutlined: ImageVector
        get() = _photoAlbumOutlined ?: vector(
            "PhotoAlbumOutlined",
            "M18,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4C20,2.9 19.1,2 18,2zM18,20H6V4h5v7l2.5,-1.5L16,11V4h2V20zM13.62,13.5L17,18H7l2.38,-3.17L11,17L13.62,13.5z",
        ).also { _photoAlbumOutlined = it }

    val PhotoLibrary: ImageVector get() = Collections

    private var _remove: ImageVector? = null
    val Remove: ImageVector
        get() = _remove ?: vector(
            "Remove",
            "M19,13H5v-2h14v2z",
        ).also { _remove = it }

    private var _replay10: ImageVector? = null
    val Replay10: ImageVector
        get() = _replay10 ?: vector(
            "Replay10",
            "M11.99,5V1l-5,5l5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6s-6,-2.69 -6,-6h-2c0,4.42 3.58,8 8,8s8,-3.58 8,-8S16.41,5 11.99,5z",
            "M10.89,16h-0.85v-3.26l-1.01,0.31v-0.69l1.77,-0.63h0.09V16z",
            "M15.17,14.24c0,0.32 -0.03,0.6 -0.1,0.82s-0.17,0.42 -0.29,0.57s-0.28,0.26 -0.45,0.33s-0.37,0.1 -0.59,0.1s-0.41,-0.03 -0.59,-0.1s-0.33,-0.18 -0.46,-0.33s-0.23,-0.34 -0.3,-0.57s-0.11,-0.5 -0.11,-0.82v-0.74c0,-0.32 0.03,-0.6 0.1,-0.82s0.17,-0.42 0.29,-0.57s0.28,-0.26 0.45,-0.33s0.37,-0.1 0.59,-0.1s0.41,0.03 0.59,0.1s0.33,0.18 0.46,0.33s0.23,0.34 0.3,0.57s0.11,0.5 0.11,0.82V14.24zM14.32,13.38c0,-0.19 -0.01,-0.35 -0.04,-0.48s-0.07,-0.23 -0.12,-0.31s-0.11,-0.14 -0.19,-0.17s-0.16,-0.05 -0.25,-0.05s-0.18,0.02 -0.25,0.05s-0.14,0.09 -0.19,0.17s-0.09,0.18 -0.12,0.31s-0.04,0.29 -0.04,0.48v0.97c0,0.19 0.01,0.35 0.04,0.48s0.07,0.24 0.12,0.32s0.11,0.14 0.19,0.17s0.16,0.05 0.25,0.05s0.18,-0.02 0.25,-0.05s0.14,-0.09 0.19,-0.17s0.09,-0.19 0.11,-0.32s0.04,-0.29 0.04,-0.48V13.38z",
        ).also { _replay10 = it }

    private var _restartAlt: ImageVector? = null
    val RestartAlt: ImageVector
        get() = _restartAlt ?: vector(
            "RestartAlt",
            "M12,5V2L8,6l4,4V7c3.31,0 6,2.69 6,6c0,2.97 -2.17,5.43 -5,5.91v2.02c3.95,-0.49 7,-3.85 7,-7.93C20,8.58 16.42,5 12,5zM6,13c0,-1.65 0.67,-3.15 1.76,-4.24L6.34,7.34C4.9,8.79 4,10.79 4,13c0,4.08 3.05,7.44 7,7.93v-2.02C8.17,18.43 6,15.97 6,13z",
        ).also { _restartAlt = it }

    val Restore: ImageVector get() = History

    private var _restoreFromTrash: ImageVector? = null
    val RestoreFromTrash: ImageVector
        get() = _restoreFromTrash ?: vector(
            "RestoreFromTrash",
            "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V9c0,-1.1 -0.9,-2 -2,-2H8c-1.1,0 -2,0.9 -2,2v10zm5.65,-8.65c0.2,-0.2 0.51,-0.2 0.71,0L16,14h-2v4h-4v-4H8l3.65,-3.65zM15.5,4l-0.71,-0.71c-0.18,-0.18 -0.44,-0.29 -0.7,-0.29H9.91c-0.26,0 -0.52,0.11 -0.7,0.29L8.5,4H6c-0.55,0 -1,0.45 -1,1s0.45,1 1,1h12c0.55,0 1,-0.45 1,-1s-0.45,-1 -1,-1h-2.5z",
        ).also { _restoreFromTrash = it }

    private var _rotate90DegreesCcw: ImageVector? = null
    val Rotate90DegreesCcw: ImageVector
        get() = _rotate90DegreesCcw ?: vector(
            "Rotate90DegreesCcw",
            "M7.34,6.41L0.86,12.9l6.49,6.48 6.49,-6.48 -6.5,-6.49zM3.69,12.9l3.66,-3.66L11,12.9l-3.66,3.66 -3.65,-3.66zm15.67,-6.26C17.61,4.88 15.3,4 13,4V0.76L8.76,5 13,9.24V6c1.79,0 3.58,0.68 4.95,2.05 2.73,2.73 2.73,7.17 0,9.9C16.58,19.32 14.79,20 13,20c-0.97,0 -1.94,-0.21 -2.84,-0.61l-1.49,1.49C10.02,21.62 11.51,22 13,22c2.3,0 4.61,-0.88 6.36,-2.64 3.52,-3.51 3.52,-9.21 0,-12.72z",
        ).also { _rotate90DegreesCcw = it }

    private var _starBorder: ImageVector? = null
    val StarBorder: ImageVector
        get() = _starBorder ?: vector(
            "StarBorder",
            "M22,9.24l-7.19,-0.62L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3.76,2.27 1,-4.28 -3.32,-2.88 4.38,-0.38L12,6.1l1.71,4.04 4.38,0.38 -3.32,2.88 1,4.28L12,15.4z",
        ).also { _starBorder = it }

    private var _videocam: ImageVector? = null
    val Videocam: ImageVector
        get() = _videocam ?: vector(
            "Videocam",
            "M15,8v8H5V8h10m1,-2H4c-0.55,0 -1,0.45 -1,1v10c0,0.55 0.45,1 1,1h12c0.55,0 1,-0.45 1,-1v-3.5l4,4v-11l-4,4V7c0,-0.55 -0.45,-1 -1,-1z",
        ).also { _videocam = it }

    private var _viewList: ImageVector? = null
    val ViewList: ImageVector
        get() = _viewList ?: vector(
            "ViewList",
            "M3,14h4v-4H3v4zm0,5h4v-4H3v4zM3,9h4V5H3v4zm5,5h13v-4H8v4zm0,5h13v-4H8v4zM8,5v4h13V5H8z",
            autoMirror = true,
        ).also { _viewList = it }

    private var _visibilityOff: ImageVector? = null
    val VisibilityOff: ImageVector
        get() = _visibilityOff ?: vector(
            "VisibilityOff",
            "M12,7c2.76,0 5,2.24 5,5 0,0.65 -0.13,1.26 -0.36,1.83l2.92,2.92c1.51,-1.26 2.7,-2.89 3.43,-4.75 -1.73,-4.39 -6,-7.5 -11,-7.5 -1.4,0 -2.74,0.25 -3.98,0.7l2.16,2.16C10.74,7.13 11.35,7 12,7zM2,4.27l2.28,2.28 0.46,0.46C3.08,8.3 1.78,10.02 1,12c1.73,4.39 6,7.5 11,7.5 1.55,0 3.03,-0.3 4.38,-0.84l0.42,0.42L19.73,22 21,20.73 3.27,3 2,4.27zM7.53,9.8l1.55,1.55c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.66 1.34,3 3,3 0.22,0 0.44,-0.03 0.65,-0.08l1.55,1.55c-0.67,0.33 -1.41,0.53 -2.2,0.53 -2.76,0 -5,-2.24 -5,-5 0,-0.79 0.2,-1.53 0.53,-2.2zm4.31,-0.78l3.15,3.15 0.02,-0.16c0,-1.66 -1.34,-3 -3,-3l-0.17,0.01z",
        ).also { _visibilityOff = it }
}
