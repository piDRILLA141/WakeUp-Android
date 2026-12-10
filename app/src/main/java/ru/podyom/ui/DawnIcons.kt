/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.podyom.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.vector.ImageVector

// Vector paths from AndroidX Compose Material Icons Extended 1.7.8, Apache-2.0.

internal val Icons.Outlined.Alarm: ImageVector by lazy {
    materialIcon(name = "Outlined.Alarm") {
        materialPath {
            moveTo(12.5f, 8.0f)
            lineTo(11.0f, 8.0f)
            verticalLineToRelative(6.0f)
            lineToRelative(4.75f, 2.85f)
            lineToRelative(0.75f, -1.23f)
            lineToRelative(-4.0f, -2.37f)
            close()
            moveTo(17.337f, 1.81f)
            lineToRelative(4.607f, 3.845f)
            lineToRelative(-1.28f, 1.535f)
            lineToRelative(-4.61f, -3.843f)
            close()
            moveTo(6.663f, 1.81f)
            lineToRelative(1.282f, 1.536f)
            lineTo(3.337f, 7.19f)
            lineToRelative(-1.28f, -1.536f)
            close()
            moveTo(12.0f, 4.0f)
            curveToRelative(-4.97f, 0.0f, -9.0f, 4.03f, -9.0f, 9.0f)
            reflectiveCurveToRelative(4.03f, 9.0f, 9.0f, 9.0f)
            reflectiveCurveToRelative(9.0f, -4.03f, 9.0f, -9.0f)
            reflectiveCurveToRelative(-4.03f, -9.0f, -9.0f, -9.0f)
            close()
            moveTo(12.0f, 20.0f)
            curveToRelative(-3.86f, 0.0f, -7.0f, -3.14f, -7.0f, -7.0f)
            reflectiveCurveToRelative(3.14f, -7.0f, 7.0f, -7.0f)
            reflectiveCurveToRelative(7.0f, 3.14f, 7.0f, 7.0f)
            reflectiveCurveToRelative(-3.14f, 7.0f, -7.0f, 7.0f)
            close()
        }
    }
}

internal val Icons.Outlined.Insights: ImageVector by lazy {
    materialIcon(name = "Outlined.Insights") {
        materialPath {
            moveTo(21.0f, 8.0f)
            curveToRelative(-1.45f, 0.0f, -2.26f, 1.44f, -1.93f, 2.51f)
            lineToRelative(-3.55f, 3.56f)
            curveToRelative(-0.3f, -0.09f, -0.74f, -0.09f, -1.04f, 0.0f)
            lineToRelative(-2.55f, -2.55f)
            curveTo(12.27f, 10.45f, 11.46f, 9.0f, 10.0f, 9.0f)
            curveToRelative(-1.45f, 0.0f, -2.27f, 1.44f, -1.93f, 2.52f)
            lineToRelative(-4.56f, 4.55f)
            curveTo(2.44f, 15.74f, 1.0f, 16.55f, 1.0f, 18.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            curveToRelative(1.45f, 0.0f, 2.26f, -1.44f, 1.93f, -2.51f)
            lineToRelative(4.55f, -4.56f)
            curveToRelative(0.3f, 0.09f, 0.74f, 0.09f, 1.04f, 0.0f)
            lineToRelative(2.55f, 2.55f)
            curveTo(12.73f, 16.55f, 13.54f, 18.0f, 15.0f, 18.0f)
            curveToRelative(1.45f, 0.0f, 2.27f, -1.44f, 1.93f, -2.52f)
            lineToRelative(3.56f, -3.55f)
            curveTo(21.56f, 12.26f, 23.0f, 11.45f, 23.0f, 10.0f)
            curveTo(23.0f, 8.9f, 22.1f, 8.0f, 21.0f, 8.0f)
            close()
        }
        materialPath {
            moveTo(15.0f, 9.0f)
            lineToRelative(0.94f, -2.07f)
            lineToRelative(2.06f, -0.93f)
            lineToRelative(-2.06f, -0.93f)
            lineToRelative(-0.94f, -2.07f)
            lineToRelative(-0.92f, 2.07f)
            lineToRelative(-2.08f, 0.93f)
            lineToRelative(2.08f, 0.93f)
            close()
        }
        materialPath {
            moveTo(3.5f, 11.0f)
            lineToRelative(0.5f, -2.0f)
            lineToRelative(2.0f, -0.5f)
            lineToRelative(-2.0f, -0.5f)
            lineToRelative(-0.5f, -2.0f)
            lineToRelative(-0.5f, 2.0f)
            lineToRelative(-2.0f, 0.5f)
            lineToRelative(2.0f, 0.5f)
            close()
        }
    }
}

internal val Icons.Outlined.Remove: ImageVector by lazy {
    materialIcon(name = "Outlined.Remove") {
        materialPath {
            moveTo(19.0f, 13.0f)
            horizontalLineTo(5.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(14.0f)
            verticalLineToRelative(2.0f)
            close()
        }
    }
}

internal val Icons.Outlined.Stop: ImageVector by lazy {
    materialIcon(name = "Outlined.Stop") {
        materialPath {
            moveTo(16.0f, 8.0f)
            verticalLineToRelative(8.0f)
            horizontalLineTo(8.0f)
            verticalLineTo(8.0f)
            horizontalLineToRelative(8.0f)
            moveToRelative(2.0f, -2.0f)
            horizontalLineTo(6.0f)
            verticalLineToRelative(12.0f)
            horizontalLineToRelative(12.0f)
            verticalLineTo(6.0f)
            close()
        }
    }
}

internal val Icons.Outlined.WbTwilight: ImageVector by lazy {
    materialIcon(name = "Outlined.WbTwilight") {
        materialPath {
            moveTo(16.955f, 8.662f)
            lineToRelative(2.121f, -2.122f)
            lineToRelative(1.415f, 1.414f)
            lineToRelative(-2.121f, 2.122f)
            close()
        }
        materialPath {
            moveTo(2.0f, 18.0f)
            horizontalLineToRelative(20.0f)
            verticalLineToRelative(2.0f)
            horizontalLineToRelative(-20.0f)
            close()
        }
        materialPath {
            moveTo(11.0f, 4.0f)
            horizontalLineToRelative(2.0f)
            verticalLineToRelative(3.0f)
            horizontalLineToRelative(-2.0f)
            close()
        }
        materialPath {
            moveTo(3.543f, 7.925f)
            lineToRelative(1.414f, -1.414f)
            lineToRelative(2.121f, 2.121f)
            lineToRelative(-1.414f, 1.414f)
            close()
        }
        materialPath {
            moveTo(5.0f, 16.0f)
            horizontalLineToRelative(14.0f)
            curveToRelative(0.0f, -3.87f, -3.13f, -7.0f, -7.0f, -7.0f)
            reflectiveCurveTo(5.0f, 12.13f, 5.0f, 16.0f)
            close()
        }
    }
}
