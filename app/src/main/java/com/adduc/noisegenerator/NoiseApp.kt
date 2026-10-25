// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 John Long

package com.adduc.noisegenerator

import android.app.Application
import com.adduc.noisegenerator.playback.NoiseController

class NoiseApp : Application() {
    /** One controller per process, shared by the activity and the media service. */
    val controller by lazy { NoiseController(this) }
}
