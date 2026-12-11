package com.agallary.editor

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * Self-contained 24x24 Material vector icons for the Photo Editor module.
 * Follows the exact same zero-lambda `@Immutable` backing-field pattern as `AppIcons`.
 */
@Immutable
object EditorIcons {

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

    private var _undo: ImageVector? = null
    val Undo: ImageVector
        get() = _undo ?: vector(
            "Undo",
            "M12.5,8c-2.65,0 -5.05,0.99 -6.9,2.6L2,7v9h9l-3.62,-3.62c1.39,-1.16 3.16,-1.88 5.12,-1.88 3.54,0 6.55,2.31 7.6,5.5l2.37,-0.78C21.08,11.03 17.15,8 12.5,8z",
            autoMirror = true,
        ).also { _undo = it }

    private var _redo: ImageVector? = null
    val Redo: ImageVector
        get() = _redo ?: vector(
            "Redo",
            "M18.4,10.6C16.55,8.99 14.15,8 11.5,8c-4.65,0 -8.58,3.03 -9.96,7.22L3.9,16c1.05,-3.19 4.05,-5.5 7.6,-5.5 1.95,0 3.73,0.72 5.12,1.88L13,16h9V7l-3.6,3.6z",
            autoMirror = true,
        ).also { _redo = it }

    private var _compare: ImageVector? = null
    val Compare: ImageVector
        get() = _compare ?: vector(
            "Compare",
            "M10,3H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h5v2h2V1h-2v2zm0,15H5l5,-6v6zm9,-15h-5v2h5v13l-5,-6v9h5c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2z",
        ).also { _compare = it }

    private var _tune: ImageVector? = null
    val Tune: ImageVector
        get() = _tune ?: vector(
            "Tune",
            "M3,17v2h6v-2H3zM3,5v2h10V5H3zm10,16v-2h8v-2h-8v-2h-2v6h2zM7,9v2H3v2h4v2h2V9H7zm14,4v-2H11v2h10zm-6,-4h2V7h4V5h-4V3h-2v6z",
        ).also { _tune = it }

    private var _curves: ImageVector? = null
    val Curves: ImageVector
        get() = _curves ?: vector(
            "Curves",
            "M4,19h16v2H2V3h2v16zm1.5,-1.5C9.5,17.5 11.5,14 13,10.5S16.5,5.5 20,5.5v2c-2.5,0 -4,1.8 -5.3,4.8S10.8,19.5 5.5,19.5v-2z",
        ).also { _curves = it }

    private var _levels: ImageVector? = null
    val Levels: ImageVector
        get() = _levels ?: vector(
            "Levels",
            "M3,19h18v2H3v-2zm1,-2h2v-5H4v5zm3.5,0h2V8h-2v9zm3.5,0h2V4h-2v13zm3.5,0h2V9h-2v8zm3.5,0h2v-4h-2v4z",
        ).also { _levels = it }

    private var _effects: ImageVector? = null
    val Effects: ImageVector
        get() = _effects ?: vector(
            "Effects",
            "M19,9l1.25,-2.75L23,5l-2.75,-1.25L19,1l-1.25,2.75L15,5l2.75,1.25L19,9zm-7.5,0.5L9,4 6.5,9.5 1,12l5.5,2.5L9,20l2.5,-5.5L17,12l-5.5,-2.5zM19,15l-1.25,2.75L15,19l2.75,1.25L19,23l1.25,-2.75L23,19l-2.75,-1.25L19,15z",
        ).also { _effects = it }

    private var _crop: ImageVector? = null
    val Crop: ImageVector
        get() = _crop ?: vector(
            "Crop",
            "M17,15h2V7c0,-1.1 -0.9,-2 -2,-2H9v2h8v8zM7,17V1H5v4H1v2h4v10c0,1.1 0.9,2 2,2h10v4h2v-4h4v-2H7z",
        ).also { _crop = it }

    private var _perspective: ImageVector? = null
    val Perspective: ImageVector
        get() = _perspective ?: vector(
            "Perspective",
            "M6,4l12,2v12l-12,2V4zm2,2.3v11.4l8,-1.3V7.6L8,6.3zM3,3h3v2H5v1H3V3zm15,0h3v3h-2V5h-1V3zM3,18h2v1h1v2H3v-3zm16,1v-1h2v3h-3v-2h1z",
        ).also { _perspective = it }

    private var _resize: ImageVector? = null
    val Resize: ImageVector
        get() = _resize ?: vector(
            "Resize",
            "M19,12h-2v3h-3v2h5v-5zM7,9h3V7H5v5h2V9zm14,-6H3c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm0,16.01H3V4.99h18v14.02z",
        ).also { _resize = it }

    private var _brush: ImageVector? = null
    val Brush: ImageVector
        get() = _brush ?: vector(
            "Brush",
            "M7,14c-1.66,0 -3,1.34 -3,3 0,1.31 -1.16,2 -2,2 0.92,1.22 2.49,2 4,2 2.21,0 4,-1.79 4,-4 0,-1.66 -1.34,-3 -3,-3zm13.71,-9.37l-1.34,-1.34c-0.39,-0.39 -1.02,-0.39 -1.41,0L9,12.25 11.75,15l8.96,-8.96c0.39,-0.39 0.39,-1.02 0,-1.41z",
        ).also { _brush = it }

    private var _eraser: ImageVector? = null
    val Eraser: ImageVector
        get() = _eraser ?: vector(
            "Eraser",
            "M16.24,3.56l4.95,4.94c0.78,0.79 0.78,2.05 0,2.84L12,20.53c-0.79,0.78 -2.05,0.78 -2.83,0L2.81,14.17c-0.78,-0.78 -0.78,-2.05 0,-2.83l10.6,-10.6c0.78,-0.78 2.05,-0.78 2.83,0zM4.22,12.76l6.36,6.36 2.83,-2.83 -6.36,-6.36 -2.83,2.83zM13,19h9v2h-9v-2z",
        ).also { _eraser = it }

    private var _cloneStamp: ImageVector? = null
    val CloneStamp: ImageVector
        get() = _cloneStamp ?: vector(
            "CloneStamp",
            "M12,2C9.79,2 8,3.79 8,6c0,1.48 0.81,2.75 2,3.45V12H6c-1.1,0 -2,0.9 -2,2v3h16v-3c0,-1.1 -0.9,-2 -2,-2h-4V9.45c1.19,-0.7 2,-1.97 2,-3.45 0,-2.21 -1.79,-4 -4,-4zM4,19h16v2H4v-2z",
        ).also { _cloneStamp = it }

    private var _mosaic: ImageVector? = null
    val Mosaic: ImageVector
        get() = _mosaic ?: vector(
            "Mosaic",
            "M3,3h4v4H3V3zm6,0h4v4H9V3zm6,0h4v4h-4V3zM3,9h4v4H3V9zm6,0h4v4H9V9zm6,0h4v4h-4V9zM3,15h4v4H3v-4zm6,0h4v4H9v-4zm6,0h4v4h-4v-4z",
        ).also { _mosaic = it }

    private var _blur: ImageVector? = null
    val Blur: ImageVector
        get() = _blur ?: vector(
            "Blur",
            "M6,13c-0.55,0 -1,0.45 -1,1s0.45,1 1,1 1,-0.45 1,-1 -0.45,-1 -1,-1zM6,9c-0.55,0 -1,0.45 -1,1s0.45,1 1,1 1,-0.45 1,-1 -0.45,-1 -1,-1zM6,5c-0.55,0 -1,0.45 -1,1s0.45,1 1,1 1,-0.45 1,-1 -0.45,-1 -1,-1zM10,17c-0.55,0 -1,0.45 -1,1s0.45,1 1,1 1,-0.45 1,-1 -0.45,-1 -1,-1zM10,13c-0.83,0 -1.5,0.67 -1.5,1.5S9.17,16 10,16s1.5,-0.67 1.5,-1.5S10.83,13 10,13zM10,9c-0.83,0 -1.5,0.67 -1.5,1.5S9.17,12 10,12s1.5,-0.67 1.5,-1.5S10.83,9 10,9zM14,13c-0.83,0 -1.5,0.67 -1.5,1.5S13.17,16 14,16s1.5,-0.67 1.5,-1.5S14.83,13 14,13zM14,9c-0.83,0 -1.5,0.67 -1.5,1.5S13.17,12 14,12s1.5,-0.67 1.5,-1.5S14.83,9 14,9zM18,13c-0.55,0 -1,0.45 -1,1s0.45,1 1,1 1,-0.45 1,-1 -0.45,-1 -1,-1zM18,9c-0.55,0 -1,0.45 -1,1s0.45,1 1,1 1,-0.45 1,-1 -0.45,-1 -1,-1z",
        ).also { _blur = it }

    private var _textFields: ImageVector? = null
    val TextFields: ImageVector
        get() = _textFields ?: vector(
            "TextFields",
            "M2.5,4v3h5v12h3V7h5V4h-13zm19,5h-9v3h3v7h3v-7h3V9z",
        ).also { _textFields = it }

    private var _shapes: ImageVector? = null
    val Shapes: ImageVector
        get() = _shapes ?: vector(
            "Shapes",
            "M12,2l-5.5,9h11L12,2zm5.5,11c-2.49,0 -4.5,2.01 -4.5,4.5s2.01,4.5 4.5,4.5 4.5,-2.01 4.5,-4.5 -2.01,-4.5 -4.5,-4.5zM3,13.5h8v8H3v-8z",
        ).also { _shapes = it }

    private var _frame: ImageVector? = null
    val Frame: ImageVector
        get() = _frame ?: vector(
            "Frame",
            "M19,3H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm0,16H5V5h14v14zM7,7h10v10H7V7zm2,2v6h6V9H9z",
        ).also { _frame = it }

    private var _exif: ImageVector? = null
    val Exif: ImageVector
        get() = _exif ?: vector(
            "Exif",
            "M14,2H6c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6zm2,16H8v-2h8v2zm0,-4H8v-2h8v2zm-3,-5V3.5L18.5,9H13z",
        ).also { _exif = it }

    private var _rotateLeft: ImageVector? = null
    val RotateLeft: ImageVector
        get() = _rotateLeft ?: vector(
            "RotateLeft",
            "M7.11,8.53L5.7,7.11C4.8,8.27 4.24,9.61 4.07,11h2.02c0.14,-0.87 0.49,-1.72 1.02,-2.47zM6.09,13H4.07c0.17,1.39 0.72,2.73 1.62,3.89l1.41,-1.42c-0.52,-0.75 -0.87,-1.59 -1.01,-2.47zM7.1,18.32c1.16,0.9 2.51,1.44 3.9,1.61V17.9c-0.87,-0.15 -1.71,-0.49 -2.46,-1.03L7.1,18.32zM13,4.07V1L8.45,5.55 13,10V6.09c2.84,0.48 5,2.94 5,5.91s-2.16,5.43 -5,5.91v2.02c3.95,-0.49 7,-3.85 7,-7.93s-3.05,-7.44 -7,-7.93z",
        ).also { _rotateLeft = it }

    private var _rotateRight: ImageVector? = null
    val RotateRight: ImageVector
        get() = _rotateRight ?: vector(
            "RotateRight",
            "M15.55,5.55L11,1v3.07C7.06,4.56 4,7.92 4,12s3.05,7.44 7,7.93v-2.02c-2.84,-0.48 -5,-2.94 -5,-5.91s2.16,-5.43 5,-5.91V10l4.55,-4.45zM19.93,11c-0.17,-1.39 -0.72,-2.73 -1.62,-3.89l-1.42,1.42c0.54,0.75 0.88,1.6 1.02,2.47h2.02zM13,17.9v2.02c1.39,-0.17 2.74,-0.71 3.9,-1.61l-1.44,-1.44c-0.75,0.54 -1.59,0.89 -2.46,1.03zM16.89,15.48l1.42,1.41c0.9,-1.16 1.45,-2.5 1.62,-3.89h-2.02c-0.14,0.87 -0.48,1.72 -1.02,2.48z",
        ).also { _rotateRight = it }

    private var _flipH: ImageVector? = null
    val FlipH: ImageVector
        get() = _flipH ?: vector(
            "FlipH",
            "M15,21h2v-2h-2v2zm4,-12h2V7h-2v2zM3,5v14c0,1.1 0.9,2 2,2h4v-2H5V5h4V3H5c-1.1,0 -2,0.9 -2,2zm16,-2v2h2c0,-1.1 -0.9,-2 -2,-2zm-8,20h2V1h-2v22zm8,-6h2v-2h-2v2zM15,5h2V3h-2v2zm4,8h2v-2h-2v2zm0,8c1.1,0 2,-0.9 2,-2h-2v2z",
        ).also { _flipH = it }

    private var _flipV: ImageVector? = null
    val FlipV: ImageVector
        get() = _flipV ?: vector(
            "FlipV",
            "M1,11h22v2H1v-2zM5,3h14c1.1,0 2,0.9 2,2v4h-2V5H5v4H3V5c0,-1.1 0.9,-2 2,-2zM3,15h2v2H3v-2zm0,4h2v2c-1.1,0 -2,-0.9 -2,-2zm4,0h2v2H7v-2zm4,0h2v2h-2v-2zm4,0h2v2h-2v-2zm4,-4h2v2h-2v-2zm0,4h2c0,1.1 -0.9,2 -2,2v-2z",
        ).also { _flipV = it }

    private var _save: ImageVector? = null
    val Save: ImageVector
        get() = _save ?: vector(
            "Save",
            "M17,3H5c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V7l-4,-4zm-5,16c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3 3,1.34 3,3 -1.34,3 -3,3zm3,-10H5V5h10v4z",
        ).also { _save = it }

    private var _addPhoto: ImageVector? = null
    val AddPhoto: ImageVector
        get() = _addPhoto ?: vector(
            "AddPhoto",
            "M19,7v2.99s-1.99,0.01 -2,0V7h-3s0.01,-1.99 0,-2h3V2h2v3h3v2h-3zm-3,4V8h-3V5H5c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2v-8h-3zM5,19l3,-4 2,3 3,-4 4,5H5z",
        ).also { _addPhoto = it }

    private var _lockOpen: ImageVector? = null
    val LockOpen: ImageVector
        get() = _lockOpen ?: vector(
            "LockOpen",
            "M12,17c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zm6,-9h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6h1.9c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zm0,12H6V10h12v10z",
        ).also { _lockOpen = it }

    private var _autoFix: ImageVector? = null
    val AutoFix: ImageVector
        get() = _autoFix ?: vector(
            "AutoFix",
            "M7.5,5.6L10,7 8.6,4.5 10,2 7.5,3.4 5,2l1.4,2.5L5,7zm12,9.8L17,14l1.4,2.5L17,19l2.5,-1.4L22,19l-1.4,-2.5L22,14zM22,2l-2.5,1.4L17,2l1.4,2.5L17,7l2.5,-1.4L22,7l-1.4,-2.5zm-7.63,5.29c-0.39,-0.39 -1.02,-0.39 -1.41,0L1.29,18.96c-0.39,0.39 -0.39,1.02 0,1.41l2.34,2.34c0.39,0.39 1.02,0.39 1.41,0L16.7,11.05c0.39,-0.39 0.39,-1.02 0,-1.41l-2.33,-2.35zm-1.03,5.49l-2.12,-2.12 2.44,-2.44 2.12,2.12 -2.44,2.44z",
        ).also { _autoFix = it }

    private var _zoomReset: ImageVector? = null
    val ZoomReset: ImageVector
        get() = _zoomReset ?: vector(
            "ZoomReset",
            "M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zm-6,0C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14zM7,9h5v1H7V9z",
        ).also { _zoomReset = it }
}
